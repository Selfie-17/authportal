"""The faculty comparison table. It must never call an unclear or missing output a match."""
import json
import unittest

from pipeline.compare import CHECK, SAME, SKIPPED, compare
from pipeline.reports import faculty_report
from pipeline.submission import Submission
from tests.fake_ollama import FakeOllama
from tests.test_evaluation import Week, parsed

AVERAGE = "def average(marks):\n    return sum(marks) / len(marks)\n\nprint(average([75, 79]))"


def cell(source, *outputs, kind="code"):
    return dict(cell_type=kind, metadata={}, execution_count=1, source=source, outputs=list(outputs))


def stream(text):
    return dict(output_type="stream", name="stdout", text=text)


def result(cells, *pages, files=()):
    submission = Submission()
    if cells:
        submission.add_notebook("w.ipynb", dict(cells=cells), False)
    for name, text in files:
        submission.add_file(name, text)
    return compare(submission, dict(sections=[dict(pages=[i], text=t) for i, t in enumerate(pages, 1)]))


def one(source, output, *pages):
    row, = result([cell(source, stream(output))], *pages)["rows"]
    return row


class Compare(unittest.TestCase):
    def test_the_mismatches_the_model_missed_are_found(self):
        row = one(AVERAGE, "77.0\n", "Algorithm for average: start at 0", "Output:\nAverage = 79")
        self.assertEqual((row["status"], row["reason"]), (CHECK, "77 not found in the record line"))
        self.assertEqual(row["record"], [dict(page=2, text="Average = 79")])
        vowels = "def count_vowels(t):\n    return 5\nprint(count_vowels('education'))"
        self.assertEqual(one(vowels, "5", "Question 6: count vowels. Output of the program: 8.")["status"], CHECK)
        fibonacci = "def fibonacci(n):\n    return 55\nprint(fibonacci(10))"
        row = one(fibonacci, "55", "Final page. Output of the program fibonacci(10): 89. Conclusion: good.")
        self.assertEqual((row["status"], row["record"][0]["page"]), (CHECK, 1))

    def test_same_values(self):
        for output, page in (("77.0", "Average = 77"), ("77.0", "Output of average: 77.0"), ("77.0", "Output:\nThe average is: 77.00"),
                             ("77.0", "Output:<table><tr><td>Average = 77.0</td></tr></table>"), ("77.0", "$Average = 77.0$")):
            self.assertEqual(one(AVERAGE, output, page)["status"], SAME, page)
        self.assertEqual(one("marks = [3, 1]\nprint(marks)", "[3, 1]", "Marks: 3, 1")["status"], SAME)
        primes = "def is_prime(n):\n    return n == 2\nfor n in [2, 9]:\n    print(n, is_prime(n))"
        self.assertEqual(one(primes, "2 True\n9 False", "Output:\nPrime check: 2 True\n9 False")["status"], SAME)
        self.assertEqual(one(primes, "2 True\n9 False", "Output:\nPrime check: 2 True\n9 True")["status"], CHECK)

    def test_an_unclear_record_is_never_the_same(self):
        for page in ("", "   ", "No results were written.", "Average", "Average =", "Average:   ", "Output:\n\n", "Output:",
                     "Average = total / n", "77.0", "The page has 77.0 on it", "Output: 77.0", "Largest = 77.0",
                     "Aim: print the average, result 77.0", "Step 77: average = 79", "Question 77: average. Output: 79",
                     "average(77) = 79", "Average = 77.0 or 79", "Average = -77.0", "Average = 177.0", "Average = 77.05",
                     "Average = 77.0\nAverage = 79", "Average = 7 7", "Average = 79 (not 77.0)"):
            with self.subTest(page):
                row = one(AVERAGE.replace("75, 79", "74, 80"), "77.0", page)
                self.assertEqual(row["status"], CHECK)
                self.assertTrue(row["reason"])
        self.assertEqual(one(AVERAGE, "77.0")["status"], CHECK)  # no record text at all
        order = "def sort_list(v):\n    return v\nprint(sort_list([1, 2, 3]))"
        self.assertIn("different order", one(order, "[1, 2, 3]", "Sort list output: 3, 2, 1")["reason"])
        upper = "def make_upper(t):\n    return t\nprint(make_upper('a'))"
        self.assertEqual(one(upper, "HELLO", "Upper = hello")["status"], CHECK)

    def test_another_number_from_the_program_is_not_accepted_as_well(self):
        """The input 79 is in the code. The line still shows two different results."""
        self.assertEqual(one(AVERAGE, "77.0", "Average = 79, 77.0")["status"], CHECK)

    def test_nothing_to_compare_says_not_compared(self):
        picture = dict(output_type="display_data", data={"image/png": "AAAA", "text/plain": "<Figure size 640x480 with 1 Axes>"})
        for outputs, reason in (([], "no saved output"), ([stream("  \n ")], "no saved output"),
                                ([picture], "the saved output is a picture"),
                                ([stream("*\n**\n***")], "the output has no words or numbers")):
            with self.subTest(reason):
                row, = result([cell(AVERAGE, *outputs)], "Average = 77.0\nOutput: 640 480 Figure size")["rows"]
                self.assertEqual((row["status"], row["reason"]), (SKIPPED, reason))
        rows = result([], "Output: Hello", files=[("a.py", "print('Hello')"), ("src/M.java", "class M {}"), ("i.html", "<p>Hello</p>"),
                                                  ("s.css", "p {}"), ("Makefile", "all:")])["rows"]
        self.assertEqual({r["status"] for r in rows}, {SKIPPED})
        self.assertEqual([r["reason"] for r in rows][:3], [f"no saved output in a {s} file" for s in (".py", ".java", ".html")])

    def test_errors_and_symbols_need_a_check(self):
        error = dict(output_type="error", ename="ZeroDivisionError", evalue="division by zero", traceback=[])
        row, = result([cell(AVERAGE, stream("77.0"), error)], "Average = 77.0")["rows"]
        self.assertEqual((row["status"], row["reason"]), (CHECK, "the saved output is an error message"))
        self.assertIn("symbols", one(AVERAGE, "***\n77.0", "Average = 77.0")["reason"])

    def test_long_text_says_what_is_not_shown(self):
        row = one("def total(v):\n    return v\nprint(total(1))", "\n".join(f"{i}" for i in range(500)), "Total = 5")
        self.assertEqual((len(row["saved"]), row["more"], row["status"]), (12, 488, CHECK))
        self.assertIn("and 493 more", row["reason"])
        data = result([cell("x = 1")], "\n".join(f"Output: {i}" for i in range(40)))
        self.assertEqual((len(data["left"]), data["left_more"]), (15, 25))
        self.assertIn("more characters", one(AVERAGE, "77.0", "Average = 79 " + "word " * 200)["record"][0]["text"])

    def test_algorithm_steps_are_not_listed_as_output(self):
        page = "Algorithm:\nAdd every item to s. Return s.\n\nOutput:\nother = 5\n\nThe program prints 6."
        self.assertEqual([r["text"] for r in result([cell("x = 1")], page)["left"]], ["other = 5", "The program prints 6."])
        self.assertEqual(one(AVERAGE, "77.0", "Algorithm:\nAverage = 79\n\nAverage = 77.0")["status"], CHECK)

    def test_markdown_and_empty_cells_are_not_programs(self):
        self.assertEqual(result([cell("# Title", kind="markdown"), cell("  ")], "Output: 5")["rows"], [])

    def test_odd_input_does_not_stop_a_report(self):
        for source in ("print(", "print(((a))", "def (", "'''", "%%html\n<b>", "x"):
            for output in ("nan inf 1e999 -", "\u0b95 5", "(" * 300):
                self.assertIn(one(source, output, "x = " + "(" * 300 + "5")["status"], (CHECK, SKIPPED, SAME))


class Table(Week):
    def notebook(self, *cells):
        return {"w.ipynb": json.dumps(dict(cells=list(cells), metadata={}, nbformat=4, nbformat_minor=5))}

    def test_faculty_only_and_marks_do_not_change(self):
        self.student("DEMO01", pages=("Average = 79 UNIQUE-LINE",),
                     code=self.notebook(cell("# T", kind="markdown"), cell(AVERAGE, stream("77.0"))))

        def cite_the_notebook(answer):
            x = answer["faculty_view"]["experiments"][0]
            x["code_locations"] = [dict(source="notebook_cell", cell_index=2)]
            for e in answer["faculty_view"]["evidence"]:
                if e["location"]["source"] == "code_file":
                    e["location"] = dict(source="notebook_cell", cell_index=2)
            return answer
        with FakeOllama(script={"evaluator": [cite_the_notebook]}) as fake:
            self.assertEqual(self.run_batch(fake), {"DEMO01": "evaluated"})
            self.assertFalse(any("not found in the record line" in m["content"] for r in fake.chats() for m in r["messages"]))
        folder = self.out / "DEMO01"
        faculty = " ".join(" ".join(parsed(folder / "faculty.html").words).split())
        self.assertIn("77 not found in the record line", faculty)
        self.assertIn("No mark uses this table", faculty)
        student = (folder / "student.html").read_text()
        for text in ("UNIQUE-LINE", "Saved output and record", "not found in the record"):
            self.assertNotIn(text, student)
        for name in ("evaluation.json", "state.json"):
            self.assertNotIn("not found in the record", (folder / name).read_text())
        self.assertEqual(self.load("DEMO01", "evaluation.json")["marks_summary"]["average_total"], 54)
        self.assertEqual(self.rows()["DEMO01"]["check_needed"], "")

    def test_files_without_saved_output_and_no_upload(self):
        self.student("DEMO01", pages=("Output: Hello",), code={"main.c": "int main(void) {\n  return 0;\n}\n", "a.py": "print('Hello')"})
        self.student("DEMO02", pages=("Output: Hello",), code={})
        with FakeOllama() as fake:
            self.run_batch(fake)
        page = (self.out / "DEMO01/faculty.html").read_text()
        self.assertIn("0 same values &middot; 0 check &middot; 2 not compared", page)
        self.assertIn("no saved output in a .py file", page)
        self.assertIn("not compared: no program was uploaded", (self.out / "DEMO02/faculty.html").read_text())

    def test_student_text_is_escaped(self):
        self.student("DEMO01")
        with FakeOllama() as fake:
            self.run_batch(fake)
        table = result([cell(AVERAGE, stream("<script>alert(1)</script> 5"))], "Average = 6 &lt;img src=x&gt;\nOutput: &lt;script&gt; 3")
        meta = dict(student_id="D", lab="L", week="W", date="d")
        page = faculty_report(self.load("DEMO01", "evaluation.json"), meta, [], [], comparison=table)
        self.assertNotIn("<script", page)
        self.assertNotIn("<img", page)
        self.assertIn("&lt;script&gt;alert(1)", page)


if __name__ == "__main__":
    unittest.main()
