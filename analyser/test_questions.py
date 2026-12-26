"""Synthetic evidence only. No model, database, or execution of submitted code."""
import json
import os
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import requests

from analyser import schema, sources, transcribe
from kit.validate_output import check
from portal_agent import Job
from question_review import parse_manual, records, review_questions, split_python, test_rows
from question_scores import build_report, numeric_checks, intended_tree
from review_cache import cached, directory, expire

MANUAL = """Observations need aim, description, code and at least 3 different test cases.
3. Sample Format
1. Always display the word example.
4. Questions to Be Covered
1. Read a message and display it.
2. Join two strings.
"""
SOURCE = """'''#1. Read
x = input()
print(x)'''
#2. Join
a = input()
b = input()
print(a+b)
"""
PAGES = ["Question No.: 1 Write a message\nCode: x=input()\nprint(x)",
         "Sample Input and Output\n1 A A\n2 B B\n3 C C\nQuestion No.: 2 Join\nCode: a=input()\nb=input()\nprint(a + ' ' + b)"]


def transcript():
    return dict(page_count=2, sections=[dict(section_id=f'R{i}', text=text, legibility="medium",
                                             pages=[i], heading=None) for i,text in enumerate(PAGES, 1)])


def model(model, prompt, body, spec, stage):
    props = spec['properties']
    result = dict(logic='meets', cases='uncertain', match='material', layout='complete',
                  code_quote=props['code_quote']['enum'][0], record_quote=props['record_quote']['enum'][0])
    if stage == 'question':
        return dict(result, reasoning='Unverified candidate', viva='Explain this output?', answer='Example')
    assert 'Unverified candidate' not in body
    return dict(result, justification='Review', viva_check='review')


class ReviewTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.code = self.root / "example.py"
        self.code.write_text(SOURCE)
        env = patch.dict(os.environ, RGUKT_REVIEW_CACHE=str(self.root / "cache"))
        env.start()
        self.addCleanup(env.stop)
        self.plan = parse_manual(MANUAL)

    def review(self, infer=model):
        return review_questions(self.plan, transcript(), split_python([self.code], 2), "local", infer)

    def test_manual_and_page_boundaries(self):
        self.assertEqual(self.plan["tests"], 3)
        self.assertNotIn("word example", self.plan["rules"])
        self.assertEqual(len(self.plan["tasks"]), 2)
        self.assertIsNone(parse_manual("No numbered section"))
        pages = records(transcript(), 2)
        self.assertEqual(list(pages[1]), ["1", "2"])
        self.assertEqual(len(test_rows(pages[1])), 3)
        self.assertNotIn("message", pages[2]["2"])

    def test_static_activity(self):
        blocks = split_python([self.code], 2)
        self.assertEqual([b["state"] for b in blocks.values()], ["string_literal", "active"])
        self.code.write_text('#1.\n# print(123)\n#2.\nif x != 0:\n    print(5 / x)')
        blocks = split_python([self.code], 2)
        self.assertEqual(blocks[1]["state"], "comments_only")
        self.assertFalse(blocks[2]["checks"])
        self.code.write_text("#1.\n  broken = \n")
        self.assertEqual(split_python([self.code], 1)[1]["state"], "syntax_error")
        self.code.write_text("#1.\na=input()\nb=input()\nprint(a/b)\nexec(a)")
        self.assertEqual(len(split_python([self.code], 1)[1]["checks"]), 2)

    def test_numeric_mismatch_advisory(self):
        self.code.write_text("#1.\na=int(input())\nb=int(input())\nprint(a+b)\nprint(a-b)")
        tree = intended_tree(split_python([self.code], 1)[1])
        self.assertFalse(numeric_checks(tree, ["4 2 6 2"]))
        self.assertTrue(numeric_checks(tree, ["4 2 9 2"]))

    def test_retry_reuses_passes_and_isolates_changed_source(self):
        calls = []
        def failing(*args, **kw):
            calls.append(kw["stage"])
            if len(calls) in (4, 5):
                raise requests.Timeout()
            return model(*args, **kw)
        with self.assertRaises(requests.Timeout):
            self.review(failing)
        self.review(failing)
        self.assertEqual(calls, ["question","verification","question","verification","verification","verification"])
        self.code.write_text(SOURCE.replace("a+b","b+a"))
        self.review(failing)
        self.assertEqual(len(calls), 8)

    def test_cache_permissions_expiry(self):
        cached("page", ["private"], lambda: "evidence")
        path = next(directory().iterdir())
        self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        os.utime(path, (0, 0))
        expire(directory())
        self.assertFalse(path.exists())

    def test_draft_and_tampering(self):
        items = self.review()
        args = SimpleNamespace(ids=["Test"], student="DEMO", lab="data_science_python_lab")
        result = build_report(args, self.plan, items, transcript(), sources([self.code]))
        first, second = result["faculty_view"]["question_reviews"]
        self.assertEqual(set(first["deductions"]), {"D2"})
        self.assertEqual(second["deductions"], {})
        self.assertIn("space", second["observations"][0])
        self.assertNotIn("Unverified candidate", json.dumps(result))
        for q in (first, second):
            self.assertNotIn(q["answer"], json.dumps(result["student_view"]))
            self.assertNotIn(q["viva"], json.dumps(result["student_view"]))
        self.assertFalse(check(result, schema("output"), args.ids))
        first["total"] += 1
        self.assertTrue(check(result, schema("output"), args.ids))

    def test_second_read_and_progress(self):
        with patch("analyser.orient", return_value=(b"page",90)), patch("analyser.read_page",
                side_effect=["[illegible]", "clearer text"]) as read:
            self.assertEqual(transcribe(b"page", False), ("clearer text",90,True))
            self.assertTrue(read.call_args.kwargs["enhanced"])
        job = Job(None, dict(id="x",lease="l",assignments=[]))
        job.track("stage=verification question=2 total=5")
        job.track("private contents")
        self.assertEqual(job.progress, {"stage":"verification","current":2,"total":5})
