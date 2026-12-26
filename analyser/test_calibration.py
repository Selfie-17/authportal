"""Rubric invariants using synthetic code and fixed, private-reader substitutes."""
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from portal_worker import assess

from analyser import schema, sources
from calibration import NeedsModeration
from kit.validate_output import check
from question_review import parse_manual, split_python, review_questions
from question_scores import build_report
from test_questions import MANUAL, SOURCE, model, transcript


class CalibrationTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "lab.py"
        self.plan = parse_manual("Execute each program.\n" + MANUAL)
        self.report = transcript()
        self.report["sections"][1]["text"] += "\nSample Input and Output\n1 a b ab\n2 b c bc\n3 a c ac"

    def run_grade(self, source=SOURCE, calibrated=True, modify=None):
        self.path.write_text(source)
        items = review_questions(self.plan, self.report, split_python([self.path], 2), "test", model)
        if modify:
            modify(items)
        args = SimpleNamespace(ids=["Week"], lab="data_science_python_lab",
                               student="DEMO", calibrated=calibrated)
        result = build_report(args, self.plan, items, self.report, sources([self.path]))
        self.assertFalse(check(result, schema("output"), args.ids))
        self.assertNotIn("viva_check", json.dumps(result["student_view"]))
        return result["faculty_view"]["question_reviews"]

    def live_review(self, manual_text, source=SOURCE):
        self.path.write_text(source)
        manual = self.path.with_name("manual.txt")
        manual.write_text(manual_text)
        def scan(files, out):
            report = dict(self.report, schema_version="1.0", limitations=[])
            (out / "transcript.json").write_text(json.dumps(report))
            return report
        with patch("portal_worker.scan", scan), patch("analyser.infer", model):
            return assess(dict(status="ready", pdf="lab.pdf", code=[self.path.name], student_id="DEMO"),
                          dict(profile="data_science_python_lab", experimentIds=["Week"]),
                          self.path.parent, manual)

    def test_live_rubric_selection(self):
        for text, expected in ((MANUAL, 88), ("Execute each program.\n" + MANUAL, 73)):
            state, message, result = self.live_review(text)
            self.assertEqual(state, "DRAFT", message)
            self.assertEqual(result["faculty_view"]["question_reviews"][0]["total"], expected)

    def test_live_v3_moderation(self):
        for source in ("print(1)", "#1. Read\nprint(1)"):
            state, message, result = self.live_review("Execute each program.\n" + MANUAL, source)
            self.assertEqual(state, "SKIPPED", message)
            self.assertIn("mapping", message)
            self.assertIsNone(result)

    def test_same_evidence_replaces_credit_once(self):
        older, normal = self.run_grade(calibrated=False)
        inactive, other = self.run_grade()
        self.assertEqual(older["total"], 88)
        self.assertEqual(inactive["total"], 73)
        self.assertEqual(inactive["scores"], dict(D1=5, D2=8, D3=20, D4=20, D5=20))
        self.assertEqual(other, normal)
        self.assertEqual(other["total"], 100)

    def test_restoring_activation_restores_delivery_credit(self):
        first, _ = self.run_grade(SOURCE.replace("'''", ""))
        self.assertEqual(first["total"], 100)
        self.assertFalse(first["deductions"])

    def test_heading_and_placeholder_cannot_earn_implementation_credit(self):
        for content in ("", "pass", "..."):
            with self.subTest(content=content):
                first, _ = self.run_grade("#1. Read\n" + content + "\n#2. Join\nprint('hello')")
                self.assertEqual(first["scores"]["D1"] + first["scores"]["D2"], 0)

    def test_manual_scope_and_missing_evidence(self):
        with self.assertRaises(NeedsModeration):
            self.run_grade(modify=lambda items: items[0].update(code=None))
        with self.assertRaises(NeedsModeration):
            self.run_grade(modify=lambda items: items[0].update(uncertain=True))
        with self.assertRaises(NeedsModeration):
            self.run_grade(modify=lambda items: items[0].update(rows=[]))
        with self.assertRaises(NeedsModeration):
            self.run_grade("#1. Read\nif :\n#2. Join\npass")
        self.plan = parse_manual(MANUAL)
        with self.assertRaises(NeedsModeration):
            self.run_grade()

    def test_material_difference_is_independent_of_activity(self):
        self.report["sections"][0]["text"] = "Question No. 1\nCode: x='A'\nprint(x)\nNo input required"
        inactive = self.run_grade()[0]
        active = self.run_grade(SOURCE.replace("'''", ""))[0]
        self.assertEqual(inactive["scores"]["D4"], 10)
        self.assertEqual(active["scores"]["D4"], 10)
        self.assertEqual(active["total"] - inactive["total"], 27)
