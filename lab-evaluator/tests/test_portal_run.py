"""A whole portal job with the synthetic export, a fake OCR engine and a fake model. No GPU, no portal."""
import hashlib
import json
import logging
import re
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import portal_run
from pipeline.ingest import kit_folder
from pipeline.ocr import Halt
from tests.fake_ollama import FakeOllama
from tests.test_code_reader import text_pdf

FIXTURE = Path(__file__).resolve().parents[2] / "analyser/portal-fixture.zip"
FREE = lambda: None  # noqa: E731


class Engine:
    settings, peak_gpu_mib, metrics = {"model": "fake-ocr"}, None, {}
    answer = "Aim: To add the values of an array.\nSum = 6"

    def recognize(self, image):
        if isinstance(self.answer, Exception):
            raise self.answer
        return self.answer


def rebuilt(target, change):
    """The export with one more file for the first student, or without a manual. Checksums stay right."""
    with zipfile.ZipFile(FIXTURE) as old, zipfile.ZipFile(target, "w") as new:
        files = {n: old.read(n) for n in old.namelist()}
        change(files)
        for name, data in files.items():
            new.writestr(name, data)


def add_file(name, data):
    def change(files):
        path = next(n for n in files if n.endswith("DEMO001/metadata.json"))
        meta = json.loads(files[path])
        meta["code_files"].append(dict(meta["code_files"][0], file_id=999, original_filename=name, path=f"code/{name}",
                                       size_bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
        files[path] = json.dumps(meta).encode()
        files[path.replace("metadata.json", f"code/{name}")] = data
    return change


class PortalJob(unittest.TestCase):
    kit = "v2"
    fake_script = None

    def setUp(self):
        folder = kit_folder(self.kit)  # whatever settings.json says
        for name, value in (("KIT", folder), ("PROMPTS", folder / "prompts")):
            change = patch.object(portal_run, name, value)
            change.start()
            self.addCleanup(change.stop)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.job = Path(tmp.name)
        self.events = []
        handler = logging.Handler()
        handler.emit = lambda record: self.events.append(record.getMessage())
        portal_run.log.addHandler(handler)
        portal_run.log.setLevel(logging.INFO)
        self.addCleanup(portal_run.log.removeHandler, handler)

    def run_job(self, change=None, engine=Engine, guard=lambda c, first=False: None, wait=FREE, evaluator="V2", manual=""):
        rebuilt(self.job / "input.zip", change or (lambda files: None))
        (self.job / "config.json").write_text(json.dumps(dict(evaluator=evaluator, assignments=[
            dict(workId=w, profile="oop_java_lab", manual=manual, experimentIds=["Week 1"]) for w in (42, 57)])))
        with FakeOllama(script=self.fake_script) as fake:
            portal_run.run(self.job, engine, fake.client, guard, wait)
            self.requests = fake.requests
        result = json.loads((self.job / "result.json").read_text())
        self.assertEqual((result["evaluator"], result["evaluatorVersion"]), ("V2", portal_run.options()["kit"].removeprefix("v")))
        self.assertEqual(sorted(p.name for p in self.job.iterdir()), ["config.json", "input.zip", "result.json", "timing.json"])
        self.times = json.loads((self.job / "timing.json").read_text())
        return {r["studentId"]: r for r in result["results"]}

    def test_every_student_is_answered_with_both_reports(self):
        rows = self.run_job()
        self.assertEqual({s: r["status"] for s, r in rows.items()}, dict(DEMO001="DRAFT", DEMO002="DRAFT", DEMO003="SKIPPED"))
        row = rows["DEMO001"]
        self.assertEqual((row["workId"], row["handinId"], row["revision"]), (42, 501, 1))
        value = row["evaluation"]
        self.assertEqual((value["status"], value["student"]["id"], value["inputs_summary"]["lab_profile"],
                          value["inputs_summary"]["execution_verified"]), ("provisional", "DEMO001", "oop_java_lab", False))
        flags = value["faculty_view"]["attention_flags"]
        self.assertEqual(flags[0], portal_run.WARNING)
        self.assertTrue(any("typed instructions" in f for f in flags))
        self.assertIn("Evaluator V2", row["reportHtml"])
        self.assertIn("FACULTY-ONLY", row["reportHtml"])
        self.assertNotIn("FACULTY-ONLY", row["studentHtml"])
        self.assertEqual(row["transcript"]["sections"][0]["pages"], [1])
        # The code and the manual of this student reach the model, under the original file name.
        prompt = "".join(m["content"] for r in self.requests for m in r["messages"])
        self.assertIn('<file name="main.c"', prompt)
        self.assertNotIn("DEMO00", prompt)
        self.assertIn("stage=transcription page=1", self.events)
        self.assertIn("stage=submission current=2 total=2", self.events)
        self.assertNotIn("DEMO", "".join(self.events))

    def test_the_times_of_every_submission_are_kept_without_any_text(self):
        self.run_job()
        self.assertEqual([s["step"] for s in self.times["steps"]], ["prepare", "gpu_wait", "gpu_wait"])
        self.assertEqual([(s["workId"], s["studentId"]) for s in self.times["students"]], [(42, "DEMO001"), (57, "DEMO002")])
        for student in self.times["students"]:
            events = student["events"]
            steps = [e["step"] for e in events]
            self.assertEqual((steps[:2], steps[-1]), (["ocr_page", "ocr"], "evaluation"))
            calls = [e for e in events if e["step"] == "model"]
            self.assertEqual((calls[0]["stage"], calls[-1]["stage"], calls[-1]["result"]), ("code_reader", "evaluator", "ok"))
            self.assertTrue(all(e["at"] >= self.times["startedMs"] - 1 and e["seconds"] >= 0 for e in events))
            # Fixed words and numbers only.
            self.assertTrue(all(type(v) in (int, float) or re.fullmatch("[a-z_0-9]+", v) for e in events for v in e.values()))

    def test_unsupported_files_need_review_with_the_reason(self):
        rows = self.run_job(add_file("extra.zip", b"PK\5\6" + bytes(18)))  # the program can be inside
        self.assertEqual((rows["DEMO001"]["status"], rows["DEMO001"]["evaluation"]), ("NEEDS_REVIEW", None))
        self.assertIn(".zip", rows["DEMO001"]["message"])
        self.assertEqual(rows["DEMO002"]["status"], "DRAFT")

    def test_a_readme_next_to_the_work_does_not_stop_the_evaluation(self):
        rows = self.run_job(add_file("README.md", b"# My page"))
        self.assertEqual(rows["DEMO001"]["status"], "DRAFT")
        self.assertIn("Check it by hand: README.md", rows["DEMO001"]["message"])  # faculty sees that it was not read
        self.assertIn("README.md", rows["DEMO001"]["evaluation"]["faculty_view"]["attention_flags"][1])

    def test_too_long_work_needs_review_and_is_not_cut(self):
        source = "".join(f"int value{i} = {i};\n" for i in range(40000)).encode()
        rows = self.run_job(add_file("long.c", source))
        self.assertEqual((rows["DEMO001"]["status"], rows["DEMO001"]["evaluation"]), ("NEEDS_REVIEW", None))
        self.assertIn("Nothing was cut", rows["DEMO001"]["message"])

    def test_pasted_manual_is_not_silently_ignored(self):
        rows = self.run_job(manual="Pasted text")
        self.assertEqual({r["status"] for r in rows.values()}, {"NEEDS_REVIEW", "SKIPPED"})
        self.assertEqual(self.requests, [])

    def test_a_busy_gpu_fails_the_students_so_that_retry_works(self):
        def busy(*_, **__):
            raise Halt("busy")

        class Broken(Engine):
            answer = Halt("GPU")
        for options in (dict(wait=busy), dict(guard=busy), dict(engine=Broken)):
            rows = self.run_job(**options)
            self.assertEqual([rows[s]["status"] for s in ("DEMO001", "DEMO002", "DEMO003")], ["FAILED", "FAILED", "SKIPPED"])
            self.assertIn("Retry failed", rows["DEMO001"]["message"])

    def test_the_model_of_the_week_before_is_not_a_busy_gpu(self):
        asked = []
        rows = self.run_job(guard=lambda c, first=False: asked.append(first))
        self.assertGreater(len({rows[s]["workId"] for s in ("DEMO001", "DEMO002")}), 1)
        self.assertEqual((asked[0], any(asked[1:])), (True, False))  # a free GPU is needed only once, at the start of the job

    def test_unreadable_page_needs_review(self):
        class Bad(Engine):
            answer = ValueError("x")
        rows = self.run_job(engine=Bad)
        self.assertEqual(rows["DEMO001"]["status"], "NEEDS_REVIEW")
        self.assertIn("OCR could not read page(s)", rows["DEMO001"]["message"])

    def test_a_typed_extra_pdf_is_named_and_two_records_are_not_guessed(self):
        def second(pdf):
            def change(files):
                path = next(n for n in files if n.endswith("DEMO001/metadata.json"))
                meta = json.loads(files[path])
                meta["report_files"].append(dict(meta["report_files"][0], file_id=998, original_filename="second.pdf", path="report/second.pdf",
                                                 size_bytes=len(pdf), sha256=hashlib.sha256(pdf).hexdigest()))
                meta["warnings"] = ["multiple_reports_ordered_by_file_id"]
                files[path] = json.dumps(meta).encode()
                files[path.replace("metadata.json", "report/second.pdf")] = pdf
            return change
        row = self.run_job(second(text_pdf([["printed words of the program output"] * 12])))["DEMO001"]
        self.assertEqual(row["status"], "DRAFT")
        self.assertIn("second.pdf", row["message"])
        self.assertIn("second.pdf", row["reportHtml"])
        self.assertNotIn("second.pdf", row["studentHtml"])
        row = self.run_job(second(text_pdf([["two words"]])))["DEMO001"]
        self.assertEqual(row["status"], "NEEDS_REVIEW")
        self.assertIn("found 2", row["message"])

    def test_a_job_of_another_version_is_refused(self):
        with self.assertRaises(ValueError):
            self.run_job(evaluator="V1")
        self.assertFalse((self.job / "result.json").exists())

    def test_waiting_ends(self):
        from unittest.mock import patch
        busy = dict(v1_worker=False, ollama_models=1, other_compute=1, free_mib=14400)
        free = dict(busy, ollama_models=0, other_compute=0)
        with patch("portal_run.preflight", side_effect=[busy, free]):
            portal_run.wait_for_gpu(seconds=5, pause=0)
        with patch("portal_run.preflight", return_value=busy), self.assertRaises(Halt):
            portal_run.wait_for_gpu(seconds=0, pause=0)


class PortalJobV21(PortalJob):
    """Every test above with V2.1, and what is different in it."""
    kit = "v2.1"
    version = "Evaluator V2.1"

    def test_the_result_has_the_new_student_report(self):
        row = self.run_job()["DEMO001"]
        self.assertTrue("What you did" in row["studentHtml"] and "Your mistakes and the correct answers" in row["studentHtml"])
        self.assertTrue(self.version in row["reportHtml"])
        student = row["evaluation"]["student_view"]
        self.assertEqual(len(student["next_steps"]), 1)  # the portal page shows these lists
        self.assertIsInstance(student["improve"], list)


class PortalJobV22(PortalJobV21):
    """Every test above with V2.2, and what is different in it."""
    kit = "v2.2"
    version = "Evaluator V2.2"

    def test_the_second_reading_is_timed(self):
        # The normal fake cannot read a page, so both tries are used. The other one reads it at once.
        for script, result, attempt in ((None, "unread", 2), (dict(reading=lambda value, user: "A page with the word Zebra on it."), "ok", 1)):
            if script:
                self.fake_script = script
            self.run_job()
            self.assertTrue(self.times["students"])
            for student in self.times["students"]:
                self.assertIn(("second_reading", 1, result, attempt), [(e["step"], e.get("page"), e.get("result"), e.get("attempt")) for e in student["events"]])

    def test_the_second_reading_reaches_the_portal_next_to_the_first(self):
        row = self.run_job()["DEMO001"]
        first = [s["text"] for s in row["transcript"]["sections"]]
        self.assertEqual([s["first_reading"] for s in row["transcript"]["sections"]], first)  # the fake cannot read, so the first one is used
        self.fake_script = dict(reading=lambda value, user: "A page with the word Zebra on it.")
        row = self.run_job()["DEMO001"]
        self.assertTrue(all("Zebra" in s["text"] for s in row["transcript"]["sections"]))
        self.assertEqual([s["first_reading"] for s in row["transcript"]["sections"]], first)


if __name__ == "__main__":
    unittest.main()
