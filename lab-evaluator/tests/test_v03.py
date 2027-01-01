"""v0 0.3: numbered files, the short form of the marks, claims that nothing can support. Invented data only."""
import json
import unittest
from unittest import mock
from unittest.mock import patch

import jsonschema

import portal_run_v0 as V
from pipeline import feedback as F, follow, one_look as O, placing as P, python_check as C, short_report as R
from pipeline.checks import finish, kit_check
from pipeline.code_reader import known_code
from pipeline.ingest import kit_folder, load_json, read
from pipeline.questions import questions
from pipeline.submission import Submission
from tests.fake_ollama import FakeOllama, short_marks
from tests.test_v02 import SCHEMAS, prompts

KIT = kit_folder("v2.2")
MANUAL = "Aim: lists\n1. Write a program to find the largest number of a list.\n2. Write a program to count the vowels of a text.\n3. Write a program to display the sum of a list.\n"
ASKED = questions([MANUAL], ["Week 2"])
FILES = {"N123456_1.py": "l = list(map(int, input().split()))\nprint('Largest', max(l))", "N123456_2.py": "s = input('Enter a strng')\nprint(sum(c in 'aeiou' for c in s.lower()))",
         "N123456_3.py": "l = [1, 2, 3]\nprint(sum(l))"}
RECORD = dict(page_count=2, sections=[dict(section_id="R1", pages=[1], text="A list is changeable. append() adds an item."), dict(section_id="R2", pages=[2], text="Output: Largest 9")])


def handed_in(files):
    submission = Submission()
    for name, text in files.items():
        submission.add_file(name, text)
    return submission


class Places(unittest.TestCase):
    def setUp(self):
        follow.use()
        self.addCleanup(follow.use, False)

    def test_the_number_in_the_name_says_the_question(self):
        self.assertEqual(P.numbered(list(FILES), ASKED), dict(Q1="N123456_1.py", Q2="N123456_2.py", Q3="N123456_3.py"))
        self.assertEqual(P.numbered(["q3.py", "1.py"], ASKED), dict(Q3="q3.py", Q1="1.py"))  # question 2 was not handed in
        for names in (["a_1.py", "b_1.py"], ["a_1.py", "helper.py"], ["a_1.py", "a_7.py"], ["a_1.py"], [f"N{290001}.py", f"N{290002}.py"]):
            self.assertIsNone(P.numbered(names, ASKED))

    def run_it(self, files, script=None, language="data_science_python_lab"):
        submission, stages = handed_in(files), []
        sources = F.Sources(submission, RECORD, language)
        with FakeOllama(script=script or {}) as fake:
            found = F.check_questions(fake.client, prompts("data_science_python_lab"), SCHEMAS, [MANUAL], ASKED, dict(lab_profile=language, requested_profile=language), submission,
                                      RECORD, lambda stage: lambda e: stages.append(stage), lambda c, first=False: None, {}, V.TypedWords({1: "", 2: ""}, ""),
                                      dict(match="same", manual_task="", work_task=""), tester=lambda *a: stages.append("program_test") or ([], [], False),
                                      placing=P.Placing())
        return found, stages, sources

    def test_numbered_files_need_one_search_in_the_record(self):
        found, stages, _ = self.run_it(FILES, dict(record_places=lambda v, u: dict(found=[dict(question="Q1", pages=[2, 9], test_cases=1), dict(question="Q8", pages=[1], test_cases=1)]),
                                                   words=lambda v, u: dict(misspelt=[dict(word="strng", correct="string"), dict(word="largest", correct="largest")])))
        self.assertEqual([stages.count(s) for s in ("record_finder", "upload_finder", "program_test", "output_test")], [1, 1, 0, 3])  # the copy in the record is not tested
        self.assertEqual([(q["files"], q["status"], q["record_pages"]) for q in (found["upload"][0], found["record"][0], found["record"][1])],
                         [(["N123456_1.py"], "Done", []), ([], "Done", [2]), ([], "Not done", [])])
        self.assertEqual(found["upload"][0]["did"], "Your program shows `Largest 8` for l = 4 8 2 8 5.")
        rows, mistakes = F.split(found, ASKED, handed_in(FILES), RECORD)
        self.assertEqual([r["status"] for r in rows], ["Right", "Spelling", "Right"])
        self.assertEqual([(m["wrote"], m["correct"]) for m in mistakes], [("s = input('Enter a strng')", "s = input('Enter a string')")])

    def test_other_files_go_to_the_finders(self):
        for files, language in (({"lab.py": FILES["N123456_1.py"]}, "data_science_python_lab"), ({"a_1.java": "class A {}", "a_2.java": "class B {}"}, "oop_java_lab")):
            found, stages, _ = self.run_it(files, language=language)
            self.assertIn("record_finder", stages)
            self.assertNotIn("Your program shows", json.dumps(found))

    def test_what_the_student_reads(self):
        self.assertEqual(P.sentence("print('a')"), "Your program shows `a`.")
        self.assertEqual(P.sentence("import os"), "You handed in a program for this question.")
        self.assertLessEqual(len(P.sentence("print('ab ' * 300)")), 200)

    def test_the_task_is_about_an_own_program(self):
        found = dict(upload=[dict(files=[n]) for n in FILES])
        rows = [dict(number=q["number"], title=f"T{q['number']}", status="Right") for q in ASKED]
        self.assertEqual(P.own_task(rows, [], handed_in(FILES), found), "Take your program for question 1 (T1). Use l = 9 1 7 3 12. What will it show? Say it first, then run it and explain each step.")
        mistake = dict(question="Q3", kind="code", place="file", shown_to_student=True, wrote="print(sum(l))", correct="print(len(l))")
        self.assertEqual(P.own_task(rows, [mistake], handed_in(FILES), found), "In your program for question 3, change `print(sum(l))` to `print(len(l))` and run it again. What changes, and why?")
        self.assertIsNone(P.own_task(rows[:1], [], handed_in({"a.html": "<p>"}), dict(upload=[dict(files=["a.html"])])))

    def test_the_same_correction_twice_is_one_mistake(self):
        code = "n = int(input())\nf = 1\nfor i in range(1, n):\n    f *= i\nprint(f)"
        m = dict(wrote="for i in range(1, n):", correct="for i in range(1, n + 1):", why="The loop leaves out n.")
        judged = mock.Mock(return_value=dict(rows=[dict(id=1, wanted="x", right=False)], mistakes=[m, dict(m, why="Again.")]))
        follow.use()
        self.addCleanup(follow.use, False)
        with mock.patch.object(C, "judged", judged), mock.patch.object(C, "chosen_blind", return_value=True), mock.patch.object(C.proofs, "verdict", return_value=None):
            found, doubt = C.check_program(None, {}, {}, dict(id="Q1", text="Find the factorial of a number."), "", code, False, (), None, None)
        self.assertEqual([(x["real"], x["why"]) for x in found if x["real"]], [(True, "The loop leaves out n.")])

    def test_a_picture_address_proves_nothing(self):
        m = lambda a, b: dict(wrote=a, correct=b)
        self.assertTrue(O.picture(m('<img src="images\\a b.jpeg"" alt="rice">', '<img src="images/a-b.jpeg" alt="Juice">')))
        self.assertFalse(O.picture(m('<img src="a.png" widht="9">', '<img src="a.png" width="9">')))
        self.assertFalse(O.picture(m('<script src="a.js"></script>', '<script src="b.js"></script>')))

    def test_a_task_quotes_only_this_student(self):
        mine = handed_in(FILES)
        self.assertFalse(P.fits("Run your code with `7` and `2`. Then change `//` to `/`.", mine, []))
        self.assertTrue(P.fits("Change `print(sum(l))` and run it. What happens?", mine, []))

    def test_facts_of_a_web_page(self):
        page = '<!DOCTYPE html>\n<html><body><p id="a">x</p><p id="a">y</p></div></body></html>'
        rows = "\n".join(R.facts(handed_in({"a.html": page}), ([], []))[0])
        self.assertIn('2 elements have the same id "a"', rows)
        self.assertIn("a.html, line 2: </div> closes nothing.", rows)

    def test_another_order_is_right_when_nobody_asked_for_one(self):
        def after(question, shown, wanted):
            answer = dict(rows=[dict(id=1, wanted=wanted, right=False)], mistakes=[dict(wrote="a", correct="b", why="c")])
            C.only_another_order(answer, [("l = 4 8 2 8 5", shown)], dict(text=question))
            return answer["rows"][0]["right"], len(answer["mistakes"])
        self.assertEqual(after("Remove the duplicates from a list", "Without duplicates: [4, 2, 8, 5]", "[4, 8, 2, 5]"), (True, 0))
        self.assertEqual(after("Remove the duplicates from a list", "[4, 8, 2, 8, 5]", "[4, 8, 2, 5]"), (False, 1))
        self.assertEqual(after("Sort a list in ascending order", "[4, 2, 8]", "[2, 4, 8]"), (False, 1))
        self.assertEqual(after("Say whether a number is even", "odd", "even"), (False, 1))

    def test_a_heading_of_the_reading_program_is_no_program(self):
        record = dict(RECORD, sections=[dict(section_id="R1", pages=[1], text="1. Write a program to find the largest number of a list.\n## Problem statement:\n2. Write a program to count the vowels of a text.\n"
                                             "s = input()\nprint(len(s))\n3. Write a program to display the sum of a list.\n")])
        sources = F.Sources(Submission(), record, "data_science_python_lab")
        row = lambda: [dict(question=q["id"], record_pages=[], status="Not done", files=[], cells=[]) for q in ASKED]
        F.place_programs(dict(record=row(), upload=[]), ASKED, sources)
        self.assertEqual([k[1] for k in sources.programs], ["Q2"])

    def test_a_short_word_list(self):
        placing = P.Placing()
        with FakeOllama(script=dict(words=lambda v, u: dict(misspelt=[dict(word="ravi", correct="rave"), dict(word="numbr", correct="numbre")]))) as fake:
            found = placing.spelling(fake.client, dict(Q1="print('Ravi numbr')"), lambda s: lambda e: None, lambda c, first=False: None)
            self.assertNotIn("numbre", json.dumps(found))  # no English word
            before = len(fake.requests)
            self.assertEqual(placing.spelling(fake.client, dict(Q1="print('number')"), lambda s: lambda e: None, lambda c, first=False: None), {})
            self.assertEqual(len(fake.requests), before)  # every word is in the dictionary, so nobody is asked


class Report(unittest.TestCase):
    def setUp(self):
        follow.use()
        self.addCleanup(follow.use, False)

    def short(self, submission, experiments=("Week 2",), with_requirements=False, **change):
        form = R.form(list(experiments), submission, RECORD, with_requirements)
        answer = short_marks("", form)
        jsonschema.validate(answer, form)
        return answer | change, form

    def full(self, submission, answer, late=True, spelling=(), with_requirements=False):
        rows = [dict(question=q["id"], number=q["number"], title=f"T{q['number']}", status=s, record_pages=[2], record_test_cases=0) for q, s in zip(ASKED, ("Right", "Fix it", "Not done"))]
        claims = R.Claims(late, spelling)
        return R.full(answer, submission, RECORD, rows, with_requirements, MANUAL, claims), claims

    def test_the_form_has_an_end(self):
        """Every list and text has a limit, so the answer cannot run into the limit of the model."""
        def open_ended(part, path=""):
            if isinstance(part, dict):
                if part.get("type") == "string" and "maxLength" not in part or part.get("type") == "array" and "maxItems" not in part:
                    yield path
                for k, v in part.items():
                    yield from open_ended(v, f"{path}/{k}")
            elif isinstance(part, list):
                for v in part:
                    yield from open_ended(v, path)
        self.assertEqual(list(open_ended(R.form(["Week 2"], handed_in(FILES), RECORD, True))), [])

    def test_only_places_that_exist(self):
        submission = handed_in(FILES)
        answer, form = self.short(submission)
        for place in (dict(file="other.py", line=1, seen="x"), dict(page=3, seen="x")):
            answer["experiments"][0]["marks"]["D1"]["places"] = [place]
            self.assertFalse(jsonschema.Draft202012Validator(form).is_valid(answer))
        book = Submission()
        book.add_notebook("a.ipynb", dict(cells=[dict(cell_type="code", source="print(1)", outputs=[])]), False)
        answer, _ = self.short(book)
        full, _ = self.full(book, answer)
        self.assertEqual(full["faculty_view"]["evidence"][0]["location"], dict(source="notebook_cell", cell_index=1, file="a.ipynb"))

    def test_the_complete_report_keeps_every_score(self):
        submission = handed_in(FILES)
        answer, _ = self.short(submission)
        answer["experiments"][0]["marks"]["D2"]["places"].append(dict(file="N123456_1.py", line=99, seen="A line that is not there."))
        full, claims = self.full(submission, answer)
        x, = full["faculty_view"]["experiments"]
        self.assertEqual([d["score"] for d in x["marks"]["dimensions"]], [18, 15, 11, 7, 3])
        self.assertEqual([(r["requirement"], r["status"]) for r in x["requirements"]], [("Question 1: T1", "met"), ("Question 2: T2", "partly_met"), ("Question 3: T3", "not_met")])
        self.assertEqual(claims.notes(), [])
        places = {e["id"]: e for e in full["faculty_view"]["evidence"]}
        self.assertEqual(places["E2"]["location"], dict(source="code_file", file="N123456_1.py"))
        self.assertEqual(places["E1"]["dimensions"], ["D1", "D2", "D3", "D4", "D5"])
        facts = dict(student_id="S", lab="L", inputs=dict(lab_profile="data_science_python_lab", manual_provided=True, submission_type="source_files", units_received=3, report_pages=2,
                                                          report_low_legibility_sections=[], raw_code_provided=True, execution_verified=False))
        finish(full, facts)
        full["faculty_view"].update(mistakes=[], question_checks=[])
        full["student_view"] = dict(overall_summary="x", questions=[dict(question="Q1", number="1", title="T", did="d", status="Right")], mistakes=[], viva_task="Try it?", marks=[
            dict(experiment_id="Week 2", title=x["title"], total=54, max_total=100, scores=dict(D1=18, D2=15, D3=11, D4=7, D5=3))])
        self.assertEqual(kit_check(KIT / "validate_output.py")(full, SCHEMA, ["Week 2"]), [])

    def test_an_experiment_that_is_not_there_has_no_marks(self):
        submission = handed_in(FILES)
        answer, _ = self.short(submission)
        answer["experiments"][0]["completion"] = "not_found"
        full, _ = self.full(submission, answer)
        self.assertEqual({d["score"] for d in full["faculty_view"]["experiments"][0]["marks"]["dimensions"]}, {0})

    def test_claims_that_nothing_can_support(self):
        claims = R.Claims(True)
        for gone in ("There are no screenshots of the page.", "The record lacks visual evidence.", "Screenshots are missing.", "The report does not include any screenshot of the output.",
                     "The script may run before the DOM is ready.", "app.js has no DOMContentLoaded handler, so it may fail.", "The word 'lenght' is a typo.", "Add a screenshot, it would help."
                     .replace("Add a screenshot, it", "A screenshot of the output")):
            self.assertEqual(claims.keep(gone), "", gone)
        for stays in ("The record shows a screenshot of the page.", "No conclusion is written on page 3.", "The script waits until the DOM is ready.", "The list has no heading.",
                      "The output on page 2 agrees with the program."):
            self.assertEqual(claims.keep(stays), stays)
        proven = R.Claims(False, {"lenght", "length"})
        self.assertEqual(proven.keep("Some typos in the report text are minor."), "")
        both = "The script may run before the DOM is ready. 'lenght' is a typo. Small spelling errors exist."
        self.assertEqual(proven.keep(both), both)
        self.assertEqual(proven.keep("Some typos in the report ('kyes') are minor."), "")  # the reading program wrote this one

    def test_a_mark_with_an_unfair_reason_is_judged_again(self):
        submission, asked = handed_in(FILES), []
        good, _ = self.short(submission)
        poor = json.loads(json.dumps(good))
        poor["experiments"][0]["marks"]["D3"].update(reason="The transcription quality is poor.", score=12)

        def model(answers):
            def ask(client, prompt, request, schema, check, log, guard, repair, limit, retries):
                for answer in answers:
                    asked.append(found := check(answer) if answer else ["the answer stopped early"])
                    if not found:
                        return answer
                raise R.Review("no answer")
            return ask

        def marks(*answers):
            asked.clear()
            checked = ([dict(question=q["id"], number=q["number"], title="T", status="Right", record_pages=[], files=[]) for q in ASKED], [], "", True, [])
            with patch.object(R, "ask", model(answers)), patch.object(R, "message", return_value=""):
                full, notes = R.write(None, "", ["manual"], dict(experiment_ids=["Week 2"]), submission, RECORD, None, checked, None, lambda a: [], None, None, None, None)
            return full["faculty_view"]["experiments"][0]["marks"]["dimensions"][2]["score"], len(asked), len(notes)
        self.assertEqual(marks(poor, good), (11, 2, 0))
        self.assertIn("D3: the reason names", asked[0][0])
        self.assertEqual(marks(poor, poor), (12, 2, 1))  # the model insists: the score stays, and faculty is told
        self.assertEqual(marks(poor, None), (12, 2, 1))  # the second answer failed: the first one stands
        self.assertEqual(marks(good), (11, 1, 0))

    def test_faculty_hears_about_a_removed_reason(self):
        submission = handed_in(FILES)
        answer, _ = self.short(submission)
        answer["experiments"][0]["marks"]["D3"]["reason"] = "The results are right. No screenshots are given."
        answer["attention"] = ["No screenshots are given."]
        full, claims = self.full(submission, answer)
        x, = full["faculty_view"]["experiments"]
        self.assertEqual((x["marks"]["dimensions"][2]["rationale"], full["faculty_view"]["attention_flags"]), ("The results are right.", []))
        self.assertEqual(len(claims.notes()), 1)
        self.assertRegex(claims.notes()[0], "^D3: .*the score was not changed")

    def test_a_viva_question_quotes_only_real_code(self):
        submission = handed_in(FILES)
        answer, _ = self.short(submission, viva=[dict(question=q, checks="c") for q in ("What does `max(l)` give?", "Why do you use `//` here?", "What is a list?", "Explain `print(sum(l))`.")])
        full, _ = self.full(submission, answer)
        self.assertEqual([q["question"] for q in full["faculty_view"]["viva_questions"]], ["What does `max(l)` give?", "What is a list?", "Explain `print(sum(l))`."])

    def test_a_text_that_was_cut_ends_with_a_whole_sentence(self):
        self.assertEqual(R.ended("It works. The second part is not", 32), "It works.")
        self.assertEqual(R.ended("It works", 32), "It works")
        self.assertTrue(R.ended("one two three", 13).endswith(" ..."))

    def test_when_scripts_run(self):
        page = "<html><head>{}</head><body><p id='a'></p>{}</body></html>"
        app = {"app.js": "document.getElementById('a').textContent = 1;"}
        for head, body, late in (("", "<script src='app.js'></script>", True), ("<script src='app.js' defer></script>", "", True), ("<script src='app.js'></script>", "", False),
                                 ("", "<script src='https://x/jquery.js'></script><script src='app.js'></script>", True), ("<script>$(function () { go(); });</script>", "", True),
                                 ("<script src='https://x/jquery.js'></script>", "<script>var a = '<b>';</script>", True)):
            self.assertEqual(R.script_places({"a.html": page.format(head, body), **app})[1], late, (head, body))
        late = {"app.js": "document.addEventListener('DOMContentLoaded', () => {});"}
        self.assertTrue(R.script_places({"a.html": page.format("<script src='app.js'></script>", ""), **late})[1])


SCHEMA = load_json(read(KIT / "output_schema.json"))


class Runner(unittest.TestCase):
    def setUp(self):
        self.addCleanup(follow.use, False)
        self.addCleanup(O.quick, False)

    def test_a_doubt_goes_to_faculty_and_not_to_the_student(self):
        reading = V.ShortReading.__new__(V.ShortReading)
        reading.sid, reading.known = "S", {}
        uploaded = F.Sources(handed_in({"A.java": "class A {}"}), RECORD, "oop_java_lab")
        with patch.object(O, "tester", lambda *a: ([], [], True)):
            self.assertEqual(reading.one_test(None, {}, {}, dict(id="Q1"), {}, "record", {}, uploaded, False, None, None), ([], [], False))
            self.assertEqual(reading.known, {})  # the handwritten copy is not tested when there is an uploaded one
            self.assertEqual(reading.one_test(None, {}, {}, dict(id="Q1"), {}, "upload", {}, uploaded, False, None, None), ([], [], False))
            only_record = F.Sources(Submission(), RECORD, "oop_java_lab")
            reading.one_test(None, {}, {}, dict(id="Q2"), {}, "record", {}, only_record, False, None, None)
        self.assertEqual([n[:3] for n in reading.known["S"]], ["Q1:", "Q2:"])

    def test_the_limits_of_older_versions_come_back(self):
        O.quick()
        self.assertEqual((O.ROUNDS, O.LAST_LOOK), (2, False))
        O.quick(False)
        self.assertEqual((O.ROUNDS, O.LAST_LOOK), (3, True))

    def test_the_facts_of_the_files_need_no_request(self):
        schema, record = load_json(read(KIT / "code_reader_schema.json")), dict(lab_profile="data_science_python_lab")
        for submission in (handed_in(FILES), Submission()):
            jsonschema.Draft202012Validator(schema).validate(known_code(None, "", schema, [], record, submission, None, None, True, None))


if __name__ == "__main__":
    unittest.main()
