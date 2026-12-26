"""Persistent OCR reuse with synthetic submissions. No live jobs or model calls."""
import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import portal_worker
from analyser import schema
from review_cache import expire
from transcript_store import TranscriptStore


class TranscriptTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.directory = root / "archive"
        self.folder = root / "input"
        self.folder.mkdir()
        self.pdf = self.folder / "record.pdf"
        self.pdf.write_bytes(b"first PDF")
        self.row = dict(student_id="DEMO", portal=dict(work_id=1, handin_id=2, revision=1))
        self.report = dict(schema_version="1.0", limitations=[], page_count=1, sections=[
            dict(section_id="R1", pages=[1], heading=None, text="private text", legibility="medium")])
        self.store = self.open_store()
        self.key = self.store.key(self.row, self.pdf)

    def open_store(self):
        return TranscriptStore(self.directory, schema("report_transcription"))

    def test_private_and_persistent(self):
        with self.assertLogs("evaluation", level="INFO") as logs:
            self.store.save(self.key, self.report)
            path = self.store.path(self.key)
            self.assertEqual(self.directory.stat().st_mode & 0o777, 0o700)
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            os.utime(path, (0, 0))
            expire(self.directory)
            self.assertEqual(self.open_store().load(self.key), self.report)
        self.assertNotIn("DEMO", path.name + str(logs.output))
        self.assertNotIn("private text", str(logs.output))

    def test_submission_revision_content_and_reader_identity(self):
        self.store.save(self.key, self.report)
        for field in ("work_id", "handin_id", "revision"):
            row = dict(self.row, portal={**self.row["portal"], field: 8})
            self.assertIsNone(self.store.load(self.store.key(row, self.pdf)))
        row = dict(self.row, student_id="OTHER")
        self.assertIsNone(self.store.load(self.store.key(row, self.pdf)))
        with patch("transcript_store.OCR_VERSION", "new"):
            self.assertIsNone(self.store.load(self.store.key(self.row, self.pdf)))
        self.pdf.write_bytes(b"changed PDF")
        self.assertIsNone(self.store.load(self.store.key(self.row, self.pdf)))

    def test_tampering_and_atomic_replacement(self):
        self.store.save(self.key, self.report)
        path = self.store.path(self.key)
        with self.assertLogs("evaluation"):
            with patch("transcript_store.os.replace", side_effect=OSError("private error")):
                self.store.save(self.key, self.report)
            self.assertEqual(self.store.load(self.key), self.report)
            self.assertEqual(list(self.directory.iterdir()), [path])
            data = json.loads(path.read_bytes())
            data["report"]["sections"][0]["text"] = "altered"
            path.write_text(json.dumps(data))
            self.assertIsNone(self.store.load(self.key))
            path.write_text("{")
            self.assertIsNone(self.store.load(self.key))

    def test_incomplete_or_uncertain_not_archived(self):
        for change in (dict(legibility="low"), dict(text="[illegible]"), dict(pages=[2]), dict(text=" ")):
            report = dict(self.report, sections=[{**self.report["sections"][0], **change}])
            self.store.save(self.key, report)
        self.store.save(self.key, dict(self.report, page_count=2))
        self.assertIsNone(self.store.load(self.key))

    def test_insecure_directory(self):
        self.directory.mkdir(mode=0o700)
        self.directory.chmod(0o755)
        with self.assertLogs("evaluation", level="WARNING"):
            self.store.save(self.key, self.report)
            self.assertIsNone(self.store.load(self.key))
        self.assertEqual(list(self.directory.iterdir()), [])

    def test_real_export_retry_bypasses_render_and_model(self):
        job = self.folder
        shutil.copy(Path(__file__).with_name("portal-fixture.zip"), job / "input.zip")
        config = dict(assignments=[dict(workId=w, profile="data_structures_lab",
                                        manual="Test", experimentIds=["Experiment 1"]) for w in (42, 57)])
        (job / "config.json").write_text(json.dumps(config))
        text = "Private transcription used to verify cross-job recovery."
        with patch("analyser.pages", return_value=[b"image"]) as pages, \
                patch("analyser.orient", return_value=(b"image", 0)), \
                patch("analyser.read_page", return_value=text) as reader, \
                patch("portal_worker.evaluate", side_effect=ValueError("failed grading")), \
                patch.dict(os.environ, RGUKT_REVIEW_CACHE=""), self.assertLogs("evaluation"):
            portal_worker.run(job, self.store)
        self.assertEqual(reader.call_count, 2)
        self.assertEqual(pages.call_count, 2)
        seen = []
        def evaluate(args):
            seen.append(json.loads(args.transcript.read_text())["sections"][0]["text"])
            draft = json.loads((Path(__file__).parent / "sample/portal-run/evaluation.json").read_text())
            draft["student"]["id"] = args.student
            (args.out / "evaluation.json").write_text(json.dumps(draft))
        with patch("portal_worker.scan", side_effect=AssertionError("Unexpected OCR")) as scan, \
                patch("portal_worker.evaluate", side_effect=evaluate):
            portal_worker.run(job, self.open_store())
        scan.assert_not_called()
        self.assertEqual(seen, [text, text])
        results = json.loads((job / "result.json").read_text())["results"]
        self.assertEqual([r["status"] for r in results], ["DRAFT", "SKIPPED", "DRAFT"])
