import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import portal_worker as worker


class WorkerTests(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.job = Path(t.name)
        root = Path(__file__).parent
        shutil.copy(root / "portal-fixture.zip", self.job / "input.zip")
        self.sample = root / "sample/portal-run/evaluation.json"
        self.config = [dict(workId=w, profile="data_structures_lab", experimentIds=["Experiment 1"])
                       for w in [42, 57]]
        self.config[0]["manual"] = "Explicit override"
        self.configure()
        never = patch("requests.Session.post", side_effect=AssertionError("Unexpected network call"))
        self.network = never.start()
        self.addCleanup(never.stop)

    def configure(self):
        (self.job / "config.json").write_text(json.dumps({"assignments": self.config}))

    def result(self):
        worker.run(self.job)
        self.network.assert_not_called()
        return json.loads((self.job / "result.json").read_text())["results"]

    @patch("portal_worker.scan", return_value=dict(
        page_count=1, sections=[dict(text="A", legibility="medium")]))
    def test_drafts(self, scan):
        def fake(args):
            manual = args.manual.read_text()
            if args.student == "DEMO001":
                self.assertEqual(manual, "Explicit override")
            else:
                self.assertIn("Array traversal", manual)
                self.assertIn("Print all array elements", manual)
            sample = json.loads(self.sample.read_text())
            sample["student"]["id"] = args.student
            (args.out / "evaluation.json").write_text(json.dumps(sample))
        with patch("portal_worker.evaluate", side_effect=fake) as evaluate:
            rows = self.result()
        self.assertEqual([r["status"] for r in rows], ["DRAFT","SKIPPED","DRAFT"])
        self.assertEqual(evaluate.call_count,2)
        self.assertEqual(rows[2]["handinId"],502)
        self.assertEqual(rows[2]["revision"],1)
        self.assertIn(worker.WARNING, rows[0]["evaluation"]["faculty_view"]["attention_flags"])
        self.assertIsNone(rows[1]["evaluation"])
        self.assertEqual(set(p.name for p in self.job.iterdir()),{"config.json","input.zip","result.json","timing.json"})

    def test_ocr_and_report_page_are_returned(self):
        from reports import publish
        def fake(args):
            sample = json.loads(self.sample.read_text())
            sample["student"]["id"] = args.student
            (args.out / "evaluation.json").write_text(json.dumps(sample))
            publish(args.out, sample, json.loads(args.transcript.read_text()), "File a.c\n1: int main;")
        report = dict(page_count=1, limitations=[], sections=[
            dict(section_id="R1", heading=None, pages=[1], text="Recorded <b>text</b>", legibility="medium")])
        def scan(files, out):
            (out / "transcript.json").write_text(json.dumps(report))
            return report
        with patch("portal_worker.scan", side_effect=scan), patch("portal_worker.evaluate", side_effect=fake):
            rows = self.result()
        self.assertEqual(rows[0]["transcript"], report)
        self.assertIn(worker.WARNING, rows[0]["reportHtml"])
        self.assertIn("Recorded &lt;b&gt;text", rows[0]["reportHtml"])
        self.assertNotIn("transcript", rows[1])
        # The text that was read is kept even if no report could be made.
        with patch("portal_worker.scan", side_effect=scan), patch("portal_worker.evaluate", side_effect=worker.NeedsModeration("Held")):
            row = self.result()[0]
        self.assertEqual((row["status"], row["message"], row["transcript"]), ("SKIPPED", "Held", report))
        self.assertNotIn("reportHtml", row)

    def test_crash_log_names_the_place_only(self):
        with patch("portal_worker.scan", return_value=dict(page_count=1, sections=[dict(text="A", legibility="medium")])), \
                patch("portal_worker.evaluate", side_effect=RuntimeError("private text")), self.assertLogs("evaluation") as logs:
            rows = self.result()
        self.assertEqual(rows[0]["message"], "Failed during evaluation. Review manually.")
        self.assertRegex(str(logs.output), r"failure=RuntimeError at=portal_worker\.py:\d+")
        self.assertNotIn("private text", str(logs.output) + json.dumps(rows))

    def test_hold_reason_and_notes(self):
        import io, zipfile, weekly
        def prepare(*names):
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as z:
                for name in names:
                    z.writestr(name, b"%PDF-1.4\n%%EOF" if name.endswith("pdf") else b"print(1)")
            with zipfile.ZipFile(data) as z, tempfile.TemporaryDirectory() as out:
                return weekly._prepare_student(z, Path(out), "DEMO", list(zip(range(1, 9), names, z.infolist())), structured=True)
        noted = prepare("r.pdf", "a.py", "README.md", "out.txt")
        self.assertEqual((noted["status"], noted["notes"], len(noted["code"])), ("ready", ["README.md", "out.txt"], 1))
        for names, reason in ((("a.pdf", "b.pdf", "a.py"), "Expected one PDF, found 2"),
                              (("a.pdf", "README.md"), "Missing valid source code"),
                              (("a.pdf", "a.py", "x.exe"), "Unsupported file type")):
            status, message, draft = worker.assess(prepare(*names), {}, None, None)
            self.assertEqual((status, draft), ("SKIPPED", None))
            self.assertIn(reason, message)

    def test_holds(self):
        with patch("portal_worker.scan",side_effect=[
                dict(page_count=1,sections=[dict(text="[illegible]",legibility="low")]),
                ValueError("private text")]), patch("portal_worker.evaluate") as model:
            rows = self.result()
        model.assert_not_called()
        self.assertEqual([r["status"] for r in rows],["SKIPPED","SKIPPED","FAILED"])
        self.assertNotIn("private text",json.dumps(rows))

    def test_empty_manual(self):
        (self.job / "manual-candidate.txt").write_text(" \f ")
        self.assertIsNone(worker.manual_for(self.job,{},dict(notes=[])))

    def test_selection(self):
        self.config.pop()
        self.configure()
        with self.assertRaises(ValueError):
            self.result()
        self.assertFalse((self.job / "result.json").exists())
