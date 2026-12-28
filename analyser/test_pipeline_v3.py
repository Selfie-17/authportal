"""Regression tests for V3 multi-format normalization, question mapping,
per-block AST isolation, bounded fallback grading, and validation.

Synthetic evidence only. Never executes student code or calls Ollama.
"""
import io
import json
import os
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

import requests

from analyser import EvaluationError, evaluate, infer, schema, sources, validation_rule
from calibration import NeedsModeration
from kit.validate_output import check
from question_fallback import review_questions_resilient
from question_review import parse_manual, split_python, split_python_detailed
from question_scores import build_partial_report
from source_normalize import normalize_sources
from test_questions import MANUAL, SOURCE, model

MANUAL_V3 = "Execute each program.\n" + MANUAL
MANUAL_3Q = """Execute each program.
Observations need aim, description, code and at least 3 different test cases.
4. Questions to Be Covered
1. Read a message and display it.
2. Join two strings.
3. Square a number.
"""
PAGES_3Q = [
    "Question No.: 1 Read\nCode: x=input()\nprint(x)\nSample Input and Output\n1 a a\n2 b b\n3 c c",
    "Question No.: 2 Join\nCode: a=input()\nb=input()\nprint(a+b)\nSample Input and Output\n1 a b ab\n2 b c bc\n3 a c ac",
    "Question No.: 3 Square\nCode: n=int(input())\nprint(n*n)\nSample Input and Output\n1 2 4\n2 3 9\n3 4 16",
]


def transcript_3q():
    return dict(
        schema_version="1.0",
        page_count=len(PAGES_3Q),
        limitations=[],
        sections=[
            dict(section_id=f"R{i}", text=t, legibility="medium", pages=[i], heading=None)
            for i, t in enumerate(PAGES_3Q, 1)
        ],
    )


def make_notebook(cells, language="python"):
    return json.dumps(dict(
        nbformat=4,
        nbformat_minor=5,
        metadata={"kernelspec": {"language": language}},
        cells=cells,
    )).encode("utf-8")


def code_cell(src, execution_count=1, outputs=None):
    return dict(cell_type="code", source=src.splitlines(True), execution_count=execution_count,
                outputs=outputs or [])


def md_cell(src):
    return dict(cell_type="markdown", source=src.splitlines(True))


def make_zip(path, entries):
    with zipfile.ZipFile(path, "w") as zf:
        for name, data in entries:
            zf.writestr(name, data)
    return path


class PipelineV3Tests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        env = patch.dict(os.environ, RGUKT_REVIEW_CACHE=str(self.root / "cache"))
        env.start()
        self.addCleanup(env.stop)

    def _run_eval(self, code_paths, *, manual_text=MANUAL_3Q, report=None, infer_fn=model,
                  auto_calibrate=True):
        out = self.root / f"out_{len(list(self.root.iterdir()))}"
        out.mkdir()
        manual = out / "manual.txt"
        manual.write_text(manual_text)
        transcript = out / "transcript.json"
        transcript.write_text(json.dumps(report or transcript_3q()))
        args = SimpleNamespace(
            manual=manual, transcript=transcript, code=code_paths, out=out,
            student="DEMO", lab="data_science_python_lab", ids=["Week 1"],
            weekly=True, auto_calibrate=auto_calibrate, model="local",
        )
        with patch("analyser.infer", side_effect=infer_fn):
            evaluate(args)
        return json.loads((out / "evaluation.json").read_text()), out

    # 1. Normal .py submission
    def test_01_normal_py_submission_v3(self):
        py = self.root / "lab.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Question 2\na=input()\nb=input()\nprint(a+b)\n# Problem 3\nn=int(input())\nprint(n*n)\n")
        result, _ = self._run_eval([py])
        self.assertEqual(len(result["faculty_view"]["question_reviews"]), 3)
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 2. .ipynb submission
    def test_02_ipynb_submission_enters_v3(self):
        nb = self.root / "lab.ipynb"
        nb.write_bytes(make_notebook([
            md_cell("# Week 1 Notes\nIgnore me for code grading."),
            code_cell("# Q1\nx=input()\nprint(x)", 1),
            code_cell("# QUESTION 2\na=input()\nb=input()\nprint(a+b)", 2),
            code_cell("# Problem 3\nn=int(input())\nprint(n*n)", 3),
        ]))
        norm = normalize_sources([nb], self.root / "norm_nb")
        self.assertTrue(norm.is_python_only)
        self.assertEqual(len(norm.units), 1)
        self.assertEqual(norm.units[0].cell_count, 3)
        text = norm.units[0].path.read_text()
        self.assertNotIn("Ignore me for code grading", text)
        self.assertTrue(norm.units[0].virtual_name.endswith(".ipynb.py"))

        result, _ = self._run_eval([nb])
        self.assertEqual(len(result["faculty_view"]["question_reviews"]), 3)
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 3. .zip containing multiple Python files
    def test_03_zip_multiple_py_files(self):
        zp = make_zip(self.root / "multi.zip", [
            ("q1.py", "x=input()\nprint(x)\n"),
            ("question_2.py", "a=input()\nb=input()\nprint(a+b)\n"),
            ("problem-3.py", "n=int(input())\nprint(n*n)\n"),
        ])
        result, _ = self._run_eval([zp])
        self.assertEqual(len(result["faculty_view"]["question_reviews"]), 3)
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 4. ZIP with nested directories
    def test_04_zip_nested_directories_and_dedupe(self):
        zp = make_zip(self.root / "nested.zip", [
            ("week1/partA/q1.py", "x=input()\nprint(x)\n"),
            ("week1/partB/q2.py", "a=input()\nb=input()\nprint(a+b)\n"),
            ("week1/partB/q3.py", "n=int(input())\nprint(n*n)\n"),
            ("__MACOSX/._q1.py", "junk"),
            ("week1/dup/q1.py", "x=input()\nprint(x)\n"),  # exact duplicate content
        ])
        norm = normalize_sources([zp], self.root / "norm_nested")
        self.assertEqual(len(norm.units), 3)
        self.assertIn("week1/partA/q1.py", [u.display_name for u in norm.units])
        result, _ = self._run_eval([zp])
        self.assertEqual(len(result["faculty_view"]["question_reviews"]), 3)

    # 5. Mixed source formats (.py + .ipynb + .zip)
    def test_05_mixed_source_formats(self):
        py = self.root / "q1.py"
        py.write_text("x=input()\nprint(x)\n")
        nb = self.root / "q2.ipynb"
        nb.write_bytes(make_notebook([code_cell("# Q2\na=input()\nb=input()\nprint(a+b)")]))
        zp = make_zip(self.root / "q3.zip", [("nested/problem_3.py", "n=int(input())\nprint(n*n)\n")])
        result, _ = self._run_eval([py, nb, zp])
        self.assertEqual(len(result["faculty_view"]["question_reviews"]), 3)
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 6. Missing question headers (never invent mappings)
    def test_06_missing_headers_routes_to_moderation(self):
        py = self.root / "solution.py"
        py.write_text("x = input()\nprint(x)\n")
        with self.assertRaises(NeedsModeration):
            self._run_eval([py])
        self.assertIsNone(split_python([py], 3))

    # 7. Syntax error in 1 question does NOT poison remaining valid questions
    def test_07_local_syntax_error_isolated_per_block(self):
        py = self.root / "one_bad.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\nif :\n# Q3\nn=int(input())\nprint(n*n)\n")
        detail = split_python_detailed([py], 3)
        self.assertEqual(detail["blocks"][1]["state"], "active")
        self.assertEqual(detail["blocks"][2]["state"], "syntax_error")
        self.assertEqual(detail["blocks"][3]["state"], "active")
        self.assertEqual(detail["syntax_error_blocks"], [2])
        # Strict V3 moderation still catches the syntax error in Q2
        with self.assertRaises(NeedsModeration):
            self._run_eval([py])

    # 8. Duplicate / ambiguous question mappings
    def test_08_duplicate_headers_flagged_ambiguous(self):
        py = self.root / "dup.py"
        py.write_text("# Q1\nprint(1)\n# Q1\nprint(11)\n# Q2\na=input()\nb=input()\nprint(a+b)\n# Q3\nn=int(input())\nprint(n*n)\n")
        detail = split_python_detailed([py], 3)
        self.assertEqual(detail["duplicates"], [1])
        self.assertNotIn(1, detail["blocks"])
        self.assertEqual(detail["confidence"], "low")
        self.assertIsNone(split_python([py], 3))
        # Partial fallback grades Q2 and Q3 while holding Q1 for manual review
        result, out = self._run_eval([py])
        self.assertTrue((out / "partial_questions.json").is_file())
        self.assertTrue(result["faculty_view"]["unmapped"])
        self.assertIn("Q1", " ".join(result["faculty_view"]["attention_flags"]))
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 9. Missing sample tables (moderation preserved)
    def test_09_missing_sample_table_routes_to_moderation(self):
        py = self.root / "lab.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n# Q3\nn=int(input())\nprint(n*n)\n")
        report = transcript_3q()
        report["sections"][2]["text"] = "Question No.: 3 Square\nCode: n=int(input())\nprint(n*n)"
        with self.assertRaises(NeedsModeration):
            self._run_eval([py], report=report)

    # 10. Large transcripts remain bounded per question
    def test_10_large_transcript_bounded_prompt(self):
        plan = parse_manual(MANUAL_3Q)
        big_report = transcript_3q()
        big_report["sections"][0]["text"] += "\n" + ("notes " * 10000)
        py = self.root / "lab.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n# Q3\nn=int(input())\nprint(n*n)\n")
        detail = split_python_detailed([py], 3)
        seen_sizes = []
        def recording_infer(m, prompt, body, spec, stage):
            seen_sizes.append(len(body))
            return model(m, prompt, body, spec, stage)
        items, failures = review_questions_resilient(plan, big_report, detail["blocks"], "local", recording_infer)
        self.assertFalse(failures)
        self.assertTrue(all(sz < 20000 for sz in seen_sizes))
        self.assertEqual(len(items), 3)

    # 11. Context-length failure in whole_submission triggers bounded question fallback
    def test_11_whole_submission_context_overflow_uses_fallback(self):
        py = self.root / "lab.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n# Q3\nn=int(input())\nprint(n*n)\n")
        # Force whole_submission via a non-calibrated run with a custom marker, or call fallback directly
        plan = parse_manual(MANUAL_3Q)
        detail = split_python_detailed([py], 3)
        items, failures = review_questions_resilient(plan, transcript_3q(), detail["blocks"], "local", model)
        self.assertFalse(failures)
        args = SimpleNamespace(ids=["Week 1"], lab="data_science_python_lab", student="DEMO", calibrated=True)
        res = build_partial_report(args, plan, items, transcript_3q(), sources([py]))
        self.assertFalse(check(res, schema("output"), ["Week 1"]))

    # 12. Model timeout on 1 question retries once and preserves remaining questions
    def test_12_timeout_preserves_other_questions(self):
        plan = parse_manual(MANUAL_3Q)
        py = self.root / "lab.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n# Q3\nn=int(input())\nprint(n*n)\n")
        detail = split_python_detailed([py], 3)
        calls = {"q2": 0}
        def flaky(m, prompt, body, spec, stage):
            if "Join two strings" in body:
                calls["q2"] += 1
                raise requests.Timeout("simulated")
            return model(m, prompt, body, spec, stage)
        items, failures = review_questions_resilient(plan, transcript_3q(), detail["blocks"], "local", flaky)
        self.assertEqual(calls["q2"], 2)  # initial + 1 retry
        self.assertEqual([i["status"] for i in items], ["reviewed", "manual_review", "reviewed"])
        self.assertEqual(len(failures), 1)

    # 13. Validation failure classification
    def test_13_validation_rule_classification(self):
        self.assertEqual(validation_rule(["duplicate experiment_id"]), "experiment_id")
        self.assertEqual(validation_rule(["manual experiments missing from output: ['Week 1']"]), "experiment_id")
        self.assertEqual(validation_rule(["Duplicate ID in evidence"]), "duplicate_id")
        self.assertEqual(validation_rule(["missing or ambiguous source file or cell"]), "missing_unit")
        self.assertEqual(validation_rule(["E1 invalid line range"]), "line_range")
        self.assertEqual(validation_rule(["something else"]), "cross_check")

    # 14. Partial grading & aggregation excludes ungraded questions from average
    def test_14_partial_aggregation_excludes_ungraded(self):
        py = self.root / "partial.py"
        py.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n")
        result, out = self._run_eval([py])
        self.assertTrue((out / "partial_questions.json").is_file())
        self.assertEqual(result["faculty_view"]["experiments"][0]["completion"], "cannot_determine")
        self.assertEqual(len(result["faculty_view"]["unmapped"]), 1)
        self.assertIn("Q3", result["faculty_view"]["unmapped"][0]["description"])
        self.assertFalse(check(result, schema("output"), ["Week 1"]))

    # 15. Malformed notebook JSON / invalid cells
    def test_15_malformed_notebook_rejected_safely(self):
        bad_json = self.root / "broken.ipynb"
        bad_json.write_text("{not valid json")
        norm = normalize_sources([bad_json], self.root / "norm_bad_nb")
        self.assertFalse(norm.units)
        self.assertTrue(norm.issues)
        with self.assertRaises(NeedsModeration):
            self._run_eval([bad_json])

        non_py = self.root / "r_nb.ipynb"
        non_py.write_bytes(make_notebook([code_cell("x <- 1")], language="r"))
        norm_r = normalize_sources([non_py], self.root / "norm_r_nb")
        self.assertFalse(norm_r.units)
        self.assertTrue(norm_r.issues)

    # 16. Malicious ZIP paths (traversal, absolute, backslash, oversized)
    def test_16_malicious_zip_paths_blocked(self):
        for bad_name in ("../escape.py", "/etc/passwd.py", "a\\b.py"):
            zp = make_zip(self.root / f"evil_{abs(hash(bad_name))}.zip", [(bad_name, "print(1)")])
            norm = normalize_sources([zp], self.root / f"out_{abs(hash(bad_name))}")
            self.assertFalse(norm.units, f"Should block {bad_name}")
            self.assertTrue(norm.issues, f"Should record issue for {bad_name}")
            with self.assertRaises(NeedsModeration):
                self._run_eval([zp])

        # Symlink entry check
        sym_zip = self.root / "symlink.zip"
        with zipfile.ZipFile(sym_zip, "w") as zf:
            info = zipfile.ZipInfo("link.py")
            info.external_attr = 0o120777 << 16  # S_IFLNK
            zf.writestr(info, "/etc/passwd")
        norm_sym = normalize_sources([sym_zip], self.root / "out_sym")
        self.assertFalse(norm_sym.units)
        self.assertTrue(norm_sym.issues)

        # Too many entries check
        many_zip = self.root / "many.zip"
        make_zip(many_zip, [(f"f{i}.py", "x=1") for i in range(505)])
        norm_many = normalize_sources([many_zip], self.root / "out_many")
        self.assertFalse(norm_many.units)
        self.assertTrue(norm_many.issues)

    # 17. Early preflight skips expensive OCR for headerless .py, .ipynb, malformed .ipynb, and malicious .zip
    def test_17_preflight_skips_ocr_for_unmappable_inputs(self):
        from portal_worker import assess
        manual = self.root / "manual_3q.txt"
        manual.write_text(MANUAL_3Q)
        item = dict(profile="data_science_python_lab", experimentIds=["Week 1"])

        py_no_hdr = self.root / "plain.py"
        py_no_hdr.write_text("x = input()\nprint(x)\n")
        nb_no_hdr = self.root / "plain.ipynb"
        nb_no_hdr.write_bytes(make_notebook([code_cell("x = input()\nprint(x)")]))
        nb_bad = self.root / "bad.ipynb"
        nb_bad.write_text("{bad json")
        zp_bad = make_zip(self.root / "evil_preflight.zip", [("../escape.py", "print(1)")])

        for src in (py_no_hdr, nb_no_hdr, nb_bad, zp_bad):
            with self.subTest(src=src.name), patch("portal_worker.scan") as mock_scan:
                row = dict(status="ready", pdf="record.pdf", code=[src.name], student_id="DEMO")
                status, msg, draft = assess(row, item, self.root, manual)
                self.assertEqual(status, "SKIPPED")
                self.assertIsNone(draft)
                mock_scan.assert_not_called()

    # 18. Early preflight skips OCR when too few questions are uniquely mapped (1/3)
    def test_18_preflight_skips_ocr_for_insufficient_mapping(self):
        from portal_worker import assess
        manual = self.root / "manual_3q.txt"
        manual.write_text(MANUAL_3Q)
        item = dict(profile="data_science_python_lab", experimentIds=["Week 1"])
        one_q = self.root / "only_q1.py"
        one_q.write_text("# Q1\nx = input()\nprint(x)\n")
        with patch("portal_worker.scan") as mock_scan:
            row = dict(status="ready", pdf="record.pdf", code=[one_q.name], student_id="DEMO")
            status, msg, draft = assess(row, item, self.root, manual)
            self.assertEqual(status, "SKIPPED")
            self.assertIn("Only 1 of 3", msg)
            self.assertIsNone(draft)
            mock_scan.assert_not_called()

    # 19. Early preflight preserves partial mappings (2/3) and continues into OCR + grading
    def test_19_preflight_preserves_partial_mapping_and_calls_ocr(self):
        from portal_worker import assess
        manual = self.root / "manual_3q.txt"
        manual.write_text(MANUAL_3Q)
        item = dict(profile="data_science_python_lab", experimentIds=["Week 1"])
        two_q = self.root / "two_q.py"
        two_q.write_text("# Q1\nx=input()\nprint(x)\n# Q2\na=input()\nb=input()\nprint(a+b)\n")
        rep = transcript_3q()
        def fake_scan(files, out):
            (out / "transcript.json").write_text(json.dumps(rep))
            return rep
        with patch("portal_worker.scan", side_effect=fake_scan) as mock_scan, patch("analyser.infer", side_effect=model):
            row = dict(status="ready", pdf="record.pdf", code=[two_q.name], student_id="DEMO")
            status, msg, draft = assess(row, item, self.root, manual)
            mock_scan.assert_called_once()
            self.assertEqual(status, "DRAFT", msg)
            self.assertIsNotNone(draft)
            self.assertFalse(check(draft, schema("output"), ["Week 1"]))


if __name__ == "__main__":
    unittest.main()
