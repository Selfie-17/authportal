import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from pipeline.ocr import extract, Halt


class Synthetic:
    settings = {"name":"synthetic"}

    def recognize(self, image):
        self.metrics = {"pid": os.getpid()}
        if image == b"2":
            self.shared_peak.value = 123
            time.sleep(30)
        if image == b"stop":
            raise Halt()
        return "fixture"


class PageDeadline(unittest.TestCase):
    @patch("pipeline.ocr.pdf_pages", return_value=4)
    def test_timeout_restarts_only_stalled_worker(self, _):
        with tempfile.TemporaryDirectory() as tmp:
            start = time.monotonic()
            doc, hits = extract(b"fake", Path(tmp), Synthetic(), page_timeout=0.3,
                                renderer=lambda _,i,e: str(i).encode())
            self.assertLess(time.monotonic()-start, 5)
            self.assertEqual(hits, 0)
            pages = doc["pages"]
            self.assertEqual([p["status"] for p in pages], ["ok","needs_review","ok","ok"])
            self.assertEqual(pages[1]["error_type"], "TimeoutError")
            self.assertEqual(pages[1]["peak_gpu_mib"],123)
            self.assertNotEqual(pages[0]["gpu_mib"]["pid"], pages[2]["gpu_mib"]["pid"])
            self.assertEqual(pages[2]["gpu_mib"]["pid"], pages[3]["gpu_mib"]["pid"])
            self.assertEqual(json.loads((Path(tmp)/"ocr.json").read_text())["status"],"needs_review")
            self.assertEqual(doc["status"], "needs_review")

    @patch("pipeline.ocr.pdf_pages", return_value=2)
    def test_halt_stops_other_pages(self, _):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(Halt):
                extract(b"fake", Path(tmp), Synthetic(), page_timeout=1,
                        renderer=lambda *a: b"stop")
            data = json.loads((Path(tmp)/"ocr.json").read_text())
            self.assertEqual([p["status"] for p in data["pages"]],["failed","pending"])


class SlowPage:
    """Stall on one report's only page. The marker is the synthetic PDF's page size."""
    settings = {"name": "synthetic-batch"}

    def recognize(self, image):
        self.metrics = {"pid": os.getpid()}
        width = int.from_bytes(image[16:20], "big")
        height = int.from_bytes(image[20:24], "big")
        if width > height:
            time.sleep(30)
        return "fixture"


class BatchDeadline(unittest.TestCase):
    def batch(self, base, wide):
        from tests.test_ingest import blank_pdf
        week = base / "input/W01"
        for sid in ("demo1", "demo2", "demo3", "demo4"):
            folder = week / sid
            folder.mkdir(parents=True)
            size = b"[0 0 400 300]" if sid == wide else b"[0 0 300 400]"
            (folder / "r.pdf").write_bytes(blank_pdf().replace(b"[0 0 300 300]", size))
            (folder / "a.c").write_text("int x;")
        (week / "manual.pdf").write_bytes(blank_pdf())
        (week / "week.json").write_text(json.dumps(
            {"lab_profile": "data_structures_lab", "experiment_ids": ["1"]}))

    def pages(self, base, sid):
        return json.loads((base / f"work/v2/W01/{sid}/ocr.json").read_text())["pages"]

    def test_batch_times_out_one_report_and_shares_the_worker(self):
        from pipeline.batch_ocr import process
        from pipeline.ingest import KIT, ingest
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            self.batch(base, "demo2")
            start = time.monotonic()
            results = process("W01", KIT / "prompts", ingest("W01", base=base), SlowPage(),
                              base=base, page_timeout=1.5)
            self.assertLess(time.monotonic() - start, 15)
            self.assertEqual(results, {"demo1": "complete", "demo2": "needs_review",
                                       "demo3": "complete", "demo4": "complete"})
            self.assertEqual(self.pages(base, "demo2")[0]["error_type"], "TimeoutError")
            pid = [self.pages(base, s)[0]["gpu_mib"].get("pid") for s in ("demo1", "demo3", "demo4")]
            self.assertNotEqual(pid[0], pid[1])  # replaced after the stall
            self.assertEqual(pid[1], pid[2])     # one model load shared between reports

    def test_cli_ocr_passes_a_timeout(self):
        import evaluate
        from pipeline import batch_ocr
        idle = dict(v1_worker=False, ollama_models=0, other_compute=0, free_mib=14400)
        seen = []

        def fake_extract(pdf, out, engine, **kwargs):
            seen.append((kwargs["page_timeout"], kwargs["source"]))
            return dict(status="complete", page_count=1, peak_gpu_mib=None, pages=[]), 0

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            self.batch(base, None)
            from pipeline.ingest import KIT, ingest
            results = ingest("W01", base=base)
            real = batch_ocr.process
            with patch("evaluate.preflight", return_value=idle), \
                    patch("evaluate.PaddleEngine", return_value=SlowPage()), \
                    patch("evaluate.ingest", return_value=results), \
                    patch("evaluate.process", side_effect=lambda *a, **k: real(*a, base=base, **k)), \
                    patch("pipeline.batch_ocr.extract", fake_extract), \
                    patch("builtins.input", return_value="OK"), \
                    patch("sys.argv", ["evaluate.py", "W01", "--ocr", "--prompts-dir", str(KIT / "prompts")]):
                self.assertEqual(evaluate.main(), 0)
        from pipeline.crop_render import SOURCE
        self.assertEqual(seen, [(120, SOURCE)] * 4)  # timeout and crop are both defaults

    def test_halt_reason_reaches_the_operator(self):
        from pipeline.page_worker import PageWorker

        class Busy:
            settings = {}

            def recognize(self, image):
                raise Halt("GPU, V1 worker or Ollama busy. Stopping OCR.")

        worker = PageWorker(Busy())
        try:
            with self.assertRaisesRegex(Halt, "Ollama busy"):
                worker.recognize_until(b"x", time.monotonic() + 5)
        finally:
            worker.close()
