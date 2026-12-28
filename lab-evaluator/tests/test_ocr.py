from pathlib import Path
import json
import tempfile
import unittest
from unittest.mock import patch
import jsonschema
from pipeline.ingest import KIT
from pipeline.ocr import extract, Halt
from tests.test_ingest import blank_pdf


class Fake:
    peak_gpu_mib = None

    def __init__(self):
        self.settings = {"model": "fake-v1", "option": False}
        self.calls = []
        self.responses = {}

    def recognize(self, image):
        self.calls.append(image)
        result = self.responses.get(image, f"Test {image}")
        if isinstance(result, Exception):
            raise result
        return result


class OCR(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.out = Path(tmp.name)
        self.fake = Fake()
        self.schema = json.loads((KIT/"report_transcription_schema.json").read_text())

    def run_fake(self, pdf=b"dummy", **kwargs):
        with patch("pipeline.ocr.pdf_pages", return_value=3):
            doc, hits = extract(pdf, self.out, self.fake, renderer=lambda b,i,e:i, **kwargs)
        jsonschema.validate(json.loads((self.out/"transcription.json").read_text()), self.schema)
        return doc, hits

    def test_cache_identity(self):
        self.run_fake()
        self.assertEqual(self.run_fake()[1], 3)
        self.assertEqual(self.fake.calls, [1,2,3])
        self.assertEqual(self.run_fake(b"changed")[1], 0)
        self.fake.settings["model"] = "fake-v2"
        self.assertEqual(self.run_fake(b"changed")[1], 0)
        self.fake.settings["option"] = True
        self.assertEqual(self.run_fake(b"changed")[1], 0)
        self.assertEqual(self.run_fake(b"changed", edge=1200)[1], 0)
        self.assertEqual(self.run_fake(b"changed", edge=1200, force=True)[1], 0)

    def test_page_errors_retry_and_timing(self):
        self.fake.responses = {1:"   ", 2:RuntimeError("private")}
        doc, hits = self.run_fake()
        self.assertEqual(doc["status"], "needs_review")
        self.assertEqual([p["status"] for p in doc["pages"]], ["empty","failed","ok"])
        self.assertTrue(all(p["seconds"] >= 0 for p in doc["pages"]))
        self.assertIsNone(doc["peak_gpu_mib"])
        self.assertNotIn("private", str(doc))
        self.fake.responses.clear()
        self.assertEqual(self.run_fake()[1], 1)
        self.assertEqual(self.fake.calls, [1,2,2,2,3,1,2])  # the failed page was tried at three sizes

    def test_a_stuck_page_is_read_at_another_size(self):
        sizes = []

        def recognize(image):
            sizes.append(image)
            if image == [2, 1800]:
                raise TimeoutError
            return "text"
        self.fake.recognize = recognize
        with patch("pipeline.ocr.pdf_pages", return_value=3):
            doc, _ = extract(b"fake", self.out, self.fake, renderer=lambda _, page, edge: [page, edge])
        self.assertEqual(doc["status"], "complete")
        self.assertEqual(sizes, [[1, 1800], [2, 1800], [2, 1400], [3, 1800]])
        self.assertEqual([p.get("retried") for p in doc["pages"]], [None, 1400, None])

    def test_a_stuck_crop_is_read_from_the_full_page_first(self):
        self.fake.recognize = lambda image: "text" if image == b"full" else self.fail("crop is stuck")
        crop = lambda _, page, edge: (b"crop", dict(status="cropped"))
        with patch("pipeline.ocr.pdf_pages", return_value=1), patch("pipeline.ocr.render", return_value=b"full"):
            doc, _ = extract(b"fake", self.out, self.fake, renderer=crop)
        self.assertEqual((doc["status"], doc["pages"][0]["retried"]), ("complete", "full page"))

    def test_corrupt_page(self):
        doc, _ = self.run_fake()
        doc["pages"][1]["text"] = "corrupted"
        (self.out/"ocr.json").write_text(json.dumps(doc))
        self.assertEqual(self.run_fake()[1], 2)
        self.assertEqual(self.fake.calls[-1], 2)

    def test_interrupt_and_resume(self):
        self.run_fake()
        self.fake.responses[2] = Halt("busy")
        with self.assertRaises(Halt):
            self.run_fake(force=True)
        doc = json.loads((self.out/"ocr.json").read_text())
        self.assertEqual([p["status"] for p in doc["pages"]], ["ok","failed","pending"])
        self.assertFalse((self.out/"transcription.json").exists())
        self.fake.responses.clear()
        self.assertEqual(self.run_fake()[1], 1)

    def test_real_poppler_fake_model(self):
        self.fake.recognize = lambda image: "Synthetic" if image.startswith(b"\x89PNG") else ""
        doc, _ = extract(blank_pdf(), self.out, self.fake)
        self.assertEqual(doc["status"], "complete")
        self.assertEqual(len(doc["pages"]), 1)

    def test_synthetic_handwriting_render(self):
        from tests.synthetic import create
        path = self.out / "synthetic.pdf"
        create(path)
        self.fake.recognize = lambda image: "fixture" if image.startswith(b"\x89PNG") else ""
        doc, hits = extract(path.read_bytes(), self.out, self.fake)
        self.assertEqual(doc["status"], "complete")
        self.assertEqual(len(doc["pages"]), 2)
        self.assertEqual(hits, 0)
        self.assertEqual(extract(path.read_bytes(), self.out, self.fake)[1], 2)
        print("Synthetic PDF, fake engine:", [(p["page"], p["seconds"]) for p in doc["pages"]],
              "peak GPU MiB:", doc["peak_gpu_mib"], "rerun: 2/2 reused")

    def test_gpu_guard(self):
        from pipeline.paddle_engine import guard
        state = dict(v1_worker=False, ollama_models=0, other_compute=0, free_mib=14400)
        guard(state)
        for key, value in [("v1_worker", True), ("ollama_models", 1),
                           ("other_compute", 1), ("free_mib", 4096)]:
            with self.assertRaises(Halt):
                guard({**state, key:value})

    def test_batch_manifest_end_to_end(self):
        from pipeline.batch_ocr import process
        from pipeline.ingest import ingest
        week = self.out / "input/W01"
        for sid in ("demo1", "demo2"):
            folder = week / sid
            folder.mkdir(parents=True)
            (folder/"r.pdf").write_bytes(blank_pdf())
            (folder/"a.c").write_text("int x;")
        (week/"manual.pdf").write_bytes(blank_pdf())
        (week/"week.json").write_text(json.dumps(dict(lab_profile="data_structures_lab",experiment_ids=["1"])))
        results = ingest("W01", base=self.out)
        (week/"demo1/r.pdf").write_bytes(b"changed")
        self.fake.recognize = lambda image: "demo"
        process("W01", KIT/"prompts", results, self.fake, base=self.out)
        self.assertEqual(results, {"demo1":"needs_review", "demo2":"complete"})
        doc = json.loads((self.out/"work/v2/W01/demo2/transcription.json").read_text())
        jsonschema.validate(doc, self.schema)
