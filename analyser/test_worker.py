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
        self.assertEqual(set(p.name for p in self.job.iterdir()),{"config.json","input.zip","result.json"})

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
