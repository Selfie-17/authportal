"""v0 0.3: find the work of each question with code, when the student numbered the files.

Six requests asked the model which file belongs to which question and what the student did: 71 seconds for a week with 15 questions, and sometimes the
wrong file. 47 of 48 students of that week had uploaded one numbered file for each question. Then the number says it, and what the program
does is said by its own result (follow.py), not by a description. Only the record is still searched by the model, once.
"""
import ast
from pathlib import Path
import re

from .code_reader import compact
from .feedback import NOT_DONE, OUR_TAGS, english, errors_of, record_text, unfit
from .llm import Review, ask
from .one_look import asset
from .trace import described, outputs, parsed, said, slots

DONE = "Done"
SAMPLE = 90  # characters of an input or a result in a sentence for the student


def numbered(names, asked):
    """{question id: file} when every file has a different question number in its name. Otherwise None, and the model looks."""
    questions = {int(q["number"].split(".")[-1]): q["id"] for q in asked}
    if len(questions) != len(asked) or len(asked) < 2:
        return None
    found = {}
    for name in names:
        stem = re.sub(r"(?i)(?<![a-z])[a-z]{1,3}\d{5,}", " ", Path(name).stem)  # the number of the student
        digits = re.findall(r"\d+", stem)
        number = int(digits[-1]) if digits else None
        if number not in questions or questions[number] in found:
            return None
        found[questions[number]] = name
    return found if len(found) >= max(2, len(asked) * .6) else None


def sentence(code):
    """What the student reads about a program: its own result for the first test."""
    rows = outputs(code)
    row = rows and next((r for r in rows if not r[2] and r[1].strip()), None)
    if not row:
        return "You handed in a program for this question."
    tree = parsed(code)
    given, result = described(tree, slots(tree), row[0]), said(row[1], None)
    given, result = (t.replace("`", "'") for t in (given, result))
    result = result if len(result) <= SAMPLE else result[:SAMPLE].rstrip() + " ..."
    text = f"Your program shows `{result}`" + (f" for {given}." if given != "no input" and len(given) <= SAMPLE else ".")
    return "You handed in a program for this question." if unfit(text) or len(text) > 200 else text


def texts_of(code):
    """[(line, text)] that the program shows or asks with."""
    tree = parsed(code)
    return [(n.lineno, n.value) for n in ast.walk(tree) if isinstance(n, ast.Constant) and isinstance(n.value, str)] if tree else []


class Placing:
    """Takes the place of the finders of V2.2. titles are the same for the whole class, so they are asked once."""

    def __init__(self):
        self.titles = {}

    def title(self, client, asked, log, guard):
        key = tuple((q["id"], q["text"]) for q in asked)
        if key not in self.titles:
            listed = "\n".join(f"{q['id']}: {q['text']}" for q in asked)
            schema, known = asset("titles_schema.json"), {}
            try:
                answer = ask(client, asset("titles.md"), f"<questions>\n{OUR_TAGS.sub('&lt;', listed)}\n</questions>\n\n<output_schema>\n{compact(schema)}\n</output_schema>\n", schema,
                             lambda a: errors_of(a, schema), log("question_goal"), guard, None, 2048, retries=0)
                known = {t["question"]: t["title"].strip().rstrip(".") for t in answer["titles"] if not unfit(t["title"])}
                known = {q: re.sub(r"(?:\s+(?:or|and|of|the|a|an|in|with|to|from|for|by))+$", "", t) for q, t in known.items()}
            except Review:
                pass
            self.titles[key] = {q["id"]: known.get(q["id"]) or " ".join(re.findall(r"[A-Za-z]+", q["text"])[:5])[:40] or q["id"] for q in asked}
        return self.titles[key]

    def in_record(self, client, asked, sources, transcription, log, guard):
        """{question id: (pages, test cases)}"""
        schema, pages = asset("record_places_schema.json"), set(sources.pages)
        listed = "\n".join(f"{q['id']}: {q['text']}" for q in asked)
        try:
            answer = ask(client, asset("record_places.md"), f"<questions>\n{OUR_TAGS.sub('&lt;', listed)}\n</questions>\n\n<record pages=\"{transcription['page_count']}\">\n"
                         f"{record_text(transcription)}\n</record>\n\n<output_schema>\n{compact(schema)}\n</output_schema>\n", schema, lambda a: errors_of(a, schema), log("record_finder"),
                         guard, None, 2048, retries=0)
        except Review:
            return None
        found = {}
        for f in answer["found"]:
            here = sorted(pages & set(f["pages"]))
            if here:
                found.setdefault(f["question"], (here, f["test_cases"]))
        return found

    def spelling(self, client, programs, log, guard):
        """{question id: [mistake]} for misspelt words in the texts of the programs. The word list decides first, so most students need no request."""
        known, where = english(), {}
        for name, code in programs.items() if known else ():
            for line, text in texts_of(code):
                for word in re.findall(r"(?<![\w\\{])[A-Za-z]{4,}(?![\w}])", text):
                    low = word.lower()
                    if low not in known and not (low.endswith("s") and low[:-1] in known) and (word.islower() or word.istitle()):
                        where.setdefault(low, []).append((name, line, text, word))
        if not where:
            return {}
        schema, listed = asset("words_schema.json"), [dict(word=w, text=places[0][2][:80]) for w, places in list(where.items())[:40]]
        try:
            answer = ask(client, asset("words.md"), f"<words>\n{OUR_TAGS.sub('&lt;', compact(listed))}\n</words>\n\n<output_schema>\n{compact(schema)}\n</output_schema>\n", schema,
                         lambda a: errors_of(a, schema), log("upload_finder"), guard, None, 1024, retries=0)
        except Review:
            return {}
        result = {}
        for m in answer["misspelt"]:
            low, right = m["word"].lower(), m["correct"].lower()
            if low not in where or right not in known or right == low:
                continue
            name, line, _, word = where[low][0]
            row = programs[name].splitlines()[line - 1].strip()
            if word in row and len(row) <= 300:
                fixed = re.sub(rf"(?<![A-Za-z]){word}(?![A-Za-z])", right.capitalize() if word.istitle() else right, row)
                result.setdefault(name, []).append(dict(kind="spelling", place="notebook", wrote=row, correct=fixed, why="A word is misspelt.", ocr_doubt=False))
        return result

    def __call__(self, client, asked, sources, transcription, log, guard):
        """{"record": rows, "upload": rows} as settle() makes them, or None when the model must look for the files."""
        submission = sources.submission
        files = numbered(list(submission.texts), asked) if submission.texts and not submission.sources and "python" in sources.language else None
        if not files or any(not n.lower().endswith(".py") for n in submission.texts):
            return None
        record = self.in_record(client, asked, sources, transcription, log, guard)
        if record is None:
            return None
        titles, programs = self.title(client, asked, log, guard), {name: submission.texts[file] for name, file in files.items()}
        words = self.spelling(client, programs, log, guard)
        rows = dict(record=[], upload=[])
        for q in asked:
            name = q["id"]
            there = name in programs and programs[name].strip()
            did = sentence(programs[name]) if there else "Your work for this question is in your record." if name in record else "You did not hand in work for this question."
            same = dict(question=name, title=titles[name], did=did, mistakes=[])
            pages, cases = record.get(name, ([], 0))
            rows["record"].append(dict(same, record_pages=pages, record_test_cases=cases, cells=[], files=[], status=DONE if pages else NOT_DONE, mistakes=[]))
            rows["upload"].append(dict(same, record_pages=[], record_test_cases=0, cells=[], files=[files[name]] if there else [], status=DONE if there else NOT_DONE,
                                       mistakes=words.get(name, [])))
        return rows


def fits(task, submission, mistakes):
    """Every piece of code in the task stands in this student's files or in a correction. The model liked to copy the example of its instructions."""
    known = re.sub(r"\s", "", "\n".join([*submission.texts.values(), *(t for _, t in submission.sources.values()), *(m["correct"] for m in mistakes)]))
    return all(re.sub(r"\s", "", piece) in known for piece in re.findall(r"`([^`]+)`", task))


def own_task(rows, mistakes, submission, found):
    """The small experiment on the student's page, about this student's own program. None when Python cannot make one: then the model writes it.

    The model often copied the example of its prompt: "Change // to /", for a week in which no program divides."""
    shown = next((m for m in mistakes if m["shown_to_student"] and m["kind"] == "code" and m["place"] != "record"), None)
    if shown and len(shown["wrote"].splitlines()) == len(shown["correct"].splitlines()) == 1 and len(shown["wrote"] + shown["correct"]) < 240 and "`" not in shown["wrote"] + shown["correct"]:
        return f"In your program for question {shown['question'].split()[-1].lstrip('Q')}, change `{shown['wrote'].strip()}` to `{shown['correct'].strip()}` and run it again. What changes, and why?"
    best = None
    for q, row in zip(found["upload"], rows):
        code = submission.texts.get(q["files"][0], "") if len(q["files"]) == 1 and row["status"] in ("Right", "Spelling") else ""
        if not code.strip() or not q["files"][0].endswith(".py"):
            continue
        tree, results = parsed(code), outputs(code) or []
        good = [r for r in results if not r[2] and r[1].strip()]
        if len(good) < 2:
            continue
        given = described(tree, slots(tree), good[1][0])
        size = sum(isinstance(n, (ast.For, ast.While, ast.If, ast.FunctionDef)) for n in ast.walk(tree))  # the program with the most steps teaches the most
        if given != "no input" and len(given) < 50 and "`" not in given and (best is None or size > best[0]):
            best = size, row, given
    if best is None:
        return None
    text = f"Take your program for question {best[1]['number'].split('.')[-1]} ({best[1]['title']}). Use {best[2]}. What will it show? Say it first, then run it and explain each step."
    return text if len(text) <= 400 and not unfit(text) else None
