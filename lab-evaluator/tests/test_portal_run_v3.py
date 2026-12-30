"""A V3 job: the text comes with the job, the package has no record PDF, and the fake model never gets a picture."""
import json
import re
import subprocess
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import portal_run
import portal_run_v3
from pipeline.ingest import kit_folder, pdf_pages
from pipeline.llm import Review
from pipeline.ocr import Halt
from tests.fake_ollama import FakeOllama
from tests.test_portal_run import FREE, add_file, rebuilt

PAGES = [dict(page=1, status="ok", text="Aim: To add the values of an array.\nif a => b:\n    prnt(Zebra)", unclear=False),
         dict(page=2, status="ok", text="Sum = [?]", unclear=True)]


def one_student(work, student, more=lambda files: None):
    """Only this student, without the report PDF, as the portal sends it."""
    def change(files):
        batches = [n for n in files if n.endswith("/batch.json")]
        root = json.loads(files["manifest.json"])
        for path in batches:
            batch, folder = json.loads(files[path]), path.rsplit("/", 1)[0] + "/"
            if batch["work_id"] != work:
                root["batches"] = [b for b in root["batches"] if b["batch_path"] != path]
                for name in [n for n in files if n.startswith(folder)]:
                    del files[name]
                continue
            batch["students"] = [s for s in batch["students"] if s["student_id"] == student]
            files[path] = json.dumps(batch).encode()
            for name in [n for n in files if "/submissions/" in n and f"/{student}/" not in n]:
                del files[name]
        root["batch_count"] = 1
        files["manifest.json"] = json.dumps(root).encode()
        meta_path = next(n for n in files if n.endswith(f"{student}/metadata.json"))
        meta = json.loads(files[meta_path])
        for report in meta["report_files"]:
            del files[meta_path.replace("metadata.json", report["path"])]
        meta["report_files"] = []
        files[meta_path] = json.dumps(meta).encode()
        more(files)
    return change


class PortalJobV3(unittest.TestCase):
    def setUp(self):
        folder = kit_folder("v2.2")
        for name, value in (("KIT", folder), ("PROMPTS", folder / "prompts")):
            change = patch.object(portal_run, name, value)
            change.start()
            self.addCleanup(change.stop)
        # Whatever happens, no program for pictures or OCR may start.
        for name in ("pipeline.ocr.render", "portal_run.Pages", "portal_run.PaddleEngine", "pipeline.second_reading.look"):
            change = patch(name, side_effect=AssertionError(f"V3 must not use {name}"))
            change.start()
            self.addCleanup(change.stop)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.job = Path(tmp.name)

    def run_job(self, pages=PAGES, change=None, guard=lambda c, first=False: None, wait=FREE, script=None, **extraction):
        rebuilt(self.job / "input.zip", change or one_student(42, "DEMO001"))
        (self.job / "config.json").write_text(json.dumps(dict(evaluator="V3", extraction=dict(dict(model="gemini-test", pages=pages), **extraction),
                                                              assignments=[dict(workId=42, profile="oop_java_lab", manual="", experimentIds=["Week 1"])])))
        with FakeOllama(script=script) as fake:
            portal_run_v3.run(self.job, fake.client, guard, wait)
            self.requests = fake.requests
        result = json.loads((self.job / "result.json").read_text())
        self.assertEqual((result["evaluator"], result["evaluatorVersion"]), ("V3", "3"))
        self.assertEqual(sorted(p.name for p in self.job.iterdir()), ["config.json", "input.zip", "result.json", "timing.json"])
        self.times = json.loads((self.job / "timing.json").read_text())
        row, = result["results"]
        return row

    def test_the_saved_text_is_evaluated_without_any_picture(self):
        row = self.run_job()
        self.assertEqual((row["status"], row["studentId"], row["handinId"], row["revision"]), ("DRAFT", "DEMO001", 501, 1))
        prompt = "".join(m["content"] for r in self.requests for m in r["messages"])
        self.assertIn("prnt(Zebra)", prompt)  # exactly as the student wrote it
        self.assertIn('<file name="main.c"', prompt)
        self.assertNotIn("DEMO00", prompt)
        self.assertFalse(any("images" in m for r in self.requests for m in r["messages"]))
        self.assertIn("Evaluator V3", row["reportHtml"])
        self.assertNotIn("Evaluator V2", row["reportHtml"] + row["studentHtml"])
        self.assertIn("page(s) 2 was not clear", row["message"])
        self.assertEqual([s["text"] for s in row["transcript"]["sections"]], [p["text"] for p in PAGES])
        self.assertEqual(row["evaluation"]["inputs_summary"]["lab_profile"], "oop_java_lab")

    def test_only_the_steps_that_ran_have_times(self):
        with self.assertLogs(portal_run.log, "INFO") as logs:
            self.run_job()
        stages = list(dict.fromkeys(m for m in (r.getMessage() for r in logs.records) if m.startswith("stage=")))
        self.assertEqual(stages, ["stage=code_analysis", "stage=question_checks", "stage=scoring"])  # the words that portal_agent.py knows
        self.assertEqual([s["step"] for s in self.times["steps"]], ["prepare", "gpu_wait"])
        events, = [s["events"] for s in self.times["students"]]
        steps = [e["step"] for e in events]
        self.assertEqual((set(steps), steps[-1]), ({"model", "report", "evaluation"}, "evaluation"))
        self.assertTrue(all(type(v) in (int, float) or re.fullmatch("[a-z_0-9]+", v) for e in events for v in e.values()))

    def test_unread_pages_are_no_missing_answer(self):
        unread = [*PAGES, dict(page=3, status="unread", text="")]
        row = self.run_job(unread)
        self.assertEqual(row["status"], "DRAFT")
        self.assertIn("could not read record page(s) 3", row["message"])
        self.assertIn("[illegible]", row["transcript"]["sections"][2]["text"])
        row = self.run_job([dict(p, status="unread", text="") for p in PAGES])
        self.assertEqual((row["status"], row["evaluation"]), ("NEEDS_REVIEW", None))

    def test_a_gap_or_a_record_pdf_in_the_package_is_refused(self):
        for pages in ([], PAGES[1:], [dict(PAGES[0], text="")], [dict(PAGES[0], status="failed")]):
            with self.assertRaises(ValueError):
                self.run_job(pages)
        with self.assertRaises(ValueError):
            def keep(files):
                one = {n: d for n, d in files.items()}
                one_student(42, "DEMO001")(files)
                name = next(n for n in one if "DEMO001/report/" in n)
                meta = name.split("report/")[0] + "metadata.json"
                files[name], files[meta] = one[name], one[meta]
            self.run_job(change=keep)
        self.assertFalse((self.job / "result.json").exists())

    def test_a_busy_gpu_fails_so_that_only_the_evaluation_is_repeated(self):
        def busy(*_, **__):
            raise Halt("busy")
        for options in (dict(wait=busy), dict(guard=busy)):
            row = self.run_job(**options)
            self.assertEqual(row["status"], "FAILED")
            self.assertIn("so V3 stopped", row["message"])

    def test_other_problems_need_review_with_the_reason(self):
        row = self.run_job(change=one_student(42, "DEMO001", add_file("extra.zip", b"PK\5\6" + bytes(18))))
        self.assertEqual(row["status"], "NEEDS_REVIEW")
        self.assertIn("V3 cannot read this file type: .zip", row["message"])
        row = self.run_job(note="Check the typed PDF by hand: Output.pdf.")
        self.assertIn("Output.pdf", row["message"])
        self.assertNotIn("Output.pdf", row["studentHtml"])

    def test_malformed_answers_end_in_a_review_and_not_in_a_mark(self):
        row = self.run_job(script=dict(evaluator=[lambda value: dict(done=True, done_reason="stop", eval_count=5, message=dict(content="no JSON"))] * 3))
        self.assertEqual((row["status"], row["evaluation"]), ("NEEDS_REVIEW", None))

    def test_the_local_model_never_gets_a_picture(self):
        client = portal_run_v3.TextOnly("m", "http://127.0.0.1:9")
        with self.assertRaises(RuntimeError):
            client.request("/api/chat", dict(messages=[dict(role="user", content="x", images=["AA=="])]))
        with self.assertRaises(Halt):
            client.request("/api/chat", dict(messages=[dict(role="user", content="x")]))

    def test_blank_pages(self):
        for count in (1, 3, 40):
            data = portal_run_v3.blank_pdf(count)
            self.assertEqual(pdf_pages(data), count)
            text = subprocess.run(["/usr/bin/pdftotext", "-", "-"], input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            self.assertEqual((text.stdout.strip(), text.stderr), (b"", b""))


class OneReadingTests(unittest.TestCase):
    pages = {1: "if a => b:\n    retrun x\ntotal = [?] + 4\nteh sum", 2: "teh end recieve"}

    def ask(self, wrote, correct, **more):
        return portal_run_v3.OneReading(self.pages).of(dict(dict(wrote=wrote, correct=correct, page=1, ocr_doubt=False), **more), [1])

    def test_small_signs_go_to_faculty_and_large_mistakes_to_the_student(self):
        self.assertIsNone(self.ask("retrun x", "retrun x;"))
        self.assertTrue(self.ask("if a => b", "if a >= b"))  # the order of two signs is not a doubtful stroke, as in V2.1
        self.assertIsNone(self.ask("total = [?] + 4", "total = a + 4"))
        self.assertIsNone(self.ask("for i in range(5):", "while running:", ocr_doubt=True))
        self.assertTrue(self.ask("print(total)", "return sum(values) / len(values)"))

    def test_a_word_counts_when_it_stands_there_twice(self):
        words = portal_run_v3.OneReading(self.pages)
        self.assertTrue(words.word(dict(wrote="teh sum", correct="the sum", page=1), [1]))
        self.assertIsNone(words.word(dict(wrote="recieve", correct="receive", page=2), [2]))


if __name__ == "__main__":
    unittest.main()
