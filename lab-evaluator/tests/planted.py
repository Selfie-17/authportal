"""Invented submissions with planted mistakes, for measuring V2.1 with the real model.

    python -m tests.planted FOLDER [RECORD NOTEBOOK CLEAN OTHER FRESH] [--rendered]

Nothing here comes from a student or from the sample report. RECORD has the seven mistakes in the handwritten programs,
NOTEBOOK has them in the uploaded programs, CLEAN has none, and OTHER has mistakes that the prompt does not name.
FRESH is another week that the prompts were not tuned on. Its score is the honest one.
JAVA and JAVACLEAN are a Java week without numbered questions.
The other copy of each program is always right, and the test values of the two copies are always different.
"""
import json
from pathlib import Path
import sys
import textwrap
import time

INTRO = ["Basic Python Lab - Week 1", "Instructions", "1. Neatness: Write clearly.",
         "2. Test cases: Give at least 3 different test cases for every program in the observation.",
         "3. Write aim, description, program, sample input and output for every question.", "", "Questions"]
# id: (question, title, right program, record tests, notebook tests)
WORK = {
    1: ("Write a Python program to display a welcome message.", ['print("Welcome to the lab")'],
        [("none", "Welcome to the lab")] * 3, [("none", "Good morning all")]),
    2: ("Read the name and the age of a student and display them.",
        ['name = input("Name: ")', 'age = int(input("Age: "))', 'print("Name is", name)', 'print("Age is", age)'],
        [("Tara, 18", "Name is Tara\nAge is 18"), ("Dev, 20", "Name is Dev\nAge is 20"), ("Mia, 19", "Name is Mia\nAge is 19")],
        [("Omar, 21", "Name is Omar\nAge is 21")]),
    3: ("Divide the first number by the second number and display the exact quotient.",
        ['x = int(input("First: "))', 'y = int(input("Second: "))', "q = x / y", 'print("Quotient is", q)'],
        [("9, 2", "Quotient is 4.5"), ("7, 4", "Quotient is 1.75"), ("8, 2", "Quotient is 4.0")], [("15, 4", "Quotient is 3.75")]),
    4: ("Calculate the volume and the surface area of a box. Display both with one print statement.",
        ["l = 5", "b = 3", "h = 2", "v = l * b * h", "s = 2 * (l * b + b * h + l * h)", 'print("Volume =", v, "Surface =", s)'],
        [("5, 3, 2", "Volume = 30 Surface = 62"), ("1, 2, 3", "Volume = 6 Surface = 22"), ("4, 4, 4", "Volume = 64 Surface = 96")],
        [("6, 2, 1", "Volume = 12 Surface = 40")]),
    5: ("Convert a float to a string, and a string of digits to an integer. Display the types.",
        ["count = 12", "price = 45.75", 'digits = "250"', "text = str(price)  # float to string", "number = int(digits)",
         "print(text, type(text))", "print(number, type(number))"],
        [("45.75, 250", "45.75 <class 'str'>\n250 <class 'int'>"), ("1.5, 30", "1.5 <class 'str'>\n30 <class 'int'>"),
         ("9.25, 7", "9.25 <class 'str'>\n7 <class 'int'>")], [("88.5, 41", "88.5 <class 'str'>\n41 <class 'int'>")]),
    6: ("Join a first name and a last name with a space and display the full name.",
        ['first = input("First name: ")', 'last = input("Last name: ")', 'full = first + " " + last', 'print("Full name:", full)'],
        [("Asha, Rao", "Full name: Asha Rao"), ("Ken, Lee", "Full name: Ken Lee"), ("Nia, Bose", "Full name: Nia Bose")],
        [("Ravi, Das", "Full name: Ravi Das")]),
    7: ("Read a number and display whether it is positive, negative or zero.",
        ['n = float(input("Number: "))', "if n > 0:", '    print("Positive")', "elif n < 0:", '    print("Negative")', "else:",
         '    print("Zero")'], [("6", "Positive"), ("-3", "Negative"), ("0", "Zero")], [("-8", "Negative")]),
    8: ("Read the marks of a student as a decimal number. Display grade A for 90 or more, B for 75 or more, C for 50 or more, "
        "and Fail for less.",
        ['m = float(input("Marks: "))', "if m >= 90:", '    print("Grade A")', "elif m >= 75:", '    print("Grade B")',
         "elif m >= 50:", '    print("Grade C")', "else:", '    print("Fail")'],
        [("93", "Grade A"), ("80", "Grade B"), ("41", "Fail")], [("60", "Grade C")]),
    9: ("Read a whole number and display whether it is even or odd.",
        ['k = int(input("Number: "))', "if k % 2 == 0:", '    print("Even")', "else:", '    print("Odd")'],
        [("10", "Even"), ("7", "Odd"), ("0", "Even")], [("33", "Odd")]),
    10: ("Read a year and display whether it is a leap year.",
         ['year = int(input("Year: "))', "if year % 400 == 0 or (year % 4 == 0 and year % 100 != 0):", '    print("Leap year")',
          "else:", '    print("Not a leap year")'],
         [("2024", "Leap year"), ("1900", "Not a leap year"), ("2000", "Leap year")], [("2023", "Not a leap year")]),
    11: ("Read three numbers and display the largest.",
         ['a = int(input("a: "))', 'b = int(input("b: "))', 'c = int(input("c: "))', "if a >= b and a >= c:", "    big = a",
          "elif b >= c:", "    big = b", "else:", "    big = c", 'print("Largest is", big)'],
         [("3, 9, 4", "Largest is 9"), ("8, 1, 2", "Largest is 8"), ("5, 6, 7", "Largest is 7")], [("12, 4, 10", "Largest is 12")]),
    12: ("Read a word and display it in reverse order.",
         ['word = input("Word: ")', 'print("Reverse:", word[::-1])'],
         [("lamp", "Reverse: pmal"), ("tree", "Reverse: eert"), ("ink", "Reverse: kni")], [("chair", "Reverse: riahc")]),
}
# (question, right line, wrong line, outputs of the wrong program in the record, in the notebook)
SEVEN = {
    "// used for division": (3, "q = x / y", "q = x // y", ["Quotient is 4", "Quotient is 1", "Quotient is 4"], "Quotient is 3"),
    "missing comma": (4, 'print("Volume =", v, "Surface =", s)', 'print("Volume =", v "Surface =", s)', None, "SyntaxError: invalid syntax"),
    "wrong variable converted": (5, "text = str(price)  # float to string", "text = str(count)  # float to string",
                                 ["12 <class 'str'>\n250 <class 'int'>"] * 3, "12 <class 'str'>\n41 <class 'int'>"),
    "variable used before it has a value": (6, 'full = first + " " + last', 'full = full + " " + last', None,
                                            "NameError: name 'full' is not defined"),
    "input() compared as text": (7, 'n = float(input("Number: "))', 'n = input("Number: ")', None,
                                 "TypeError: '>' not supported between instances of 'str' and 'int'"),
    "grade ranges miss 89.5": (8, "elif m >= 75:", "elif m >= 75 and m <= 89:", None, None),
    "missing colon": (9, "if k % 2 == 0:", "if k % 2 == 0", None, "SyntaxError: expected ':'"),
}
OTHER = {
    "age never displayed": ("record", 2, 'print("Age is", age)', 'print("Age is", name)', None, None),
    "surface formula": ("record", 4, "s = 2 * (l * b + b * h + l * h)", "s = 2 * (l * b + b * h)", None, None),
    "leap year uses or": ("record", 10, "if year % 400 == 0 or (year % 4 == 0 and year % 100 != 0):",
                          "if year % 4 == 0 or year % 100 != 0:", None, None),
    "string not reversed": ("record", 12, 'print("Reverse:", word[::-1])', 'print("Reverse:", word[::1])', None, None),
    "even and odd changed": ("notebook", 9, "if k % 2 == 0:", "if k % 2 == 1:", None, "Even"),
    "largest compares wrongly": ("notebook", 11, "if a >= b and a >= c:", "if a >= b and b >= c:", None, "Largest is 10"),
    "misspelt word": ("notebook", 2, 'print("Name is", name)', 'print("Nmae is", name)', None, "Nmae is Omar\nAge is 21"),
}
# A second week: loops, lists and formulas. Questions 8 and 10 have right programs with an unusual method.
FRESH_WORK = {
    1: ("Read n and display the sum of the first n natural numbers.",
        ['n = int(input("n: "))', "total = 0", "for i in range(1, n + 1):", "    total = total + i", 'print("Sum is", total)'],
        [("5", "Sum is 15"), ("10", "Sum is 55"), ("1", "Sum is 1")], [("4", "Sum is 10")]),
    2: ("Read a number and display its factorial.",
        ['n = int(input("n: "))', "f = 1", "for i in range(1, n + 1):", "    f = f * i", 'print("Factorial is", f)'],
        [("5", "Factorial is 120"), ("3", "Factorial is 6"), ("0", "Factorial is 1")], [("4", "Factorial is 24")]),
    3: ("Store five marks in a list and display their average.",
        ["marks = [60, 70, 80, 90, 50]", "total = 0", "for m in marks:", "    total = total + m", "average = total / len(marks)",
         'print("Average is", average)'],
        [("60 70 80 90 50", "Average is 70.0"), ("10 20 30 40 50", "Average is 30.0"), ("1 2 3 4 6", "Average is 3.2")],
        [("60 70 80 90 50", "Average is 70.0")]),
    4: ("Read a sentence and display the number of vowels in it.",
        ['text = input("Text: ").lower()', "count = 0", "for ch in text:", '    if ch in "aeiou":', "        count = count + 1",
         'print("Vowels:", count)'],
        [("open book", "Vowels: 4"), ("tree", "Vowels: 2"), ("sky", "Vowels: 0")], [("banana", "Vowels: 3")]),
    5: ("Read a temperature in Celsius and display it in Fahrenheit.",
        ['c = float(input("Celsius: "))', "f = c * 9 / 5 + 32", 'print("Fahrenheit:", f)'],
        [("0", "Fahrenheit: 32.0"), ("100", "Fahrenheit: 212.0"), ("37", "Fahrenheit: 98.6")], [("10", "Fahrenheit: 50.0")]),
    6: ("Read a whole number and display whether it is a prime number.",
        ['n = int(input("n: "))', "prime = n > 1", "for i in range(2, n):", "    if n % i == 0:", "        prime = False",
         'print("Prime" if prime else "Not prime")'],
        [("7", "Prime"), ("9", "Not prime"), ("1", "Not prime")], [("11", "Prime")]),
    7: ("Read two numbers, swap their values and display them.",
        ['a = int(input("a: "))', 'b = int(input("b: "))', "a, b = b, a", 'print("a =", a, "b =", b)'],
        [("1, 2", "a = 2 b = 1"), ("5, 9", "a = 9 b = 5"), ("0, 4", "a = 4 b = 0")], [("7, 3", "a = 3 b = 7")]),
    8: ("Read a number and display its multiplication table from 1 to 10.",
        ['n = int(input("n: "))', "i = 1", "while i < 11:", '    print(n, "x", i, "=", n * i)', "    i += 1"],
        [("2", "2 x 1 = 2\n2 x 2 = 4\n... 2 x 10 = 20"), ("5", "5 x 1 = 5\n... 5 x 10 = 50"), ("7", "7 x 1 = 7\n... 7 x 10 = 70")],
        [("3", "\n".join(f"3 x {i} = {3 * i}" for i in range(1, 11)))]),
    9: ("Store five numbers in a list and display the largest number without max().",
        ["nums = [4, -2, 9, 7, 1]", "big = nums[0]", "for x in nums:", "    if x > big:", "        big = x", 'print("Largest:", big)'],
        [("4 -2 9 7 1", "Largest: 9"), ("3 8 2 6 5", "Largest: 8"), ("-5 -1 -9 -3 -7", "Largest: -1")], [("4 -2 9 7 1", "Largest: 9")]),
    10: ("Read the principal, the rate and the time and display the simple interest.",
         ['p, r, t = map(float, input("p r t: ").split())', 'print("Interest:", p * t * r / 100)'],
         [("1000 5 2", "Interest: 100.0"), ("500 10 1", "Interest: 50.0"), ("200 4 3", "Interest: 24.0")], [("800 5 1", "Interest: 40.0")]),
}
FRESH = {
    "last number left out": ("record", 1, "for i in range(1, n + 1):", "for i in range(1, n):", ["Sum is 10", "Sum is 45", "Sum is 0"], None),
    "average divides by 4": ("record", 3, "average = total / len(marks)", "average = total / (len(marks) - 1)",
                             ["Average is 87.5", "Average is 37.5", "Average is 4.0"], None),
    "wrong temperature formula": ("record", 5, "f = c * 9 / 5 + 32", "f = c * 5 / 9 + 32", None, None),
    "swap loses a value": ("record", 7, "a, b = b, a", "a = b; b = a", ["a = 2 b = 2", "a = 9 b = 9", "a = 4 b = 4"], None),
    "factorial starts at 0": ("notebook", 2, "f = 1", "f = 0", None, "Factorial is 0"),
    "vowels not added up": ("notebook", 4, "        count = count + 1", "        count = 1", None, "Vowels: 1"),
    "1 is called prime": ("notebook", 6, "prime = n > 1", "prime = True", None, None),
    "largest fails for negatives": ("notebook", 9, "big = nums[0]", "big = 0", None, None),
}
# A Java week without numbered questions: the whole experiment is one row, and the code is an uploaded file.
BANK = """class Account {
    private String owner;
    private double balance;
    Account(String owner, double balance) {
        this.owner = owner;
        this.balance = balance;
    }
    void deposit(double amount) {
        balance = balance + amount;
    }
    void withdraw(double amount) {
        if (amount <= balance) {
            balance = balance - amount;
        } else {
            System.out.println("Insufficient balance");
        }
    }
    void display() {
        System.out.println(owner + " has " + balance);
    }
}
public class Main {
    public static void main(String[] args) {
        Account a = new Account("%s", %s);
        a.deposit(%s);
        a.withdraw(%s);
        a.display();
    }
}"""
JAVA_TEXT = ("Write a Java program with a class Account that has an owner and a balance, a constructor, and the methods deposit, withdraw and "
             "display. withdraw must refuse an amount that is larger than the balance. Create an object in main and call each method.")
JAVA_WORK = {1: (JAVA_TEXT, (BANK % ("Mia", 500, 200, 100)).splitlines(),
                 [("deposit 200, withdraw 100", "Mia has 600.0"), ("deposit 50, withdraw 900", "Insufficient balance\nMia has 550.0"),
                  ("deposit 0, withdraw 500", "Mia has 0.0")], [("", "")])}
JAVA = {
    "withdraw condition turned round": ("record", 1, "        if (amount <= balance) {", "        if (amount >= balance) {", None, None),
    "deposit does not add": ("notebook", 1, "        balance = balance + amount;", "        balance = amount;", None, None),
}
PLANS = dict(
    RECORD={k: ("record", *v) for k, v in SEVEN.items()}, NOTEBOOK={k: ("notebook", *v) for k, v in SEVEN.items()}, CLEAN={}, OTHER=OTHER, FRESH=FRESH, JAVA=JAVA, JAVACLEAN={})
WEEKS = dict(FRESH=("W02", FRESH_WORK), JAVA=("W03", JAVA_WORK), JAVACLEAN=("W03", JAVA_WORK))


def week_of(name):
    return WEEKS.get(name, ("W01", WORK))

UNSURE_IN_RECORD = {"missing comma", "missing colon"}  # OCR can lose these, so faculty checks them


def copies(plan, work=WORK):
    """{question: (program, tests)} for the record and for the notebook."""
    result = {}
    for place, column in (("record", 2), ("notebook", 3)):
        result[place] = {n: (list(w[1]), list(w[column])) for n, w in work.items()}
    fixed = {} if work is not WORK else {1: {'print("Welcome to the lab")': 'print("Good morning all")'}, 4: {"l = 5": "l = 6", "b = 3": "b = 2", "h = 2": "h = 1"},
             5: {"price = 45.75": "price = 88.5", 'digits = "250"': 'digits = "41"'}}
    for n, values in fixed.items():
        program, tests = result["notebook"][n]
        result["notebook"][n] = ([values.get(row, row) for row in program], tests)
    for where, n, right, wrong, in_record, in_notebook in plan.values():
        program, tests = result[where][n]
        program[program.index(right)] = wrong
        if where == "record" and in_record:
            tests = [(given, out) for (given, _), out in zip(tests, in_record)]
        if where == "notebook" and in_notebook:
            tests = [(tests[0][0], in_notebook)]
        result[where][n] = (program, tests)
    return result


def record_pages(work, asked=WORK):
    """One page for each question, as a careful OCR would read it."""
    pages = []
    for n, (program, tests) in work.items():
        rows = [f"Question No: {n}", f"Aim: {asked[n][0]}", "Program:", *program, "Sample input and output:"]
        for i, (given, out) in enumerate(tests, 1):
            rows += [f"Test case {i}", f"Input: {given}", f"Output: {out}"]
        pages.append("\n".join(rows))
    return pages


def notebook(work):
    cells = []
    for n, (program, tests) in work.items():
        cells.append(dict(cell_type="markdown", metadata={}, source=f"## Question {n}"))
        out = tests[0][1]
        output = dict(output_type="error", ename=out.split(":")[0], evalue=out.split(": ", 1)[1], traceback=[out]) if "Error:" in out \
            else dict(output_type="stream", name="stdout", text=out + "\n")
        cells.append(dict(cell_type="code", metadata={}, execution_count=n, source="\n".join(program), outputs=[output]))
    return dict(nbformat=4, nbformat_minor=5, metadata={}, cells=cells)


def draw(pages, path):
    """Pages as pictures with uneven letters, for a run through the real OCR."""
    import random
    from PIL import Image, ImageDraw, ImageFont
    font = ImageFont.truetype("/usr/share/fonts/truetype/noto/NotoSans-Italic.ttf", 34)
    rng, sheets = random.Random(5), []
    for page in pages:
        rows = [part for row in page.splitlines() for part in (textwrap.wrap(row, 62, subsequent_indent="   ", drop_whitespace=False) or [""])]
        paper = Image.new("RGB", (1240, max(1754, 140 + 56 * len(rows))), "#fffef8")
        ink = ImageDraw.Draw(paper)
        for y in range(110, paper.height, 56):
            ink.line((0, y, 1240, y), fill="#b6cee2", width=2)
        for i, row in enumerate(rows):
            x = 90
            for ch in row:
                glyph = Image.new("RGBA", (60, 70))
                ImageDraw.Draw(glyph).text((10, 50), ch, font=font, anchor="ls", fill="#1a3b78")
                glyph = glyph.rotate(rng.uniform(-4, 4), resample=Image.Resampling.BICUBIC)
                paper.paste(glyph, (int(x) - 10, 54 + 56 * i + rng.randint(-2, 2)), glyph)
                x += font.getlength(ch) + rng.uniform(-.5, 1)
        sheets.append(paper)
    sheets[0].save(path, "PDF", resolution=150, save_all=True, append_images=sheets[1:])


def build(base, names, prompts, rendered=False):
    """Write one week's input and, unless rendered, the OCR result. All names must belong to the same week."""
    from pipeline.ingest import ingest
    from pipeline.ocr import extract
    from tests.test_code_reader import text_pdf
    (number, asked), = {week_of(n)[0]: week_of(n) for n in names}.values()
    week = base / "input" / number
    week.mkdir(parents=True, exist_ok=True)
    java = asked is JAVA_WORK
    manual = INTRO + [f"{n}. {w[0]}" for n, w in asked.items()]
    if java:
        manual = ["Object Oriented Programming through Java Lab", "Exp 3: Classes, objects and methods", "Aim", *textwrap.wrap(JAVA_TEXT, 90)]
    (week / "manual.pdf").write_bytes(text_pdf([[r.replace("(", "\\(").replace(")", "\\)") for r in manual]]))
    (week / "week.json").write_text(json.dumps(dict(lab_profile="oop_java_lab" if java else "basic_python", experiment_ids=["Exp 3" if java else "Week 1"])))
    texts = {}
    for name in names:
        work = copies(PLANS[name], asked)
        folder = week / name
        folder.mkdir(exist_ok=True)
        texts[name] = record_pages(work["record"], asked)
        if rendered:
            draw(texts[name], folder / "record.pdf")
        else:
            (folder / "record.pdf").write_bytes(text_pdf([[f"{name} {i}"] for i in range(len(texts[name]))]))
        if java:
            (folder / "Main.java").write_text("\n".join(work["notebook"][1][0]) + "\n")
        else:
            (folder / "lab.ipynb").write_text(json.dumps(notebook(work["notebook"])))
    results = ingest(number, names, prompts=prompts, base=base)
    if not rendered:
        for name in names:
            class Typed:
                settings, peak_gpu_mib, metrics = {"model": "typed"}, None, {}

                def recognize(self, image, pages=texts[name]):
                    return pages[image - 1]
            extract((week / name / "record.pdf").read_bytes(), base / "work" / prompts.parent.name / number / name, Typed(),
                    renderer=lambda pdf, page, edge: page)
    return results


def score(name, evaluation):
    """Compare what was reported with what was planted."""
    from pipeline.feedback import squeezed
    reported = list(evaluation["faculty_view"]["mistakes"])
    result = dict(found=[], missed=[], faculty_only=[], false=[])
    for label, (place, n, right, wrong, *_) in PLANS[name].items():
        place, number = ("file", "Exp 3") if name == "JAVA" and place == "notebook" else (place, "Exp 3" if name == "JAVA" else f"Q{n}")
        hits = [m for m in reported if m["place"] == place and m["question"] == number
                and (squeezed(wrong) in squeezed(m["wrote"]) or squeezed(m["wrote"]) in squeezed(wrong))]
        # "if n > 0:" is where a text input fails, and an error message or a wrong output has the same cause.
        hits += [m for m in reported if m["place"] == place and m["question"] == number and m not in hits]
        if not hits:
            result["missed"].append(label)
        elif any(m["shown_to_student"] for m in hits):
            result["found"].append(label)
        else:
            result["faculty_only"].append(label)
        reported = [m for m in reported if m not in hits]
    result["false"] = [f"{m['question']} {m['place']}: {m['wrote']!r} -> {m['correct']!r} ({m['why']}) shown={m['shown_to_student']}"
                       for m in reported]
    return result


def main():
    from pipeline.batch_eval import Batch
    from pipeline.ingest import kit_folder
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    base, names = Path(args[0]), args[1:] or list(PLANS)
    prompts, rendered = kit_folder("v2.1") / "prompts", "--rendered" in sys.argv
    base.mkdir(parents=True, exist_ok=True)
    batches = []
    for week in sorted({week_of(n)[0] for n in names}):
        mine = [n for n in names if week_of(n)[0] == week]
        results = build(base, mine, prompts, rendered)
        if rendered:
            from pipeline.batch_ocr import process
            from pipeline.paddle_engine import PaddleEngine
            process(week, prompts, dict(results), PaddleEngine(), base=base, crop=True)
        batches.append((Batch(week, prompts, base), mine))
    last = None
    for batch, name in [(b, n) for b, some in batches for n in some]:
        if last not in (None, batch):
            last.client.release()  # each week is a run of its own and starts with a free GPU
        last = batch
        start = time.monotonic()
        state = batch.one(name)
        print(f"\n== {name}: {state['status']} in {time.monotonic() - start:.0f} s {state.get('reason', '')}", flush=True)
        if state.get("reason"):
            continue
        evaluation = json.loads((batch.out / name / "evaluation.json").read_text())
        for key, value in score(name, evaluation).items():
            print(f"{key}: {len(value)}", *([f"   {v}" for v in value] if value else []), sep="\n" if value else "")
        view = evaluation["student_view"]
        print("statuses:", {q["question"]: q["status"] for q in view["questions"]})
        print("record test cases:", [q["record_test_cases"] for q in evaluation["faculty_view"]["question_checks"]])
        print("marks:", view["marks"][0]["scores"], view["marks"][0]["total"], "| viva:", view["viva_task"])
    batch.client.release()


if __name__ == "__main__":
    main()
