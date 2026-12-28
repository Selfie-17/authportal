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
