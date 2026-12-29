"""V2.2: programs that Python can follow, provable mistakes, the second reading and the check against the manual. Invented data only."""
import base64
import json
from pathlib import Path
import tempfile
import unittest

from pipeline import feedback as F
from pipeline import python_check as C
from pipeline import second_reading as R
from pipeline import web_check
from pipeline.batch_eval import Batch
from pipeline.checks import evidence_of_inconsistencies, sections_of_pages, source_of_results
from pipeline.ingest import V22, kit_folder, load_json, read
from pipeline.programs import laid_out, programs, segments
from pipeline.proofs import find, verdict
from pipeline.trace import compared, outputs, stops_at
from tests import planted
from tests.fake_ollama import FakeOllama

KIT = kit_folder("v2.2")
FOLDER = KIT / "prompts/data_science_python_lab"
PROMPTS = {n: (FOLDER / f"{n}.md").read_text() for n in V22}
SCHEMAS = {f"{n}_schema": load_json(read(KIT / f"{n}_schema.json")) for n in V22}
EVEN = 'n = int(input("Number: "))\nif n % 2 == 0:\n    print("Even")\nelse:\n    print("Odd")'
GRADES = ('m = float(input())\nif m >= 90 and m <= 100:\n    print("A")\nelif m >= 75 and m <= 89:\n    print("B")\n'
          'elif m >= 60 and m <= 74:\n    print("C")\nelse:\n    print("Fail")')


def rules(code, question="", **more):
    return [(m["rule"], m["wrote"].strip(), m["correct"].strip()) for m in find(code, question, **more)[0]]


class Followed(unittest.TestCase):
    """trace.py works out what a program displays."""

    def test_simple_programs(self):
        self.assertEqual([(v, t.strip()) for v, t, _ in outputs(EVEN)][:2], [([6], "Even"), ([7], "Odd")])
        code = 'def area(w, h=2):\n    return w * h\ntotal = 0\nfor i in range(1, 4):\n    total += area(i)\nprint(f"{total:.1f}", [x for x in "abc" if x != "b"])'
        self.assertEqual(outputs(code), [([], "12.0 ['a', 'c']\n", None)])
        self.assertEqual(outputs('s = "Red Car"\nprint(s.upper(), s[::-1], s.split(), len(s), s[-3:])')[0][1], "RED CAR raC deR ['Red', 'Car'] 7 Car\n")

    def test_the_students_own_values_come_first_and_texts_stay(self):
        rows = outputs('w = 5\nh = 4\nname = "Red Car"\nprint(w * h, name.replace("Red", "Blue"))')
        self.assertEqual(rows[0][1], "20 Blue Car\n")
        self.assertTrue(len(rows) > 2 and all("Blue Car" in r[1] for r in rows))

    def test_errors_of_the_program_are_results(self):
        self.assertEqual({e for _, _, e in outputs('k = input()\nif k > 3:\n    print(k)')}, {"TypeError"})
        self.assertEqual(stops_at('s = "a"\nprint(s)\nprint(s.len(s))'), (3, "AttributeError"))
        self.assertIsNone(stops_at(EVEN))

    def test_nothing_is_run_and_everything_else_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "ran"
            for code in (f"open({str(target)!r}, 'w')", "import os\nos.system('true')", "print(().__class__.__bases__)", "eval('1')", "exec('x = 1')",
                         f"__import__('pathlib').Path({str(target)!r}).touch()", "while True:\n    pass", "x = 9 ** 9 ** 9\nprint(x)", "print('a' * 10 ** 9)",
                         "print(f'{5:99999999}')", "print('{0.__class__}'.format(5))", "def f():\n    return f()\nf()", "l = [1]\nwhile True:\n    l = l + l",
                         "print('%99999999d' % 5)", "print(getattr(5, 'real'))", "x = 'a'\nfor i in range(4000):\n    x = x + x"):
                self.assertIsNone(outputs(code), code)
            self.assertFalse(target.exists())

    def test_a_correction_that_changes_nothing(self):
        self.assertEqual(compared(EVEN, EVEN.replace("int(input", "float(input")), [])  # the usual wrong claim of a small model
        self.assertEqual(compared('a = 9\nb = 4\nprint("Division:", a // b)', 'a = 9\nb = 4\nprint("Division:", a / b)')[0], ([9, 4], "Division: 2", "Division: 2.25"))
        self.assertIsNone(compared("import os", "import sys"))


class Proven(unittest.TestCase):
    """proofs.py finds mistakes without a model."""

    def test_a_remainder_that_can_never_be_reached(self):
        code = 'y = int(input())\nif (y % 4 == 0 and y % 100 != 100) or y % 400 == 0:\n    print("Leap")\nelse:\n    print("Not")'
        self.assertEqual(rules(code), [("impossible", "if (y % 4 == 0 and y % 100 != 100) or y % 400 == 0:", "if (y % 4 == 0 and y % 100 != 0) or y % 400 == 0:")])
        ask = "Check whether a year is a leap year."
        self.assertEqual((verdict(code, ask)["right"], verdict(code, ask)["input"]), (False, [1900]))
        self.assertEqual(verdict(find(code, ask)[1], ask), dict(right=True))

    def test_a_decimal_between_two_grades(self):
        found, fixed = find(GRADES, "Display the grade.")
        self.assertEqual([m["rule"] for m in found], ["hole"])  # the second gap is the same mistake
        self.assertIn("89.5", found[0]["why"])
        self.assertIn("m >= 60 and m < 75", fixed)
        self.assertEqual(rules(GRADES.replace("float", "int")), [])
        self.assertEqual(rules(GRADES, "A from 90 to 100, B from 75 to 89, C from 60 to 74"), [])  # the question itself has the gaps

    def test_names_and_values(self):
        self.assertEqual(rules("Total = 5\nprint(total)"), [("name", "Total = 5", "total = 5")])
        self.assertEqual(rules("a = input()\nb = input()\nab = a + ab\nprint(ab)"), [("unset", "ab = a + ab", "ab = a + b")])
        self.assertEqual(rules("k = input()\nif k > 0:\n    print(k)"), [("text", "k = input()", "k = int(input())")])
        self.assertEqual(rules("a = float(input())\nb = input()\nif a > b:\n    print(a)"), [("text", "b = input()", "b = float(input())")])
        self.assertEqual(rules("a = input()\nb = input()\nif a > b:\n    print(a + b)"), [])  # two texts can be compared and joined
        self.assertEqual(rules('x = 4\ny = 4\nprint("same:", x = y)'), [("equal", 'print("same:", x = y)', 'print("same:", x == y)')])
        self.assertEqual(rules("count = 1\nprint(count)\nresult = 2\nprint(result)"), [])
        many = 'word1 = "tree"\nprint(word[0])\nprint(word[1])\nprint(word1)'
        self.assertEqual(rules(many), [("name", "print(word[0])", "print(word1[0])")])  # one mistake, although it is on two lines
        self.assertIn("print(word1[1])", find(many)[1])

    def test_labels(self):
        ask = "Perform addition, subtraction, division and modulus."
        self.assertEqual(rules('a = 9\nb = 4\nprint("Division:", a // b)', ask), [("sign", 'print("Division:", a // b)', 'print("Division:", a / b)')])
        self.assertEqual(rules('a = 9\nb = 4\nprint("Floor division:", a // b)', ask), [])
        self.assertEqual(rules('a = 9\nb = 4\nprint("Division:", a // b)', "Display the quotient and the remainder (integer division)."), [])
        self.assertEqual(rules('a = 9\nb = 4\nprint("Add:", a - b)', ask), [("sign", 'print("Add:", a - b)', 'print("Add:", a + b)')])
        self.assertEqual(rules('s = "x"\nprint("upper:", s.upper())\nprint("upper:", s.lower())'), [("label", 'print("upper:", s.lower())', 'print("lower:", s.lower())')])
        wrong = 'n = 12\np = float(n)\nt = str(n)\nprint("float to string:", type(p), type(t))'
        self.assertEqual(rules(wrong), [("conversion", "t = str(n)", "t = str(p)")])
        self.assertEqual(rules(wrong.replace("str(n)", "str(p)")), [])
        found, fixed = find(wrong + "\nk = int(t)\nprint(k)")
        self.assertIn("k = int(float(t))", fixed)  # int("12.0") would stop, so the next line changes too
        self.assertIn("`k = int(float(t))`", found[0]["why"])

    def test_marks_are_repaired_and_the_same_mark_is_one_mistake(self):
        code = 'm = 5\nif m > 3\n    print("a")\nelif m > 2\n    print("b")\nelse:\n    print("c")\nprint("end" m)'
        found, fixed = find(code)
        self.assertEqual([m["wrote"] for m in found], ["if m > 3", 'print("end" m)'])
        self.assertIn("1 more line of", found[0]["why"])
        self.assertIn('print("end", m)', fixed)
        self.assertIsNone(find("this is not ( Python at all")[1])

    def test_a_large_first_letter_in_handwriting_is_not_a_mistake(self):
        self.assertEqual(find('Print("a")\nIf 2 > 1:\n    Print("b")', handwritten=True), ([], 'print("a")\nif 2 > 1:\n    print("b")'))
        self.assertTrue(find('k = 1\nPrint("a" k)', handwritten=True)[0][0]["wrote"].startswith("Print"))  # the quote stays the student's line

    def test_a_name_with_a_gap_or_a_dot_on_paper_is_one_name(self):
        self.assertEqual(find('roll.no = input()\nprint("roll.no", roll.no)', handwritten=True), ([], 'roll_no = input()\nprint("roll.no", roll_no)'))
        self.assertEqual(find("Name 2 = 5\nprint(Name 2)", handwritten=True), ([], "Name2 = 5\nprint(Name2)"))
        self.assertIsNone(find("Name 2 = 5\nprint(Name 2)")[1])  # uploaded text is exact

    def test_right_programs_stay_right(self):
        largest = 'a = int(input())\nb = int(input())\nc = int(input())\n{}'
        for body, right in (('if a > b and a > c:\n    print(a)\nelif b > c:\n    print(b)\nelse:\n    print(c)', True),
                            ('if a < b > c:\n    print("max", b)\nelif a < c:\n    print("max", c)\nelse:\n    print("max", a)', True),
                            ('if a > b and a > c:\n    print(a)\nelif b > a:\n    print(b)\nelse:\n    print(c)', False)):
            code = largest.format(body)
            self.assertEqual(find(code, "Find the largest of three numbers.")[0], [])
            self.assertEqual(verdict(code, "Find the largest of three numbers.")["right"], right, body)
        self.assertEqual(verdict(EVEN, "Check whether a number is even or odd."), dict(right=True))
        self.assertIsNone(verdict(EVEN, "Display the number."))


ASKED = [dict(id=f"Q{n}", number=str(n), experiment_id="Week 1", text=t, about="") for n, t in (
    (1, "Write a program to calculate the area of a circle."), (2, "Write a program to check whether a number is even or odd."),
    (3, "Write a program to reverse a string using slicing."))]
PAPER = """1. Aim: To calculate the area of a circle
Description:
The area is pi * r * r. print() is used to display it.
Code:-
r = 5
print("area:", 3.14 *
r * r)
Output
area: 78.5
2. Aim: To check whether a number is even or
odd
Program
n = int(input("Number: "))
if n % 2 == 0:
print("Even")
else:
print("Odd")
Output:
Number: 4
Even
3) Reverse a string using slicing
s = "abc"
print(s[::-1])"""


class Paper(unittest.TestCase):
    """programs.py finds the programs in the text of a record."""

    def test_each_question_gets_its_own_program(self):
        rows = PAPER.splitlines()
        places = segments(rows, ASKED)
        self.assertEqual(sorted(places), ["Q1", "Q2", "Q3"])
        found = {q: [p[1] for p in programs(rows[a:b])] for q, (a, b) in places.items()}
        self.assertEqual(found["Q1"], [["r = 5", 'print("area:", 3.14 * r * r)']])  # one line that did not fit on the paper
        self.assertEqual(found["Q2"], [EVEN.splitlines()])  # with its indents, without the output
        self.assertEqual(found["Q3"], [['s = "abc"', "print(s[::-1])"]])

    def test_a_question_without_a_certain_end_is_left_out(self):
        rows = PAPER.replace("2. Aim: To check whether a number is even or\nodd", "Next one").splitlines()
        self.assertEqual(sorted(segments(rows, ASKED)), ["Q3"])

    def test_a_long_file_is_split_at_its_headings(self):
        text = ('"""Made by Colab.\n\nPROGRAM 1: Area of a circle.\n"""\n\nr = 5\nprint("area:", 3.14 * r * r)\n\n"""PROGRAM 2: Check whether a number is even or odd."""\n\n'
                + EVEN + '\n\n# 3. Reverse a string using slicing\ns = "abc"\nprint(s[::-1])\n')
        found = C.file_programs(text, ASKED)
        self.assertEqual(sorted(found), ["Q1", "Q2", "Q3"])
        self.assertIn(EVEN, found["Q2"])
        self.assertEqual([len(outputs(code)) > 0 for code in found.values()], [True] * 3)
        self.assertEqual(C.file_programs("x = 1\nprint(x)", ASKED), {})

    def test_a_text_that_goes_on_over_several_lines_of_paper_is_one_line(self):
        rows = ['c = int(input("Your choice:', "1.Add, 2.Subtract", "3.Multiply 4.Divide", '5.Modulus:")', "if c == 1:", '    print("Add")']
        (_, lines, _), = programs(rows)
        self.assertEqual(lines[0], 'c = int(input("Your choice: 1.Add, 2.Subtract 3.Multiply 4.Divide 5.Modulus:")')
        found, fixed = find("\n".join(lines), handwritten=True)
        self.assertEqual([m["rule"] for m in found], ["mark"])  # only the bracket is missing
        self.assertIsNotNone(fixed)
        wrong = ["print('Div :, a/b)", "print('Mod :', a%b)"]
        self.assertEqual(programs(wrong)[0][1], wrong)

    def test_the_headings_of_a_notebook_place_its_cells(self):
        cells = {1: ("markdown", "Name: X\nRoll no: 51"), 2: ("markdown", "Question 1"), 3: ("code", "r = 5"), 4: ("code", "print(r)"),
                 5: ("markdown", "**Question 2**"), 6: ("code", EVEN), 7: ("code", "# 3. Reverse a string using slicing\nprint('abc'[::-1])"), 8: ("code", "")}
        self.assertEqual(C.cell_places(cells, ASKED), {"Q1": [3, 4], "Q2": [6], "Q3": [7]})
        del cells[5]  # without its heading, the place of question 1 and 2 is not certain
        self.assertEqual(C.cell_places(cells, ASKED), {"Q3": [7]})
        self.assertEqual(C.cell_places({1: ("code", "x = 1"), 2: ("code", "y = 2")}, ASKED), {})

    def test_a_quote_is_the_line_that_the_student_wrote(self):
        m = C.only_changed(dict(wrote='elif m >= 5 and k < 6:\n    print("D")', correct='elif m >= 5 and m < 6:\n    print("D")'))
        self.assertEqual((m["wrote"], m["correct"]), ("elif m >= 5 and k < 6:", "elif m >= 5 and m < 6:"))
        self.assertEqual(C.as_written(m["wrote"], "x\nelif m >= 5 and k < 6:", "x\nelif m >= 5 and k < 6"), "elif m >= 5 and k < 6")

    def test_signs_that_look_the_same_on_paper(self):
        self.assertEqual(F.look_alike("strings.split()"), F.look_alike("string5.split()"))
        self.assertEqual(F.look_alike("string[0]"), F.look_alike("string1[0]"))
        self.assertEqual(F.look_alike("p = a * (l + b)"), F.look_alike("p = 2 * (l + b)"))
        self.assertEqual(F.look_alike("if x == 0;"), F.look_alike("if x == 0:"))
        self.assertNotEqual(F.look_alike("if x == 0"), F.look_alike("if x == 0:"))
        self.assertNotEqual(F.look_alike("c = str(a)"), F.look_alike("c = str(b)"))
        for wrote, correct, too_many in (("n = s.len(s)", "n = len(s)", True), ('print("n:", number num)', 'print("n:", num)', True),
                                         ("p = a * (l + b)", "p = 2 * (l + b)", False), ("c = str(a)", "c = str(b)", False), ("if n = 0:", "if n == 0:", False)):
            self.assertEqual(F.one_word_too_many(dict(wrote=wrote, correct=correct)), too_many, wrote)
        self.assertNotEqual(F.look_alike("if n = 0:"), F.look_alike("if n == 0:"))
        self.assertNotEqual(F.look_alike("print(a//b)"), F.look_alike("print(a/b)"))

    def test_no_character_inside_a_line_changes(self):
        rows = ["if x > 3 :", "Print( 'a' )", "else", "y  = 'b' +c"]
        lines, _ = laid_out(rows)
        self.assertEqual([r.strip() for r in lines], rows)


class Readings(unittest.TestCase):
    def test_which_line_a_reading_shows(self):
        page = 'a = 9\nprint("Division:", a / b)\nprint("Area" area)\nif m >= 40'
        self.assertFalse(R.supports(page, 'print("Division:", a // b)', 'print("Division:", a / b)'))
        self.assertTrue(R.supports(page, 'print("Area" area)', 'print("Area", area)'))
        self.assertTrue(R.supports(page, "if m >= 40", "if m >= 40:"))
        self.assertFalse(R.supports("if m >= 40:", "if m >= 40", "if m >= 40:"))
        self.assertIsNone(R.supports("nothing like it", "t = str(a)", "t = str(b)"))

    def test_two_readings_must_agree(self):
        wrong = dict(page=1, wrote="d = a // b", correct="d = a / b", rule="sign")
        asked = []

        def third(text):
            return lambda page: asked.append(page) or text
        self.assertTrue(R.Evidence({1: "d = a // b"}, third("")).of(wrong, [1]))
        self.assertEqual(asked, [])  # the third reading is only made when it is needed
        self.assertTrue(R.Evidence({1: "d = a / b"}, third("d = a // b")).of(wrong, [1]))
        self.assertFalse(R.Evidence({1: "d = a / b"}, third("d = a / b")).of(wrong, [1]))
        self.assertIsNone(R.Evidence({1: "smudge"}, third(None)).of(wrong, [1]))
        quote = dict(page=1, wrote="print('a)", correct="print('a')", rule="mark")
        self.assertIsNone(R.Evidence({1: "print('a)"}, third("smudge")).of(quote, [1]))  # a small stroke needs all three
        self.assertTrue(R.Evidence({1: "print('a)"}, third("print('a)")).of(quote, [1]))

    def test_a_misspelt_word_must_be_in_both_readings(self):
        m = dict(page=1, wrote='print("bigest")', correct='print("biggest")')
        self.assertTrue(R.Evidence({1: 'print ( " bigest" )'}).word(m, []))
        self.assertFalse(R.Evidence({1: 'print("biggest")'}).word(m, []))

    def test_lost_indents_come_from_the_first_reading(self):
        first = 'if n > 0:\n    print("yes")\nprint("end")'
        self.assertEqual(R.with_indents('if n > 0:\nprint("yes")\nprint("end")', first), first)
        self.assertEqual(R.with_indents("a\nb", "c\nd"), "a\nb")

    def test_a_stuck_model_is_noticed(self):
        self.assertTrue(R.looping("the same line\n" * 30))
        self.assertFalse(R.looping("\n".join(f"line {i}" for i in range(30))))
        self.assertEqual(R.tidy("```python\nx = 1  \n```"), "x = 1")

    def test_pages_are_read_once_and_a_failed_page_keeps_the_first_reading(self):
        first = {1: "pant('a')", 2: "x = 1"}

        def reply(value, user):
            return value
        with tempfile.TemporaryDirectory() as tmp, FakeOllama(script=dict(reading=reply)) as fake:
            pages = iter(["print('a')", dict(done_reason="length"), dict(done_reason="length")])
            fake.script["reading"] = lambda value, user: (lambda p: dict(_reply=p) if isinstance(p, dict) else p)(next(pages))
            shot = b"\x89PNG picture"
            done = R.read_record(b"%PDF-1", Path(tmp), fake.client, lambda c: None, first, renderer=lambda pdf, page, edge: shot)
            self.assertEqual([(p["status"], p["text"]) for p in done.values()], [("ok", "print('a')"), ("unread", "")])
            sent = fake.chats()
            self.assertEqual(sent[0]["messages"][0]["images"], [base64.b64encode(shot).decode()])
            R.read_record(b"%PDF-1", Path(tmp), fake.client, lambda c: None, first, renderer=lambda *a: self.fail("read again"))
            ocr = dict(page_count=2, pages=[dict(page=p, status="ok", text=t) for p, t in first.items()])
            result, reading = R.combined(ocr, done)
            self.assertEqual([s["text"] for s in reading["sections"]], ["print('a')", "x = 1"])
            self.assertEqual(ocr["pages"][0]["text"], "pant('a')")  # the first reading is never overwritten


class Judged(unittest.TestCase):
    """python_check.py: the model only judges results that Python worked out."""

    def check(self, code, question, **script):
        with FakeOllama(script=script) as fake:
            entries = []
            answer = C.check_program(fake.client, PROMPTS, SCHEMAS, dict(id="Q1", text=question, about=""), dict(goal=question, hard_cases=[]), code,
                                     False, set(), lambda stage: entries.append, lambda c: None)
            self.requests = [r["messages"][1]["content"] for r in fake.chats()]
            return answer

    def test_a_known_answer_needs_no_model(self):
        self.assertEqual(self.check(EVEN, "Check whether a number is even or odd."), ([], False))
        self.assertEqual(self.requests, [])

    def test_a_right_program(self):
        self.assertEqual(self.check('a = 6\nprint("Square:", a * a)', "Display the square of a number."), ([], False))
        self.assertIn("displays: Square: 36", self.requests[0])

    AREA = 'w = 5\nh = 3\nprint("Area:", w + h)'

    @staticmethod
    def report(wrote, correct):
        def answer(value, user):
            return dict(rows=[dict(r, right=False, wanted="15") for r in value["rows"]], mistakes=[dict(wrote=wrote, correct=correct, why="You add the sides.")])
        return answer

    def test_a_correction_must_win_the_blind_choice(self):
        line, fixed = 'print("Area:", w + h)', 'print("Area:", w * h)'
        state = {}

        def judge(value, user):
            if "w * h" in user:
                return value  # the corrected program is right
            return self.report(line, fixed)(value, user)

        def choose(value, user):
            self.assertNotIn("student", user.lower())
            a, b = (user.split(f"{x} displays: ")[1].split("\n")[0] for x in "AB")
            given = user.split("input: ")[1].split("\n")[0]
            w, h = (int(p.split("=")[1]) for p in given.split(","))
            state[given] = True
            return dict(wanted=str(w * h), a_right=a == f"Area: {w * h}", b_right=b == f"Area: {w * h}")
        found, unclear = self.check(self.AREA, "Display the area of a rectangle.", output_test=judge, output_choice=choose)
        self.assertEqual([(m["wrote"], m["correct"], m["real"]) for m in found], [(line, fixed, True)])
        self.assertFalse(unclear)
        self.assertEqual(len(state), 2)  # two inputs, once as A and once as B

        def both(value, user):
            return dict(wanted="15", a_right=True, b_right=True)
        found, _ = self.check(self.AREA, "Display the area of a rectangle.", output_test=self.report(line, fixed), output_choice=both)
        self.assertEqual([m["real"] for m in found], [False])  # so the student does not see it

    def test_a_correction_without_effect_goes_back_to_the_model(self):
        self.check('a = 6\nprint("Square:", a * a)', "Display the square of a number.", output_test=self.report('print("Square:", a * a)', 'print("Square:", a ** 2)'))
        self.assertGreater(len(self.requests), 1)

    def test_a_program_that_python_cannot_follow_goes_to_the_other_tests(self):
        with self.assertRaises(C.Unfollowed):
            self.check("import pandas as pd\nprint(pd.DataFrame())", "Display a table.")


class Report(unittest.TestCase):
    def setUp(self):
        self.match = dict(match="different", manual_task="a registration form", work_task="a menu page")

    def test_another_task_is_said_at_the_top(self):
        found = F.reasons([], [], True, match=self.match)
        self.assertIn("different tasks", found[0])
        self.assertIn("a registration form", found[0])
        self.assertIn("may be too high", found[0])
        self.assertIn("Ask your faculty", F.student_view([], [], "Try it.", (), self.match)["overall_summary"])
        self.assertEqual(F.reasons([], [], True, match=dict(self.match, match="same")), [])

    def test_two_answers_are_needed_for_another_task(self):
        class Work:
            units, type, text = [1], "source_files", "menu"
        reading = dict(page_count=1, sections=[dict(pages=[1], text="menu page")])

        def run(*answers):
            left = list(answers)
            with FakeOllama(script=dict(manual_match=lambda value, user: dict(self.match, match=left.pop(0)))) as fake:
                return F.manual_match(fake.client, PROMPTS["manual_match"], SCHEMAS["manual_match_schema"], ["form"], Work, reading,
                                      lambda e: None, lambda c: None)["match"]
        self.assertEqual([run("different", "different"), run("different", "same"), run("same")], ["different", "same", "same"])

    def test_short_forms_and_names_are_not_spelling_mistakes(self):
        def m(a, b):
            return dict(kind="spelling", wrote=a, correct=b)
        for a, b in (("Roll no: 5", "Roll number: 5"), ('print("yr", y)', 'print("year", y)'), ("roll-no", "roll no"), ("num: 5", "number: 5"),
                     ('perimter = 5', 'perimeter = 5')):
            self.assertTrue(F.only_form(m(a, b)), a)
        for a, b in (("enter a yr", "enter a year"), ("name nd marks", "name and marks"), ("convert btw types", "convert between types")):
            self.assertTrue(F.only_form(m(a, b)), a)
        self.assertFalse(F.only_form(m("the rsult nd marks", "the result and marks")))
        for a, b in (('print("bigest")', 'print("biggest")'), ("a odd number", "an odd number"), ('print("Perimter:", p)', 'print("Perimeter:", p)')):
            self.assertFalse(F.only_form(m(a, b)), a)

    def test_what_the_student_sees_of_doubtful_and_repeated_findings(self):
        def m(kind, wrote, correct, **more):
            return dict(dict(kind=kind, place="record", page=1, cell_index=None, file=None, wrote=wrote, correct=correct, why="x", question="Q1", ocr_doubt=False), **more)

        class Work:
            texts, sources, outputs, units = {"a.py": "area = length * breadth\nn = input()"}, {}, {}, []

        class Evidence:
            def of(self, m, pages):
                return True
        sources, q = F.Sources(Work, dict(sections=[dict(pages=[1], text="x")])), dict(record_pages=[1])
        case = m("code", "area = length * breadth", "area = length * Breadth", rule="name")
        self.assertIs(F.seen(case, q, sources, Evidence()), False)  # capitals look the same on paper, whatever the upload has
        self.assertIs(F.seen(m("code", "n = input()", "n = int(input())", rule="text"), q, sources, None), True)  # the upload has the same line
        self.assertIsNone(F.seen(m("code", "p = a * (l + b)", "p = 2 * (l + b)", rule="output"), q, sources, Evidence()))
        self.assertIsNone(F.seen(m("code", "n = = 2 5", "n = 25", rule="broken"), q, sources, Evidence()))
        words = [m("spelling", w, c, seen=True) for w, c in (("the rsult", "the result"), ("rsult nd marks", "result and marks"), ("a yr", "a year"))]
        row = dict(question="Q1", title="t", did="d", status="Done", record_pages=[1], record_test_cases=0, cells=[], files=[], mistakes=words)
        rows, found = F.split(dict(record=[row], upload=[], held=[], unclear=[], match=None), [dict(id="Q1", number="1")], Work, dict(sections=[]))
        self.assertEqual([f["wrote"] for f in found], ["the rsult"])

    @unittest.skipUnless(F.english(), "needs the word list")
    def test_names_and_other_languages_are_no_spelling_mistakes(self):
        def m(a, b):
            return dict(kind="spelling", wrote=a, correct=b)
        for a, b in (("Kemo sabay", "Kemi sabay"), ("zolati", "zelati"), ("the and", "the"), ("the colour is", "the color is"), ("organise it", "organize it"),
                     ("Arithmetic Operation", "Arithmetic operations")):
            self.assertTrue(F.not_english(m(a, b)), a)
        for a, b in (("bigest", "biggest"), ("nagative", "negative"), ("at odd plases", "at odd places"), ("a odd number", "an odd number"),
                     ("studant", "student"), ("lap top", "laptop")):
            self.assertFalse(F.not_english(m(a, b)), a)


class References(unittest.TestCase):
    def test_an_inconsistency_stands_for_the_evidence_at_its_place(self):
        def cell(n):
            return dict(source="notebook_cell", cell_index=n, line_start=n)
        view = dict(evidence=[dict(id="E1", location=cell(3)), dict(id="E2", location=cell(4))],
                    inconsistencies=[dict(id="I1", locations=[cell(4)]), dict(id="I2", locations=[cell(9)])], concepts_understood=[],
                    concepts_needing_practice=[dict(evidence_refs=["E1", "I1", "I2", "E9"])], experiments=[dict(evidence_refs=["I1"])])
        evidence_of_inconsistencies(dict(faculty_view=view))
        self.assertEqual(view["concepts_needing_practice"][0]["evidence_refs"], ["E1", "E2", "E9"])  # E9 does not exist and still fails
        self.assertEqual(view["experiments"][0]["evidence_refs"], ["I1"])  # the reasons for marks are never changed here
        evidence_of_inconsistencies(None)


    def test_without_saved_outputs_the_results_are_in_the_record(self):
        class Upload:
            has_output = False
        view = dict(experiments=[dict(results=dict(source=s, note="All cells ran.")) for s in ("saved_output", "none")])
        source_of_results(dict(faculty_view=view), Upload)
        self.assertEqual([x["results"]["source"] for x in view["experiments"]], ["reported_only", "none"])
        self.assertIn("no saved output", view["experiments"][0]["results"]["note"])
        Upload.has_output, view["experiments"][0]["results"]["source"] = True, "saved_output"
        source_of_results(dict(faculty_view=view), Upload)
        self.assertEqual(view["experiments"][0]["results"]["source"], "saved_output")
        source_of_results(None, Upload)

    def test_the_section_follows_from_the_page(self):
        reading = dict(sections=[dict(section_id="R1", pages=[1]), dict(section_id="R2", pages=[2])])
        places = [dict(source="report", page=p, report_section_id=s) for p, s in ((1, "R5"), (2, "R2"), (9, "R1"))]
        cell = dict(source="notebook_cell", cell_index=1)
        sections_of_pages(dict(faculty_view=dict(evidence=[dict(location=x) for x in (*places, cell)])), reading)
        self.assertEqual([p["report_section_id"] for p in places], ["R1", "R2", "R1"])  # page 9 does not exist and still fails
        self.assertEqual(cell, dict(source="notebook_cell", cell_index=1))
        sections_of_pages([1], reading)


class OtherTask(unittest.TestCase):
    def test_work_for_another_task_gets_a_report_that_says_so(self):
        long = dict(match="different", manual_task="registration form " * 11, work_task="canteen menu page " * 11)
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            planted.build(base, ["RECORD"], KIT / "prompts")
            with FakeOllama(script=dict(manual_match=lambda value, user: long)) as fake:
                state = Batch("W01", KIT / "prompts", base, fake.client, lambda *a, **k: None, today="2026-12-29").one("RECORD")
                marks = [c for c in fake.chats() if "<question_checks>" in json.dumps(c)][-1]
            self.assertIsNone(state.get("reason"))
            self.assertIn("The student's task was: canteen menu page", json.dumps(marks))
            self.assertNotIn("registration form registration form", json.dumps(marks))  # the marks are not measured with the wrong manual
            folder = base / "work/v2.2/W01/RECORD"
            result = json.loads((folder / "evaluation.json").read_text())
            self.assertEqual(result["student_view"]["mistakes"], [])  # nothing is tested against the wrong manual
            self.assertIn("Ask your faculty which task you must do.", (folder / "student.html").read_text())
            self.assertIn("different tasks", state["evaluation.json"]["reasons"][0])


class Scripts(unittest.TestCase):
    @unittest.skipUnless(Path(web_check.NODE).exists(), "needs node")
    def test_a_script_is_read_and_never_run(self):
        self.assertEqual(web_check.script_error("function a( {\n  return 1;\n}")[0], 2)
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "ran"
            self.assertIsNone(web_check.script_error(f"require('fs').writeFileSync({str(target)!r}, 'x')"))
            self.assertFalse(target.exists())
        self.assertIsNone(web_check.script_error("import a from 'b';"))

        class Work:
            texts = {"page.js": "let a = 1;\nlet a = ;", "good.js": "let b = 2;", "x.css": "a {"}
        self.assertEqual([n[:43] for n in web_check.script_notes(Work)], ["page.js: a browser cannot read line 2 (Iden"])


class WholeRun(unittest.TestCase):
    def test_both_reports_and_nothing_is_read_twice(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            planted.build(base, ["RECORD", "CLEAN"], KIT / "prompts")
            with FakeOllama() as fake:
                batch = Batch("W01", KIT / "prompts", base, fake.client, lambda *a, **k: None, today="2026-12-29")
                states = {n: batch.one(n) for n in ("RECORD", "CLEAN")}
                before = len(fake.chats())
                batch.one("RECORD")
                self.assertEqual(len(fake.chats()), before)
            self.assertEqual([s.get("reason") for s in states.values()], [None, None])
            folder = base / "work/v2.2/W01/RECORD"
            result = json.loads((folder / "evaluation.json").read_text())
            student, faculty = (folder / "student.html").read_text(), (folder / "faculty.html").read_text()
            shown = [m["wrote"].strip() for m in result["student_view"]["mistakes"]]
            # Python proves these, although this fake model finds nothing.
            for line in ('print("Volume =", v "Surface =", s)', "text = str(count)  # float to string", 'full = full + " " + last', 'n = input("Number: ")',
                         "elif m >= 75 and m <= 89:", "if k % 2 == 0"):
                self.assertIn(line, shown)
            self.assertTrue("n = input(" in student and "Evaluator V2.2" in faculty)
            clean = json.loads((base / "work/v2.2/W01/CLEAN/evaluation.json").read_text())
            self.assertEqual(clean["student_view"]["mistakes"], [])
            self.assertTrue(all("first_reading" in s for s in json.loads((folder / "reading.json").read_text())["sections"]))


if __name__ == "__main__":
    unittest.main()
