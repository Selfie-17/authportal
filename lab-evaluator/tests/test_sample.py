import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

from sample_ocr import private_run
from tests.test_ingest import blank_pdf


class Anonymous(unittest.TestCase):
    def test_synthetic_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / "project"
            base.mkdir()
            folder = Path(tmp) / "fake"
            folder.mkdir()
            source = folder / "demo.pdf"
            source.write_bytes(blank_pdf())
            before = source.stat().st_mtime_ns
            (folder / "link.pdf").symlink_to(source)
            with patch("sample_ocr.preflight", return_value=dict(
                    v1_worker=False, ollama_models=0, other_compute=0, free_mib=14400)), \
                    patch("sample_ocr.PaddleEngine") as engine:
                engine.return_value.settings = {"model":"fake"}
                engine.return_value.recognize.return_value = "private fixture"
                metrics = private_run(folder, base)
                self.assertEqual(set(metrics), {"page_count", "failed_or_empty",
                                               "seconds_per_page", "peak_gpu_mib"})
                self.assertEqual(metrics["page_count"], 1)
                self.assertEqual(metrics["failed_or_empty"], [])
                self.assertNotIn("private", str(metrics))
                self.assertEqual(source.stat().st_mtime_ns, before)
                self.assertEqual((base/"input/SAMPLE01/report.pdf").read_bytes(), blank_pdf())
                self.assertEqual(private_run(folder, base), {"error_type": "ValueError"})

    def test_exact_attachment_no_folder_scan(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / "project"
            base.mkdir()
            pdf = Path(tmp) / "synthetic.pdf"
            pdf.write_bytes(blank_pdf())
            with patch("sample_ocr.preflight", return_value=dict(
                    v1_worker=False, ollama_models=0, other_compute=0, free_mib=14400)), \
                    patch("sample_ocr.choose", side_effect=AssertionError), \
                    patch("sample_ocr.PaddleEngine") as engine:
                engine.return_value.settings = {"model":"fake"}
                engine.return_value.recognize.return_value = "synthetic"
                metrics = private_run(pdf, base, attachment=True)
                self.assertEqual(metrics["page_count"], 1)
                self.assertEqual(metrics["failed_or_empty"], [])
                self.assertEqual(private_run(pdf.parent, base, attachment=True),
                                 {"error_type":"ValueError"})
