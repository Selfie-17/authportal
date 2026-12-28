import io
import json
import os
from pathlib import Path
import tempfile
import unittest

from ocr_experiment import measure, recognise
from tests.test_ingest import blank_pdf


class Fake:
    settings = {"model": "fake"}

    def recognize(self, image):
        self.metrics = {"pid": os.getpid()}
        return "print(a / b) if x > 1 " + image.decode()


class CropOCR(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.pdf = blank_pdf()
        (self.base / "input/SAMPLE01").mkdir(parents=True)
        (self.base / "input/SAMPLE01/report.pdf").write_bytes(self.two_pages())
        self.crops = self.base / "work/v2/experiments/crop-t/sample-2p/crops"
        self.crops.mkdir(parents=True)
        for n in (1, 2):
            (self.crops / f"page-{n:02}.png").write_bytes(b"crop%d" % n)

    def two_pages(self):
        from PIL import Image
        out = io.BytesIO()
        page = Image.new("RGB", (100, 140), "white")
        page.save(out, "PDF", save_all=True, append_images=[page])
        return out.getvalue()

    def test_every_page_from_the_first_is_read_from_the_crops(self):
        report = recognise("ocr-t", "crop-t", Fake(), self.base)["sample-2p"]
        out = self.base / "work/v2/experiments/ocr-t/sample-2p"
        doc = json.loads((out / "ocr.json").read_text())
        self.assertEqual([p["page"] for p in doc["pages"]], [1, 2])
        self.assertTrue(all(p["text"].endswith(f"crop{p['page']}") for p in doc["pages"]))
        self.assertEqual(doc["pages"][0]["gpu_mib"]["pid"], doc["pages"][1]["gpu_mib"]["pid"])
        self.assertTrue(doc["settings"]["renderer"].startswith("crop-t:"))
        self.assertEqual(report["crop"]["ok"], 2)
        self.assertNotIn("crop1", json.dumps(report))  # metrics carry no text
        with self.assertRaises(FileExistsError):
            recognise("ocr-t", "crop-t", Fake(), self.base)

    def test_a_missing_first_page_stops_before_any_ocr(self):
        (self.crops / "page-01.png").unlink()
        with self.assertRaises(OSError):
            recognise("ocr-t", "crop-t", Fake(), self.base)
        self.assertFalse((self.base / "work/v2/experiments/ocr-t").exists())

    def test_counts(self):
        text = r"print(a / b) elif x > 3: $\frac{a}{b}$ <td>1</td>"
        found = measure([dict(page=1, status="ok", seconds=1.0, text=text)])
        self.assertEqual([found[k] for k in ("slash", "greater", "elif", "print", "latex", "table_cells")], [1, 1, 1, 1, 3, 1])
