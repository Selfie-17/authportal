"""V2.1: questions, facts, proof of each mistake, the student pages and the kit switch. Invented data and a fake model only."""
import json
from pathlib import Path
import re
import tempfile
import unittest

from pipeline import feedback as F
from pipeline.batch_eval import Batch
from pipeline.facts import branch_facts, changed_branches, facts, formula_facts, conversion_gaps, gaps, open_lines, syntax_fact, type_facts, unused_facts
from pipeline.ingest import DEFAULTS, KIT, kit_folder, options
from pipeline.questions import questions
from pipeline.reports import PAGE, card_height, cards, filled, paged_student_report, question_height
from tests import planted
from tests.fake_ollama import FakeOllama

NEW = kit_folder("v2.1")


def mistake(**changes):
    return dict(dict(question="Q1", title="Sum", place="record", page=1, cell_index=None, file=None, kind="code", wrote="q = x // y",
                     why="`//` cuts the decimals.", correct="q = x / y", ocr_doubt=False, shown_to_student=True, reason=""), **changes)


def view(count=12, mistakes=(), status="Right"):
    rows = [dict(question=f"Q{n}", number=str(n), title=f"Title {n}", did="You wrote a program.", status=status) for n in range(1, count + 1)]
    return dict(overall_summary="You finished all questions.", questions=rows, mistakes=list(mistakes), viva_task="Try `x = 0`. What happens?",
                marks=[dict(experiment_id="Week 1", title="Week 1", total=80, max_total=100, scores=dict(D1=16, D2=16, D3=16, D4=16, D5=16))])


META = dict(student_id="DEMO01", lab="Basic Python Lab", week="W01", date="2026-12-29")


class Sources:
    """The planted RECORD student, ready for the checks."""
    def __new__(cls, name="RECORD", base=None):
        planted.build(base, [name], NEW / "prompts")
        return Batch("W01", NEW / "prompts", base, client=object(), guard=lambda *a, **k: None)


class Facts(unittest.TestCase):
    def test_a_decimal_between_two_limits_is_tried(self):
        program = "if m >= 90:\n    print('A')\nelif m >= 75 and m <= 89:\n    print('B')\nelse:\n    print('C')"
        self.assertIn("m = 89.5 goes to: print('C')", branch_facts(program))
        self.assertFalse([r for r in branch_facts("m = int(input())\n" + program) if "89.5" in r])  # it can never be a decimal

    def test_three_numbers_in_every_order_also_without_indents_and_in_c(self):
        rows = branch_facts("if a >= b and b >= c:\nbig = a\nelif b >= c:\nbig = b\nelse:\nbig = c")
        self.assertIn("a = 3, b = 1, c = 2 goes to: big = c", rows)
        self.assertEqual(len(rows), 9)  # six orders and three ties
        self.assertIn("a = 3, b = 1, c = 2 goes to: m = a;", branch_facts("if (a > b && a > c) {\n m = a;\n} else {\n m = b;\n}"))

    def test_python_compares_the_condition_with_its_correction(self):
        grades = "if m >= 90:\n  a\nelif m >= 75 and m <= 89:\n  b\nelse:\n  c"
        self.assertEqual(changed_branches(grades, grades.replace(" and m <= 89", "")), [("m = 89.5", "c", "b")])
        largest = "if a >= b and a >= c:\n  x\nelif b >= c:\n  y\nelse:\n  z"
        self.assertEqual(changed_branches(largest, largest.replace("elif b >= c", "elif b >= a and b >= c")), [])  # it changes nothing
        java = "if (amount >= balance) {\n  pay();\n} else {\n  refuse();\n}"
        self.assertEqual(changed_branches(java, java.replace(">=", ">")), [("amount = 2, balance = 2", "pay();", "refuse();")])
        self.assertIsNone(changed_branches("x = 1", "x = 2"))
        self.assertIn("n = 3 goes to: a", branch_facts("if n // 2 == 1:\n  a\nelse:\n  b"))
        self.assertIn("a = 2, b = 1 goes to: x;", branch_facts("if (a > b) { // bigger\n x;\n} else {\n y;\n}"))

    def test_a_gap_between_two_limits_is_found(self):
        code = ('m = float(input())\nif m >= 90:\n    print("A")\nelif m >= 75 and m <= 89:\n    print("B")\nelse:\n    print("C")')
        self.assertEqual(gaps(code, "A for 90 or more, B for 75 or more"),
                         ['m = 89.5 goes to: print("C"), but 89 goes to: print("B") and 90 goes to: print("A")'])
        self.assertEqual(gaps(code, "A from 90 to 100, B from 75 to 89"), [])  # the question itself has the gap
        self.assertEqual(gaps(code, "Read the marks as a whole number"), [])
        self.assertEqual(gaps(code.replace("float", "int"), ""), [])
        self.assertEqual(gaps(code.replace(" and m <= 89", ""), ""), [])

    def test_a_missing_conversion_is_found(self):
        ask = "Convert a float to a string, and a string of digits to an integer. Display the types."
        code = 'count = 12\nprice = 4.5\ndigits = "25"\ntext = str(price)  # float to string\nnumber = int(digits)'
        self.assertEqual(conversion_gaps(code, ask), [])
        self.assertEqual(conversion_gaps(code.replace("str(price)", "str(count)"), ask),
                         ["the question wants a decimal number (float) changed into text (string), but no line does this"])
        self.assertEqual(conversion_gaps("text = str(price)", ask), [])  # the type of price is not known
        self.assertEqual(conversion_gaps(code, "Display the largest number."), [])

    def test_a_missing_colon_is_found(self):
        self.assertEqual(open_lines("if the number is even\nif k % 2 == 0:\n  x = 1\nelse:\n  x = 2\nfor i in range(3):\nfor each number"), [])
        self.assertEqual(len(open_lines("if k % 2 == 0\n  x = 1\nelse\n  x = 2\nfor i in range(3)\n  x += 1")), 3)

    def test_a_table_of_the_ocr_becomes_lines(self):
        cell = "<td style='text-align: center; word-wrap: break-word;'>"
        text = (f"Q 5\n<table border=1 style='margin: auto; word-wrap: break-word;'><tr>{cell}price = 4.5</td></tr><tr>{cell}if a &lt; b:</td>"
                f"{cell}note</td></tr></table>\nend")
        self.assertEqual([r for r in F.table_lines(text).splitlines() if r], ["Q 5", "price = 4.5", "if a < b:  note", "end"])
        own = "<table border='1'><tr><td>student HTML</td></tr></table>"
        self.assertEqual(F.table_lines(own), own)

    def test_a_goal_names_every_number_of_the_question(self):
        text = "8. Grade A for 90 or more, B for 75 or more, Fail for less."
        self.assertEqual(F.goal_errors(dict(goal="A from 90, B from 75, else Fail"), text), [])
        self.assertIn("75", F.goal_errors(dict(goal="A from 90"), text)[0])
        ask = "Read a temperature in Celsius and display it in Fahrenheit."
        self.assertIn("formula", F.goal_errors(dict(goal="Display it in Fahrenheit."), ask)[0])
        self.assertEqual(F.goal_errors(dict(goal="Display F = C * 9 / 5 + 32."), ask), [])

    def test_the_types_of_conversions_are_named(self):
        self.assertEqual(type_facts("count = 12\nprice = 4.5\ntext = str(count)  # float to string\nn = input('n')\nm = int(n)"), [
            "`str(count)` turns `count`, which holds a whole number, 12, into text (string).",
            "`int(n)` turns `n`, which holds text (string) from input(), into a whole number."])

    def test_formulas_are_worked_out_as_written(self):
        rows = formula_facts("l = 5\nb = 3\nh = 2\ns = 2 * (l * b + b * h)\nq = l // h\ntotal = total + l\nname = first + ' ' + last")
        self.assertEqual(len(rows), 2)
        self.assertIn("b = 7, h = 2, l = 5: `s = 2 * (l * b + b * h)` gives 98; `q = l // h` gives 2", rows[0])
        self.assertEqual(formula_facts("x = f(2) + 1\ny = 9 ** 9 ** 9 * z\nk = 1 / 0 * z"), [])
        self.assertEqual(formula_facts("int q = a / b;", python=False), [])

    def test_unclear_programs_give_no_facts(self):
        self.assertEqual(branch_facts("if a > b:\nif a > c:\nbig = a\nelse:\nbig = c\nelse:\nbig = b"), [])
        for unsafe in ("if open('x') > 1:\n  a", "if x[0] > 1:\n  a", "if 9**9**9 > x:\n  a", "if m > :\n  a", "if (lambda: 1)() > x:\n  a"):
            self.assertEqual(branch_facts(unsafe), [], unsafe)

    def test_nothing_from_the_student_is_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "ran"
            code = f"open({str(target)!r}, 'w')\nif __import__('pathlib').Path({str(target)!r}).touch() or x > 1:\n    pass"
            facts(code, True, True)
            self.assertFalse(target.exists())

    def test_unused_names_and_unreadable_uploads(self):
        self.assertEqual(unused_facts("a = 1\nb = 2\nprint(a)"), ["`b` gets a value but the program never uses it."])
        self.assertIn("this line: if x > 1", syntax_fact("x = 2\nif x > 1\n    print(x)"))
        self.assertEqual(syntax_fact("%matplotlib inline\n!pip list\nx = 1"), "")


class Proof(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.batch = Sources("RECORD", self.base)

    def run_checks(self, tests=None, **script):
        """script: program_test etc. as function(answer, request text)."""
        from pipeline.ingest import V21, load_json, read
        from pipeline.submission import load
        out, folder = self.batch.out / "RECORD", NEW / "prompts/data_science_python_lab"
        record = load_json(read(out / "ingest.json"))
        self.submission, self.transcription = load(self.batch.input / "RECORD", record), load_json(read(out / "transcription.json"))
        self.asked = questions(self.batch.pages, record["experiment_ids"])
        prompts = {n: (folder / f"{n}.md").read_text() for n in V21}
        with FakeOllama(script=script) as fake:
            found = F.check_questions(fake.client, prompts, self.batch.schemas, self.batch.pages, self.asked, record, self.submission,
                                      self.transcription, lambda stage: lambda entry: None, lambda *a, **k: None)
            self.chats = fake.chats()
        return F.split(found, self.asked, self.submission, self.transcription)

    @staticmethod
    def claims(*wanted):
        """Report these (part of the student text, mistake) in the program test."""
        def answer(value, user):
            text = re.search(r"<student_text>\n(.*?)\n</student_text>", user, re.S)[1]
            value["mistakes"] = [dict(dict(kind="code", why="It is wrong.", ocr_doubt=False), **m) for part, m in wanted if part in text]
            return value
        return answer

    def test_the_two_copies_never_meet_in_one_request(self):
        self.run_checks()
        for chat in self.chats:
            user = chat["messages"][1]["content"]
            self.assertFalse("Asha" in user and "Ravi" in user)  # test values of the record and of the notebook
        goals = [c for c in self.chats if "hard_cases" in c["format"]["properties"]]
        self.assertEqual(len(goals), 12)
        self.assertFalse(any("student_text" in c["messages"][1]["content"] for c in goals))

    def test_twelve_rows_and_a_gap_that_the_model_missed_is_not_right(self):
        rows, mistakes = self.run_checks()
        self.assertEqual([r["question"] for r in rows], [f"Q{n}" for n in range(1, 13)])
        self.assertEqual([r["question"] for r in rows if r["status"] != "Right"], ["Q5", "Q8", "Q9"])  # wrong variable, gap at 89.5, no colon
        self.assertEqual((rows[7]["status"], mistakes), ("Check with faculty", []))
        self.assertEqual({r["record_test_cases"] for r in rows}, {3})

    def test_a_mistake_in_the_record_is_reported_although_the_upload_is_right(self):
        rows, (found,) = self.run_checks(program_test=self.claims(("x // y", dict(wrote="q = x // y", correct="q = x / y"))))
        self.assertEqual((found["place"], found["page"], found["shown_to_student"], rows[2]["status"]), ("record", 3, True, "Fix it"))

    def test_a_possible_reading_error_goes_to_faculty_only(self):
        line = 'print("Volume =", v "Surface =", s)'
        rows, (found,) = self.run_checks(program_test=self.claims((line, dict(wrote=line, correct='print("Volume =", v, "Surface =", s)'))))
        self.assertEqual((found["shown_to_student"], found["reason"], found["page"]), (False, F.UNSURE, 4))
        self.assertEqual(rows[3]["status"], "Check with faculty")

    def test_a_line_that_does_not_exist_is_removed_and_flagged(self):
        rows, (found,) = self.run_checks(program_test=self.claims(("q = x // y", dict(wrote="q = invented(x)", correct="q = x / y"))))
        self.assertEqual((found["shown_to_student"], found["reason"]), (False, F.NOT_FOUND))
        self.assertEqual(rows[2]["status"], "Check with faculty")
        self.assertIn("quote a line that was not found", " ".join(F.reasons(rows, [found], True)))

    def test_a_claim_that_three_inputs_do_not_confirm_is_not_shown(self):
        def same(value, user):
            value["tries"] = [dict(t, student="4.5", corrected="4", wanted="4.5") for t in value["tries"]]
            return value
        rows, (found,) = self.run_checks(second_look=same, program_test=self.claims(("q = x // y", dict(wrote="q = x // y", correct="q = x / y"))))
        self.assertEqual((found["shown_to_student"], found["reason"], rows[2]["status"]), (False, F.REFUTED, "Right"))

    def test_a_wrong_correction_is_replaced(self):
        def answer(value, user):
            text = re.search(r"<student_text>\n(.*?)\n</student_text>", user, re.S)[1]
            say = lambda wrote, correct: [dict(kind="code", why=f"Use `{correct}`.", ocr_doubt=False, wrote=wrote, correct=correct)]
            if "q = x // y" in text:
                value["mistakes"] = say("q = x // y", "q = y / x")
            elif "q = y / x" in text:
                value["mistakes"] = say("q = y / x", "q = x / y")
            return value
        rows, (found,) = self.run_checks(program_test=answer)
        self.assertEqual((found["wrote"], found["correct"], found["shown_to_student"]), ("q = x // y", "q = x / y", True))

    def test_a_correction_that_is_taken_back_is_not_shown(self):
        def answer(value, user):
            text = re.search(r"<student_text>\n(.*?)\n</student_text>", user, re.S)[1]
            for wrote, correct in (("k = int(input", "k = float(input"), ("k = float(input", "k = int(input")):
                if wrote in text and "An earlier test" not in user:
                    line = next(r for r in text.splitlines() if wrote in r)
                    value["mistakes"] = [dict(kind="code", why="Wrong type.", ocr_doubt=False, wrote=line, correct=line.replace(wrote, correct))]
            return value
        rows, mistakes = self.run_checks(program_test=answer)
        self.assertEqual({(m["question"], m["shown_to_student"], m["reason"]) for m in mistakes}, {("Q9", False, F.REFUTED)})
        self.assertEqual(rows[8]["status"], "Check with faculty")  # the line has no colon

    def test_a_wrong_result_without_a_proven_correction_goes_to_faculty(self):
        def odd(value, user):
            if "k % 2" in user:
                value["tries"] = [dict(value["tries"][0], input="k = 81", student="5", wanted="6")]
            return value
        rows, mistakes = self.run_checks(program_test=odd)
        self.assertEqual((rows[8]["status"], mistakes), ("Check with faculty", []))

    def test_a_correction_that_does_not_pass_is_not_shown(self):
        def answer(value, user):
            if "if k %" in user:  # wrong before and after the correction
                value["tries"] = [dict(value["tries"][0], input="k = 81", student="5", wanted="6")]
                if "if k % 2 == 0:" in user:
                    value["mistakes"] = [dict(kind="code", why="Wrong.", ocr_doubt=False, wrote="if k % 2 == 0:", correct="if k % 3 == 1 + k:")]
            return value

        def yes(value, user):
            value["tries"] = [dict(t, student="1", corrected="2", wanted="2") for t in value["tries"]]
            return value
        rows, mistakes = self.run_checks(program_test=answer, second_look=yes)
        self.assertTrue(mistakes)
        self.assertEqual({(m["question"], m["shown_to_student"]) for m in mistakes}, {("Q9", False)})
        self.assertEqual(rows[8]["status"], "Check with faculty")

    def test_suspicion_never_reaches_the_student(self):
        for words in ("This is copied from another student.", "Someone else wrote this.", "It looks like cheating."):
            _, (found,) = self.run_checks(program_test=self.claims(("q = x // y", dict(wrote="q = x // y", correct="q = x / y", why=words))))
            self.assertEqual((found["shown_to_student"], found["reason"]), (False, F.WORDING), words)

    def test_new_inputs_are_asked_for(self):
        text = 'l = 5\nInput: 5, 3\nOutput: 15'
        self.assertTrue(F.only_known_inputs(dict(tries=[dict(input="5, 3")]), text))
        self.assertFalse(F.only_known_inputs(dict(tries=[dict(input="5, 3"), dict(input="l=7")]), text))
        self.assertFalse(F.only_known_inputs(dict(tries=[dict(input="none")]), 'Sample input and output:\nprint("Hello")\nInput: none'))

    def test_one_program_without_an_answer_does_not_hold_back_the_student(self):
        def endless(value, user):
            return {"_reply": dict(done_reason="length")} if "k % 2" in user else value
        rows, mistakes = self.run_checks(program_test=endless)
        self.assertEqual((rows[8]["status"], rows[6]["status"], mistakes), ("Check with faculty", "Right", []))
        limits = {c["options"]["num_predict"] for c in self.chats if "mistakes" in c["format"]["properties"]}
        self.assertEqual(limits, {F.SHORT})

    def test_missing_work_is_not_done_and_a_try_without_a_mistake_is_flagged(self):
        def none(value, user):
            value["questions"] = [dict(q, status="Not done", **{k: [] for k in ("record_pages", "cells", "files") if k in q})
                                  if q["question"] == "Q12" else q for q in value["questions"]]
            return value
        rows, mistakes = self.run_checks(record_finder=none, upload_finder=none)
        self.assertEqual((rows[11]["status"], rows[10]["status"], mistakes), ("Not done", "Right", []))



class Rules(unittest.TestCase):
    def test_results_are_compared_without_mixing_up_opposites(self):
        self.assertTrue(F.same_result("Largest is 10", "10"))
        self.assertTrue(F.same_result("Reverse: olleh", "olleh"))
        self.assertTrue(F.same_result("Sum is 15.0", "15"))
        self.assertFalse(F.same_result("4", "4.5"))
        self.assertFalse(F.same_result("Leap year", "Not a leap year"))
        self.assertFalse(F.same_result("Largest is 10", "0"))

    def test_small_changes_are_possible_reading_errors(self):
        for wrote, correct in (("if k == 0", "if k == 0:"), ("print(a b)", "print(a, b)"), ("prlnt(a)", "print(a)"), ("x = l0", "x = 10")):
            self.assertTrue(F.small_change(wrote, correct), wrote)
        for wrote, correct in (("q = x // y", "q = x / y"), ("text = str(count)", "text = str(price)"), ('n = input("N")', 'n = int(input("N"))')):
            self.assertFalse(F.small_change(wrote, correct), wrote)

    def test_a_misspelt_label_is_spelling(self):
        self.assertEqual(F.kind_of(mistake(wrote='print("Nmae is", x)', correct='print("Name is", x)')), "spelling")
        self.assertEqual(F.kind_of(mistake(wrote='print("Even")', correct='print("Odd")')), "code")
        self.assertEqual(F.kind_of(mistake()), "code")

    def test_another_wording_or_style_is_not_a_mistake(self):
        for wrote, correct in (('print("Even")', 'print(f"{k} is even")'), ("l = 6", "l = float(input())"), ("count = 12", "# not needed"), ("m = [60, 70]", "m = list(map(int, input().split()))"), ('n = int(input("n: "))', 'n = int(input("Number: "))'), ("count = 12", "price = 45.75"),
                               ('print("Volume =", v, "Surface =", s)', 'print(f"Volume: {v}, Surface Area: {s}")'),
                               ('print("Zero")', 'print("zero")')):
            self.assertTrue(F.preference(mistake(wrote=wrote, correct=correct)), wrote)
        for wrote, correct in (('print("Even")', 'print("Odd")'), ('print("Age is", name)', 'print("Age is", age)'), ("f = 0", "f = 1"),
                               ('print("V =", v "S =", s)', 'print("V =", v, "S =", s)'), ('print("V =", v "S =", s)', 'print("V:", v, "S:", s)'),
                               ('print("Leap year")', 'print("Not a leap year")'), ('print("Reverse:", word[::1])', 'print("Reverse:", word[::-1])'),
                               ('n = input("N: ")', 'n = int(input("N: "))')):
            self.assertFalse(F.preference(mistake(wrote=wrote, correct=correct)), wrote)

    def test_the_second_look_does_not_see_written_outputs(self):
        page = planted.record_pages(planted.copies(planted.PLANS["RECORD"])["record"])[4]
        left = F.without_outputs(page)
        self.assertNotIn("Output", left)
        self.assertNotIn("<class", left)
        for row in planted.copies(planted.PLANS["RECORD"])["record"][5][0]:
            self.assertIn(row, left)

    def test_sentences_speak_to_the_student(self):
        for old, new in (("Read a number.", "You read a number."), ("Displayed it.", "You displayed it."), ("You used `max()`.", "You used `max()`."),
                         ("Your program adds.", "Your program adds."), ("The program adds.", "The program adds.")):
            self.assertEqual(F.to_you(old), new)

    def test_rounding_is_a_mistake_only_when_the_question_asks_for_it(self):
        rounds = mistake(wrote='print("F:", f)', correct='print("F:", round(f, 2))')
        self.assertTrue(F.only_rounds(rounds, "Display it in Fahrenheit."))
        self.assertTrue(F.only_rounds(mistake(wrote='print(f"{f}")', correct='print(f"{f:.2f}")'), ""))
        self.assertFalse(F.only_rounds(rounds, "Display it with two decimal places."))
        self.assertFalse(F.only_rounds(mistake(wrote="f = c * 5 / 9 + 32", correct="f = round(c * 9 / 5 + 32, 2)"), ""))

    def test_headings_are_not_program_lines(self):
        for head in ("Program.", "Program:", "Test case 2", "Sample input and output:", "Question No: 4", "Output"):
            self.assertTrue(F.preference(mistake(wrote=head, correct='l = float(input("Length: "))')), head)
        self.assertTrue(F.preference(mistake(wrote="l = 5", correct="l = l")))
        self.assertTrue(F.preference(mistake(wrote="Test case 1\nInput: 2024", correct="Test case 1\nInput: 2024\nOutput: Leap year")))
        self.assertFalse(F.preference(mistake(kind="output", wrote="Output: 5", correct="Output: 6")))
        for line in ("q = x // y", "output = a + b", "if k % 2 == 0", "code(5)", "else"):
            self.assertFalse(F.preference(mistake(wrote=line, correct="q = x / y")), line)

    def test_a_part_of_a_line_becomes_the_full_line(self):
        text = "a = 1\ntext = str(count)  # float to string\nprint(text)"
        m = F.whole_line(mistake(wrote="text = str(count)", correct="text = str(price)"), text)
        self.assertEqual((m["wrote"], m["correct"]), ("text = str(count)  # float to string", "text = str(price)  # float to string"))
        self.assertIn("str(price)  # float", F.with_correction(m, text))
        self.assertIsNone(F.with_correction(mistake(wrote="q = x // y"), text))

    def test_a_correction_that_changes_nothing_is_left_out(self):
        code = ('m = float(input())\nif m >= 90:\n    print("A")\nelif m >= 75 and m <= 89:\n    print("B")\nelif m >= 50:\n    print("C")\n'
                'else:\n    print("Fail")')
        real = mistake(wrote="elif m >= 75 and m <= 89:", correct="elif m >= 75:")
        idle = mistake(wrote="elif m >= 50:", correct="elif m >= 50 and m < 75:")
        for order in ([real, idle], [idle, real]):
            self.assertEqual(F.without_idle(order, code), [real])

    def test_only_the_changed_line_is_quoted(self):
        m = F.narrow(mistake(wrote="a = 1\nb = a\nprint(c)", correct="a = 1\nb = a\nprint(b)"))
        self.assertEqual((m["wrote"], m["correct"]), ("print(c)", "print(b)"))

    def test_the_words_of_the_student_report(self):
        self.assertIsNone(F.unfit("You copied the value into a new list."))
        self.assertIsNone(F.unfit("Use `copy()` to copy the list."))
        self.assertIsNotNone(F.unfit("The output is copied from the record."))


class Pages(unittest.TestCase):
    def page_count(self, html):
        return html.count('<section class="page">')

    def test_two_pages_with_twelve_questions(self):
        html = paged_student_report(view(mistakes=[mistake()]), META)
        self.assertEqual(self.page_count(html), 2)
        for words in ("What you did", "Your mistakes and the correct answers", "Your marks: 80 out of 100", "Completion 16, Code 16, Results 16",
                      "Your faculty will confirm the final marks", "Try this before your viva", "You wrote", "Correct answer", "page 1",
                      "Page 1 of 2", "Week 1, Basic Python Lab", "DEMO01"):
            self.assertTrue(words in html, words)

    def test_no_mistake_is_said(self):
        html = paged_student_report(view(), META)
        self.assertEqual(self.page_count(html), 2)
        self.assertTrue("We found no mistakes" in html, "We found no mistakes")

    def test_many_mistakes_continue_and_none_is_lost(self):
        many = [mistake(question=f"Q{i % 12 + 1}", wrote=f"wrong_{i} = 1", correct=f"right_{i} = 1") for i in range(20)]
        html = paged_student_report(view(mistakes=many), META)
        self.assertGreater(self.page_count(html), 2)
        for i in range(20):
            self.assertTrue(f"wrong_{i} = 1" in html, f"wrong_{i} = 1")
            self.assertTrue(f"right_{i} = 1" in html, f"right_{i} = 1")

    def test_no_page_is_filled_beyond_its_room(self):
        shown = cards(view(mistakes=[mistake(wrote=f"x{i} = 1", correct="y = 1") for i in range(30)]))
        for page in filled(shown, card_height)[0]:
            self.assertLessEqual(sum(map(card_height, page)), PAGE)
        for page in filled(view(60)["questions"], question_height, 74)[0]:
            self.assertLessEqual(sum(map(question_height, page)), PAGE)

    def test_a_long_week_still_has_two_pages(self):
        week = view(15, [mistake()])
        for q in week["questions"]:
            q["did"] = "You used `str()` and `int()` to change a float to a string and digits to an integer."
        html = paged_student_report(week, META)
        self.assertEqual(self.page_count(html), 2)
        self.assertIn('<table class="compact">', html)

    def test_the_same_line_in_both_copies_names_both_places_and_spelling_is_last(self):
        shown = cards(view(mistakes=[mistake(kind="spelling", wrote="Nmae", correct="Name"), mistake(),
                                     mistake(place="notebook", page=None, cell_index=2, file="lab.ipynb")]))
        self.assertEqual([c["title"] for c in shown], ["Sum", "Spelling"])
        self.assertEqual(shown[0]["places"], ["page 1", "notebook"])

    def test_text_is_escaped(self):
        html = paged_student_report(view(mistakes=[mistake(wrote="<script>x</script>", why="`<b>` is wrong <i>")]), META)
        self.assertFalse("<script" in html, "<script")
        self.assertFalse("<i>" in html, "<i>")


class Kits(unittest.TestCase):
    def test_the_portal_page_gets_the_lists_it_shows(self):
        from portal_run import for_page
        student = view(2, [mistake()])
        for_page(student)
        self.assertEqual((len(student["did_well"]), student["next_steps"]), (2, [student["viva_task"]]))
        self.assertIn("(page 1)", student["improve"][0])
        old = dict(did_well=["a"], improve=[], next_steps=[])
        for_page(old)
        self.assertEqual(old, dict(did_well=["a"], improve=[], next_steps=[]))

    def test_both_versions_can_be_chosen(self):
        self.assertEqual((DEFAULTS["kit"], KIT.name), ("v2", "v2"))
        self.assertIn(options()["kit"], ("v2", "v2.1", "v2.2"))  # settings.json decides
        self.assertEqual(kit_folder("v2.1").name, "v2.1")
        for wrong in ("v3", "../v2", ""):
            with self.assertRaises(ValueError):
                kit_folder(wrong)

    def test_the_whole_run_makes_both_reports(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            planted.build(base, ["RECORD", "CLEAN"], NEW / "prompts")
            claim = Proof.claims(("q = x // y", dict(wrote="q = x // y", correct="q = x / y")),
                                 ('v "Surface', dict(wrote='print("Volume =", v "Surface =", s)', correct='print("Volume =", v, "Surface =", s)')))
            with FakeOllama(script=dict(program_test=claim)) as fake:
                batch = Batch("W01", NEW / "prompts", base, fake.client, lambda *a, **k: None, today="2026-12-29")
                states = {n: batch.one(n) for n in ("RECORD", "CLEAN")}
                goals = [c for c in fake.chats() if "hard_cases" in c["format"]["properties"]]
                before = len(fake.chats())
                batch.one("RECORD")
                self.assertEqual(len(fake.chats()), before)  # nothing changed, so nothing is asked again
            self.assertEqual(len(goals), 12)  # once for the week, not for each student
            self.assertEqual([s.get("reason") for s in states.values()], [None, None])
            folder = base / "work/v2.1/W01/RECORD"
            result = json.loads((folder / "evaluation.json").read_text())
            student, faculty = (folder / "student.html").read_text(), (folder / "faculty.html").read_text()
            self.assertEqual(set(result["student_view"]), {"overall_summary", "questions", "mistakes", "marks", "viva_task"})
            self.assertEqual(result["student_view"]["marks"][0]["total"], sum(result["student_view"]["marks"][0]["scores"].values()))
            self.assertTrue("q = x // y" in student, "q = x // y")
            self.assertFalse("Surface =" in student, "Surface =")  # a possible reading error is for faculty
            self.assertTrue("record page 4" in faculty, "record page 4")
            self.assertTrue("reading error" in faculty, "reading error")
            self.assertFalse("FACULTY-ONLY" in student, "FACULTY-ONLY")
            self.assertTrue(states["RECORD"]["evaluation.json"]["reasons"])


if __name__ == "__main__":
    unittest.main()
