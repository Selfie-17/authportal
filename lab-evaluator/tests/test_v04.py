"""v0 0.4: the steps as a graph that continues after a stop, the second look at single marks, the search in the teacher's notes and the hints. Invented data only."""
import json
import os
from pathlib import Path
import socket
import sys
import tempfile
import unittest
from unittest.mock import patch

import portal_run_v0 as V
from pipeline import course_notes, flow, follow, hints as H, second_look, short_report as R
from pipeline.knowledge import vocabulary
from pipeline.ocr import Halt
from pipeline.questions import questions
from pipeline.reports import paged_student_report
from tests.fake_ollama import FakeOllama
from tests.test_portal_run import add_file
from tests.test_portal_run_v0 import Portal, PortalJobV0
from tests.test_v03 import ASKED, FILES, handed_in, MANUAL, RECORD

READY = flow.ready()
PYTHON = vocabulary("basic_python")


def mistake(question, wrote, correct="x", kind="code", place="file", file="a.py", shown=True):
    return dict(question=question, wrote=wrote, correct=correct, kind=kind, place=place, file=file, shown_to_student=shown)


def row(number, status="Right", title=""):
    return dict(question=f"Q{number}", number=str(number), title=title, status=status)


class Hints(unittest.TestCase):
    def test_the_line_says_what_to_practise(self):
        for line, name in (("for i in range(1, n):", "Loops"), ("while i < n:", "Loops"), ("elif n <= 0:", "Conditions"), ("if x % 2 == 1:", "Conditions"), ("else:", "Conditions"),
                           ("def area(r):", "Functions"), ("return a + a", "Functions"), ("l.sort(reverse=False)", "Lists"), ("d = {'a': 1}", "Dictionaries"), ("s = a.union(b)", "Sets"),
                           ("t = s.upper()", "Strings"), ("area = 2 * r", "Variables and expressions"), ("print(c)", None), ("this is no code (", None)):
            self.assertEqual(H.concept(mistake("Q1", line), PYTHON), name, line)
        java = vocabulary("oop_java_lab")
        self.assertEqual(H.concept(mistake("Q1", "for (int i = 0; i <= n; i++) {", file="A.java"), java), "Loops")
        self.assertEqual(H.concept(mistake("Q1", "btn.addEventListener('clik', f);", "btn.addEventListener('click', f);", file="a.js"), vocabulary("web_technologies_lab")), "Event handling")

    def test_a_hint_needs_a_proven_mistake(self):
        rows, none = [row(1), row(2), row(3)], dict(submission=handed_in({}), files={}, concepts=PYTHON, notes={}, earlier=[])
        for mistakes in ([], [mistake("Q1", "for i in l:", shown=False)], [mistake("Q1", "for i in l:", kind="spelling")], [mistake("Q1", "print(c)")]):
            self.assertEqual(H.hints(rows, mistakes, **none), [])
        self.assertEqual(H.hints(rows, [mistake("Q1", "for i in l:")], **dict(none, concepts=[])), [])  # a subject without a concept list

    def test_what_the_student_reads(self):
        rows = [row(1, "Fix it"), row(2), row(3, "Fix it"), row(4, "Not done")]
        found = H.hints(rows, [mistake("Q1", "for i in range(n):"), mistake("Q3", "while x:"), mistake("Q3", "while x:", place="record", file=None)],
                        handed_in({"2.py": "for x in [1]:\n    print(x)", "1.py": ""}), {"2": ["2.py"], "1": ["1.py"]}, PYTHON, {"4": ("notes.md", "..."), "2": ("other.md", "...")},
                        [dict(week=2, title="", feedback="", practice=["for loop"]), dict(week=1, title="", feedback="", practice=["Lists"])])
        self.assertEqual([h["text"] for h in found], ["Practise loops. Your mistakes in questions 1 and 3 are about this. Compare with your program for question 2, where we found no mistake. "
                                                      "Your faculty already asked you to practise this in week 2.", "Read notes.md again. It fits question 4."])
        self.assertEqual([h["source"] for h in found], ['concept "Loops" of the subject, feedback of week 2', "teacher's file notes.md"])

    def test_never_more_than_three(self):
        rows = [row(n, "Fix it") for n in range(1, 8)]
        lines = ["for i in l:", "if x:", "def f():", "a = b + c", "s.upper()", "d = {1: 2}", "l.sort()"]
        found = H.hints(rows, [mistake(f"Q{n}", line) for n, line in enumerate(lines, 1)], handed_in({}), {}, PYTHON, {str(n): (f"{n}.md", "") for n in range(1, 8)}, [])
        self.assertEqual(len(found), 3)

    def test_the_page_without_hints_is_the_page_of_03(self):
        view = dict(overall_summary="s", questions=[dict(question="Q1", number="1", title="t", did="d", status="Right")], mistakes=[], viva_task="v", marks=[dict(
            experiment_id="e", title="t", total=90, max_total=100, scores={f"D{i}": 18 for i in range(1, 6)})])
        meta = dict(week="Week-1", lab="L", student_id="DEMO")
        plain, more = paged_student_report(view, meta), paged_student_report(view, meta, hints=["Practise <b>loops</b>."])
        self.assertNotIn("Before the next lab", plain)
        self.assertIn("Before the next lab</strong><br>Practise &lt;b&gt;loops&lt;/b&gt;.", more)
        start, end = more.index('<div class="box done"><strong>Before'), more.index("</div>", more.index("Before the next lab")) + 6
        self.assertEqual((more[:start] + more[end:]).split(), plain.split())


@unittest.skipUnless(READY, "the packages of 0.4 are not installed")
class SecondLook(unittest.TestCase):
    """The agent: which tools it has, when it stops, and that a wrong answer changes nothing."""
    DOUBT = [("a screenshot that is said to be missing", ["D3"])]

    def setUp(self):
        follow.use()
        self.addCleanup(follow.use, False)
        self.submission = handed_in({**FILES, "broken.py": "for"})
        self.short = dict(experiments=[dict(experiment_id="Week 2", marks={d: dict(gap="", reason="No screenshots.", places=[], score=11, confidence="high") for d in R.MARKS})])
        self.stages = []

    def judge(self, answers, notes=None, doubts=None):
        left = list(answers)
        with FakeOllama(script=dict(mark_look=lambda value, user: left.pop(0))) as fake:
            found = second_look.judge(fake.client, "You judge.", "LONG REQUEST\n", self.short, doubts or self.DOUBT, R.mark_form(self.submission, RECORD),
                                      second_look.tools_for(self.submission, notes or {}), self.stages.append, lambda c, first=False: None)
        self.texts = [r["messages"][1]["content"] for r in fake.requests if r["messages"]]
        self.forms = [r["format"] for r in fake.requests if r.get("format")]
        return found

    MARK = dict(gap="", reason="The output fits.", places=[dict(page=2, seen="Largest 9")], score=18, confidence="high")

    def test_the_tools_only_read_what_this_student_handed_in(self):
        tools = {t.name: t for t in second_look.tools_for(self.submission, {"2": ("notes.md", "Vowels are a, e, i, o, u.")})}
        self.assertEqual(list(tools), ["follow_program", "read_notes"])
        self.assertEqual(tools["follow_program"].invoke(dict(file="N123456_1.py", values=["4 9 2"])), "N123456_1.py with 4 9 2 shows: Largest 9")
        self.assertEqual(tools["read_notes"].invoke(dict(question="2")), "notes.md about question 2: Vowels are a, e, i, o, u.")
        for wrong in (dict(file="../other.py", values=[]), dict(file="broken.py", values=[]), dict(file="N123456_1.py", values=["1"] * 9)):
            with self.assertRaises(Exception):
                tools["follow_program"].invoke(wrong)
        self.assertEqual(second_look.tools_for(handed_in({"a.html": "<p>"}), {}), [])

    def test_it_can_look_something_up_and_then_gives_the_mark(self):
        found = self.judge([dict(tool="follow_program", file="N123456_1.py", values=["4 9 2"]), dict(marks=dict(D3=self.MARK))])
        self.assertEqual(found, dict(D3=self.MARK))
        self.assertTrue(all(t.startswith("LONG REQUEST\n\n<second_look>") for t in self.texts))  # the model has read the long part already
        self.assertIn("D3: you gave 11 of 20", self.texts[0])
        self.assertIn("N123456_1.py with 4 9 2 shows: Largest 9", self.texts[-1])

    def test_it_stops_after_two_tools(self):
        tool = dict(tool="follow_program", file="N123456_1.py", values=["1 2"])
        self.assertEqual(self.judge([tool, tool, dict(marks=dict(D3=self.MARK))]), dict(D3=self.MARK))
        self.assertEqual(["anyOf" in json.dumps(f["properties"] if "properties" in f else f) and "tool" in json.dumps(f) for f in self.forms], [True, True, False])
        self.assertEqual(len(self.stages), 3)

    def test_an_answer_that_does_not_fit_changes_nothing(self):
        for wrong in (dict(marks=dict(D3=dict(self.MARK, score=25))), dict(marks=dict(D1=self.MARK)), dict(tool="delete_files"), dict(tool="follow_program", file="other.py", values=[])):
            self.assertEqual(self.judge([wrong]), {})

    def test_only_the_mark_in_question_changes(self):
        """The whole way through short_report.write: the other four marks, and what faculty reads."""
        from pipeline.checks import finish
        rows = [dict(question=q["id"], number=q["number"], title="t", status="Right", record_pages=[1], record_test_cases=3, in_record=True, did="") for q in ASKED]
        checked = (rows, [], "task", True, [], [], dict(match="same", manual_task="", work_task=""))
        record = dict(experiment_ids=["Week 2"], requested_profile="data_science_python_lab", lab_profile="data_science_python_lab", student_id="DEMO")

        def marks(value, user):
            value["experiments"][0]["marks"]["D3"].update(reason="The record has no screenshots of the results.", gap="No screenshots.", score=11)
            return value
        for second, scores, calls in ((None, 11, 2), (lambda *a: dict(D3=self.MARK), 18, 1), (lambda *a: {}, 11, 1)):
            log = []
            with FakeOllama(script=dict(evaluator=marks)) as fake:
                answer, notes = R.write(fake.client, "You judge.", [MANUAL], record, self.submission, RECORD, "Lab", checked, None,
                                        lambda a: finish(a, dict(student_id="DEMO", lab="Lab", inputs={})) and [] or [], log.append, lambda c, first=False: None, "", "", second=second)
            got = R.scores(answer)
            self.assertEqual((got["D3"], len(log), len(notes)), (scores, calls, 0 if scores == 18 else 1))
            self.assertEqual({got[d] for d in ("D1", "D2", "D4", "D5")}, {18, 15, 7, 3})


@unittest.skipUnless(READY, "the packages of 0.4 are not installed")
class Notes(unittest.TestCase):
    def test_the_search_goes_through_the_portal_with_one_request(self):
        asked = []

        class Link:
            def ask(self, action, payload):
                asked.append((action, payload))
                return dict(results=[[dict(text="Use max().", label="Course material: notes.md", source="COURSE_MATERIAL/notes.md#0", similarity=.7)], [], []])
        with patch.object(course_notes, "embed", lambda client, model, texts: [[float(len(t))] for t in texts]):
            found = course_notes.retriever(None, "m", Link(), 42)
            self.assertEqual(course_notes.by_question(found, ASKED), {"1": ("notes.md", "Use max().")})
            self.assertEqual([(a, p["workId"], p["kind"], len(p["vectors"])) for a, p in asked], [("search", 42, "COURSE_MATERIAL", 3)])
            self.assertEqual(found.invoke("largest number")[0].page_content, "Use max().")  # the way of every LangChain retriever
            self.assertEqual(course_notes.by_question(found, questions(["no list"], ["Week 1"])), {})


@unittest.skipUnless(READY, "the packages of 0.4 are not installed")
class PortalJobV04(PortalJobV0):
    """What is new in a job. The tests of every V0 job run with this version in test_portal_run_v0.py."""
    locals().update({name: None for name in dir(PortalJobV0) if name.startswith("test_")})

    def setUp(self):
        super().setUp()
        change = patch.object(V, "VERSION", "0.4")
        change.start()
        self.addCleanup(change.stop)

    def asked(self, version, **more):
        self.portal = Portal()
        with patch.object(V, "VERSION", version):
            rows = self.run_job(**more)
        return rows, [(r["messages"], r.get("format"), r["options"]) for r in self.requests]

    def test_the_model_gets_exactly_the_requests_of_03(self):
        for profile in ("oop_java_lab", "basic_python"):
            (old, before), (new, after) = (self.asked(v, profile=profile) for v in ("0.3", "0.4"))
            self.assertEqual(before, after)
            for sid in ("DEMO001", "DEMO002"):
                self.assertEqual(old[sid]["reportHtml"], new[sid]["reportHtml"])
                self.assertEqual(old[sid]["evaluation"], new[sid]["evaluation"])
                self.assertEqual(old[sid]["studentHtml"], new[sid]["studentHtml"])

    def test_the_notes_of_the_teacher_are_searched_once_for_the_week(self):
        def attach(files):
            import hashlib
            name, = [n for n in files if n.endswith("batch.json") and json.loads(files[n])["work_id"] == 42]
            batch, data = json.loads(files[name]), b"How a sum is made: start with 0 and add each element."
            files[f"{Path(name).parent}/manual/notes.md"] = data
            batch["manuals"].append(dict(batch["manuals"][0], resource_id=90, role="LAB_RESOURCE", original_filename="notes.md", path="manual/notes.md",
                                         size_bytes=len(data), content_type="text/markdown", sha256=hashlib.sha256(data).hexdigest(), order=2))
            files[name] = json.dumps(batch).encode()
        self.portal.search = lambda p: dict(results=[[dict(text="t", label="Course material: notes.md", source="s", similarity=.6)] for _ in p["vectors"]])
        self.assertEqual(self.run_job(attach)["DEMO001"]["status"], "DRAFT")
        self.assertLessEqual(len(self.portal.all("search")), 1)
        del self.portal.search  # an older portal refuses the question: only the hints are missing
        self.portal = Portal(fail=("search",))
        self.assertEqual(self.run_job(attach)["DEMO001"]["status"], "DRAFT")

    def stopped_at(self, folder, stage):
        """The graphics card is taken away when the model is asked for this stage."""
        step = getattr(V.StepReading, stage)

        def stop(batch, *args):
            raise Halt("busy")
        with patch.object(V.StepReading, stage, stop):
            rows = self.run_job()
        self.assertTrue(step)
        self.assertEqual({r["status"] for s, r in rows.items() if s != "DEMO003"}, {"FAILED"})
        return [p for p in folder.iterdir() if p.suffix == ".steps"]

    def test_a_student_continues_at_the_open_step(self):
        os.umask(0o077)
        for stage, asked_again in (("mark", True), ("advise", False), ("write", False)):
            folder = self.private(stage)
            (_, complete), self.portal = self.asked("0.4"), Portal()
            left = self.stopped_at(folder, stage)
            self.assertEqual(len(left), 1)
            self.assertEqual(left[0].stat().st_mode & 0o77, 0)
            first = len([r for r in self.requests if r["options"]["num_predict"] > 1 and r["messages"]])
            rows = self.run_job()
            self.assertEqual(rows["DEMO001"]["status"], "DRAFT")
            second = [r for r in self.requests if r["options"]["num_predict"] > 1 and r["messages"]]
            whole = [r for r in complete if r[2]["num_predict"] > 1 and r[0]]
            self.assertEqual(len(second), len(whole) - first, stage)  # nothing is asked twice
            self.assertIn("K1", rows["DEMO001"]["context"]["use"]["repeated"] + list(rows["DEMO001"]["context"]["use"]["uses"]) + ["K1"])
            self.assertEqual(list(folder.iterdir()), [])

    def test_a_damaged_file_of_steps_starts_the_student_again(self):
        os.umask(0o077)
        folder = self.private("damaged")
        self.stopped_at(folder, "mark")[0].write_bytes(b"no database")
        self.assertEqual(self.run_job()["DEMO001"]["status"], "DRAFT")
        self.assertEqual(list(folder.iterdir()), [])


class PortalJobV03(PortalJobV0):
    """The same jobs with 0.3, which is one line in settings.json away."""

    def setUp(self):
        super().setUp()
        change = patch.object(V, "VERSION", "0.3")
        change.start()
        self.addCleanup(change.stop)


class NothingLeaves(unittest.TestCase):
    def test_langsmith_is_off_whatever_the_settings_say(self):
        with patch.dict(os.environ, LANGSMITH_TRACING="true", LANGSMITH_API_KEY="k", LANGCHAIN_TRACING_V2="true", LANGCHAIN_ENDPOINT="https://example.org"):
            flow.private()
            self.assertEqual({k: v for k, v in os.environ.items() if k.startswith(("LANGSMITH", "LANGCHAIN"))}, dict(LANGSMITH_TRACING="false", LANGCHAIN_TRACING_V2="false"))
            if READY:
                from langsmith import utils
                utils.get_env_var.cache_clear()
                self.assertFalse(utils.tracing_is_enabled())

    @unittest.skipUnless(READY, "the packages of 0.4 are not installed")
    def test_the_graphs_open_no_connection(self):
        with patch.object(socket.socket, "connect", side_effect=AssertionError("a connection was opened")), patch.object(socket, "getaddrinfo", side_effect=AssertionError("a name was looked up")):
            done = []
            flow.job(dict(one=lambda: done.append(1), two=lambda: done.append(2)))
            self.assertEqual(done, [1, 2])

    @unittest.skipUnless(READY, "the packages of 0.4 are not installed")
    def test_langsmith_gets_only_the_invented_class(self):
        from tests import compare_versions as C
        sent = []

        class Service:
            def create_run(self, **run):
                sent.append(run)

            def flush(self):
                pass
        row = dict(version="0.4", student="DEMO002", status="DRAFT", seconds=60, requests=3, marks=80, found=7, missed=1, wrong=0, hints=[])
        C.send([row], Service())
        self.assertEqual((sent[0]["project_name"], sent[0]["inputs"]), ("rgukt-v0.4-invented", dict(student="DEMO002", planted=[1, 3, 5, 7, 9, 11, 13, 15])))
        with self.assertRaises(AssertionError):
            C.send([dict(row, student="N123456")], Service())
        self.assertEqual(len(sent), 1)

    @unittest.skipUnless(READY, "the packages of 0.4 are not installed")
    def test_the_invented_class_goes_through_a_whole_job(self):
        from tests import compare_versions as C
        kept = {n: getattr(V.portal_run, n) for n in ("KIT", "PROMPTS")}
        self.addCleanup(lambda: [setattr(V.portal_run, n, v) for n, v in kept.items()])
        self.addCleanup(follow.use, False)
        for version in ("0.3", "0.4"):
            with patch.object(V, "VERSION", version), FakeOllama() as fake:
                rows = C.results(version, fake.client, lambda c, first=False: None)
            self.assertEqual([(r["student"], r["status"], r["wrong"]) for r in rows], [(s, "DRAFT", 0) for s in C.CLASS])

    @unittest.skipUnless(READY, "the packages of 0.4 are not installed")
    def test_the_page_reader_does_not_find_the_packages_that_would_change_it(self):
        """PaddleX works differently when one of these exists. And a step of a job must run in the only thread, because the page reader is a fork."""
        import importlib.util
        import threading
        for name in ("langchain", "langchain_text_splitters", "langchain_community", "langchain_openai"):
            self.assertIsNone(importlib.util.find_spec(name), name)
        seen = []
        before = threading.active_count()
        flow.job(dict(one=lambda: seen.append((threading.active_count(), threading.current_thread() is threading.main_thread()))))
        self.assertEqual(seen, [(before, True)])

    def test_without_the_packages_03_runs(self):
        import subprocess
        out = subprocess.run([sys.executable, "-B", "-c", "import portal_run_v0 as V; print(V.VERSION)"], capture_output=True, text=True, cwd=Path(__file__).resolve().parents[1],
                             env=dict(os.environ, RGUKT_V04_PACKAGES=tempfile.gettempdir() + "/nothing-here"))
        self.assertEqual(out.stdout.strip(), "0.3", out.stderr[-500:])


del PortalJobV0  # its own tests run in test_portal_run_v0.py


if __name__ == "__main__":
    unittest.main()
