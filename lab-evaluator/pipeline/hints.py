"""v0 0.4: what a student should practise before the next lab. Python writes it, the model is not asked, and no mark depends on it.

Only a proven mistake that the student's page shows gives a hint. The concept comes from the concept list of the subject (the context graph), the notes
from the semantic search in the teacher's own files, and "you had this before" from feedback that the student has already got from a teacher.
When nothing fits, nothing is shown.
"""
import ast
import re

from .feedback import NOT_DONE, RIGHT
from .knowledge import find

MOST = 3
# The concept of a statement. The first name that the concept list of the subject has counts.
LOOP, CHOICE, FUNCTION, FILE = ("Loops",), ("Conditions", "Conditionals"), ("Functions",), ("File handling",)
TEXT, LIST, DICTIONARY, SET, SUM = ("Strings",), ("Lists", "Lists and tuples"), ("Dictionaries", "Sets and dictionaries"), ("Sets", "Sets and dictionaries"), \
    ("Variables and expressions", "Variables and operators")
METHODS = {**dict.fromkeys("upper lower title capitalize replace split join strip find startswith endswith isalpha isdigit isupper islower swapcase".split(), TEXT),
           **dict.fromkeys("append extend insert sort reverse remove".split(), LIST), **dict.fromkeys("keys values items get setdefault".split(), DICTIONARY),
           **dict.fromkeys("union intersection difference symmetric_difference issubset issuperset add".split(), SET)}
SIGNS = ((re.compile(r"\b(?:for|while)\s*\("), LOOP), (re.compile(r"\b(?:if|switch)\s*\(|\belse\b"), CHOICE))  # Java, C and JavaScript


def kinds(node):
    """The concepts of one statement or expression, the outermost first."""
    for part in ast.walk(node):
        if isinstance(part, (ast.For, ast.While, ast.comprehension)):
            yield LOOP
        elif isinstance(part, (ast.If, ast.IfExp, ast.Match)):
            yield CHOICE
        elif isinstance(part, (ast.FunctionDef, ast.Return, ast.Lambda)):
            yield FUNCTION
        elif isinstance(part, ast.Call) and isinstance(part.func, ast.Name) and part.func.id == "open":
            yield FILE
        elif isinstance(part, ast.Call) and isinstance(part.func, ast.Attribute) and part.func.attr in METHODS:
            yield METHODS[part.func.attr]
        elif isinstance(part, (ast.Dict, ast.DictComp)):
            yield DICTIONARY
        elif isinstance(part, (ast.Set, ast.SetComp)):
            yield SET
        elif isinstance(part, (ast.BinOp, ast.AugAssign)):
            yield SUM


def first_line(node):
    """Only the first line of a statement with a block: a mistake in the condition of a loop says nothing about the block."""
    for name in ("body", "orelse", "finalbody", "handlers", "cases"):
        if isinstance(getattr(node, name, None), list):
            setattr(node, name, [])
    return node


def of_line(wrote, python):
    """The concepts that a wrong line is about."""
    if not python:
        return [names for sign, names in SIGNS if sign.search(wrote)]
    line = wrote.strip()
    for text in (line, f"{line}\n    pass", f"if x:\n    pass\n{line}\n    pass"):  # a line alone, one with a block, and elif or else
        try:
            tree = ast.parse(text)
        except (SyntaxError, ValueError, RecursionError):
            continue
        if line.startswith(("elif", "else")):
            return [CHOICE]
        return list(kinds(first_line(tree.body[0]))) if tree.body else []
    return []


def concept(mistake, concepts):
    """The concept of this mistake in the words of the subject, or None."""
    known = [c["name"] for c in concepts]
    python = not str(mistake.get("file") or "").lower().endswith((".java", ".c", ".cpp", ".js", ".html", ".css", ".php"))
    if python and mistake["place"] == "record" and re.search(r"[;{}]\s*$", mistake["wrote"]):
        python = False
    for names in of_line(mistake["wrote"], python):
        name = next((n for n in names if n in known), None)
        if name:
            return name
    named = find(concepts, [("line", mistake["wrote"] + "\n" + mistake["correct"])], .6)
    return named[0]["name"] if len(named) == 1 else None  # two names in one line do not say which one was the problem


def listed(numbers):
    return f"question {numbers[0]}" if len(numbers) == 1 else f"questions {', '.join(numbers[:-1])} and {numbers[-1]}"


def good_example(name, rows, files, submission):
    """The number of a question without a mistake whose program uses this concept."""
    for row in rows:
        names = files.get(row["number"], [])
        if row["status"] != RIGHT or len(names) != 1 or not names[0].endswith(".py"):
            continue
        try:
            tree = ast.parse(submission.texts.get(names[0], ""))
        except (SyntaxError, ValueError, RecursionError):
            continue
        if any(name in names_ for names_ in kinds(tree)):
            return row["number"].split(".")[-1]
    return None


def hints(rows, mistakes, submission, files, concepts, notes, earlier):
    """[dict(text, source)], at most three.

    rows, mistakes: from feedback.split. files: {question number: names}. notes: {question number: (label, text)}. earlier: the feedback of older weeks."""
    numbers, about = {r["question"]: r["number"] for r in rows}, {}
    for m in mistakes:
        if m["shown_to_student"] and m["kind"] == "code" and (name := concept(m, concepts)):
            number = numbers[m["question"]].split(".")[-1]
            if number not in about.setdefault(name, []):
                about[name].append(number)
    found = []
    for name, where in sorted(about.items(), key=lambda x: -len(x[1]))[:2]:
        text = f"Practise {name[0].lower() + name[1:] if name[1:2].islower() else name}. Your mistake{'s' if len(where) > 1 else ''} in {listed(where)} {'are' if len(where) > 1 else 'is'} about this."
        again = next((e for e in earlier if any(c["name"] == name for c in find(concepts, [("", ", ".join(e["practice"]))], .6))), None)
        other = good_example(name, rows, files, submission)
        if other:
            text += f" Compare with your program for question {other}, where we found no mistake."
        if again:
            text += f" Your faculty already asked you to practise this in week {again['week']}."
        found.append(dict(text=text, source=f"concept \"{name}\" of the subject" + (f", feedback of week {again['week']}" if again else "")))
    wrong = [r for r in rows if r["status"] == NOT_DONE or any(m["question"] == r["question"] and m["shown_to_student"] and m["kind"] != "spelling" for m in mistakes)]
    by_note = {}
    for row in wrong:
        if row["number"] in notes:
            by_note.setdefault(notes[row["number"]][0], []).append(row["number"].split(".")[-1])
    for label, where in list(by_note.items())[:MOST - len(found)]:
        found.append(dict(text=f"Read {label} again. It fits {listed(where)}.", source=f"teacher's file {label}"))
    return found
