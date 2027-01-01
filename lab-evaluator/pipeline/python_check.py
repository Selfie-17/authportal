"""V2.2: check one Python program of a question without asking the model to calculate anything.

1. proofs.py finds the mistakes that Python can prove from the text.
2. trace.py works out what the corrected program displays. Nothing is executed.
3. For a question with a known answer (even or odd, leap year, ...) Python also knows whether that is right.
4. Otherwise the model only says which displayed results are not what the question wants, and proposes a corrected line.
5. Python puts this line into the program. The model must then choose the right output without knowing which one is the student's.

So a mistake reaches the student only when a result really changes from wrong to right. A program that Python cannot follow goes
back to the tests of V2.1 (feedback.test_program).
"""
import ast
import re

from . import proofs
from .code_reader import compact
from .llm import Review
from .programs import HEADER, number_at, programs, readable, segments, words
from . import trace
from .trace import compared, described, outputs, parsed, said, slots, stops_at

SHORT = 2048
SHOWN = 6  # results in one request


def ask_for(client, prompts, schemas, name, parts, check, log, guard, limit=SHORT):
    from .feedback import OUR_TAGS, errors_of, patient_ask
    schema = schemas[f"{name}_schema"]
    text = "\n\n".join(f"<{tag}>\n{OUR_TAGS.sub('&lt;', value)}\n</{tag}>" for tag, value in parts.items())
    try:
        return patient_ask(client, prompts[name], f"{text}\n\n<output_schema>\n{compact(schema)}\n</output_schema>\n", schema,
                           lambda a: errors_of(a, schema) or check(a), log(name), guard, limit)
    except Review:
        return None


def about(question, goal):
    return dict(question=question["text"] or question["about"], goal=compact(goal))


# ---- results ----

def results(code):
    """[(input as text, displayed text)] that say the most about this program, or None when Python cannot follow it."""
    rows = outputs(code)
    if rows is None:
        return None
    tree = parsed(code)
    given, chosen, seen = slots(tree), [], set()
    for values, text, error in rows:
        shown = said(text, error)
        # Results that differ only in the number say the same: take one of each kind first.
        kind = proofs.neutral(shown, values)
        chosen.append((kind in seen, len(chosen), described(tree, given, values), shown[:600]))
        seen.add(kind)
    return [(given_text, shown) for _, _, given_text, shown in sorted(sorted(chosen)[:SHOWN], key=lambda r: r[1])]


ORDER = re.compile(r"\b(?:order|sort\w*|ascending|descending|revers\w*|first|last|sequence|series|swap\w*|position|index\w*|rank\w*|slic\w*)\b", re.I)


def only_another_order(answer, rows, question):
    """v0 0.3: the same values in another order are right when the question does not speak about an order. "Remove the duplicates" gave [4, 2, 8, 5], and the
    model wanted [4, 8, 2, 5]."""
    if ORDER.search(question["text"] or ""):
        return
    for r in answer["rows"]:
        if not r["right"] and 1 <= r["id"] <= len(rows):
            shown, wanted = (sorted(re.findall(r"-?\d+(?:\.\d+)?|[A-Za-z]\w*", t)) for t in (rows[r["id"] - 1][1], r["wanted"]))
            values = [v for v in shown if not v[0].isalpha()]
            if shown == wanted or values and values == [v for v in wanted if not v[0].isalpha()]:
                r["right"] = True
    if all(r["right"] for r in answer["rows"]):
        answer["mistakes"] = []


def judged(client, prompts, schemas, question, goal, code, rows, log, guard):
    """The model's answer about these results, with corrections that Python tried. None when there is no usable answer."""
    from .feedback import contains, same_result, unfit

    def check(answer):
        if trace.further:
            only_another_order(answer, rows, question)
        found, ids = [], [r["id"] for r in answer["rows"]]
        if sorted(ids) != list(range(1, len(rows) + 1)):
            found.append(f"give one entry in rows for each id from 1 to {len(rows)}.")
        wrong = [r for r in answer["rows"] if not r["right"]]
        for r in wrong:
            if r["id"] <= len(rows) and same_result(rows[r["id"] - 1][1], r["wanted"]):
                found.append(f"row {r['id']}: wanted and the displayed result are the same, so right must be true.")
        if wrong and not answer["mistakes"]:
            found.append("a row is wrong, but no mistake is reported. Report the line that causes it, or say that the row is right.")
        if answer["mistakes"] and not wrong:
            found.append("every row is right, so mistakes must be empty.")
        for m in answer["mistakes"]:
            if len(m["wrote"].strip().splitlines()) > 2 or len(m["correct"].strip().splitlines()) > 3:
                found.append("a mistake is one line. Do not write the program again.")
            elif not contains(code, m["wrote"]):
                found.append(f"\"wrote\" {m['wrote'][:60]!r} is not a line of the program. Copy the line exactly.")
            elif (new := corrected(m, code)) is None or parsed(new) is None:
                found.append(f"with \"correct\" {m['correct'][:60]!r} Python cannot read the program. Correct only the line in \"wrote\".")
            elif compared(code, new) == []:
                found.append(f"\"correct\" {m['correct'][:60]!r} does not change any result, so this line is not the mistake. Find the line that is, or say "
                             "that the rows are right.")
            if word := unfit(m["why"]):
                found.append(f"remove \"{word}\" from why.")
        return found
    listed = "\n".join(f"{i}. input: {given}\n   displays: {shown}" for i, (given, shown) in enumerate(rows, 1))
    stop = stops_at(code)
    if stop:
        listed += f"\nThe program always stops with {stop[1]} at this line: {code.splitlines()[stop[0] - 1].strip()}"
    return ask_for(client, prompts, schemas, "output_test", about(question, goal) | dict(program=code, results=listed), check, log, guard)


def proven_together(client, prompts, schemas, question, goal, code, rows, known, log, guard):
    """(the corrections that are proven, the program with them).

    A program with two mistakes is still wrong after one correction. So all corrections are tried together first, and then each one
    is left out once: when the result gets worse without it, it is needed.
    """
    def better(old, new):
        if new is None or parsed(new) is None or new == old:
            return False
        after = proofs.verdict(new, question["text"])
        return after["right"] if known and after else chosen_blind(client, prompts, schemas, question, goal, old, new, log, guard)

    def with_all(chosen):
        new = code
        for m in chosen:
            step = corrected(m, new)
            new = step if step is not None and parsed(step) is not None else new
        return new
    usable = [m for m in rows if corrected(m, code) is not None and parsed(corrected(m, code)) is not None]
    if len(usable) > 1 and better(code, whole := with_all(usable)):
        needed = [m for m in usable if compared(with_all([o for o in usable if o is not m]), whole) != []]
        return needed, with_all(needed)
    good = []
    for m in usable:
        if better(code, new := corrected(m, code)):
            good.append(m)
            code = new
    return good, code


def corrected(m, code):
    from .feedback import with_correction
    return with_correction(m, code)


def chosen_blind(client, prompts, schemas, question, goal, code, new, log, guard):
    """True when the corrected output is right and the student's is not. The model does not know which output is the student's."""
    changes = compared(code, new)
    if not changes:
        return False
    proven = False
    order = sorted(changes, key=lambda c: (len(c[1]) + len(c[2]) > 700, changes.index(c)))
    for number, (values, old, fresh) in enumerate(order[:1] + order[-1:] if len(order) > 1 else order):
        tree = parsed(code)
        first = number % 2 == 0  # the corrected program is A, then B
        a, b = (fresh, old) if first else (old, fresh)
        answer = ask_for(client, prompts, schemas, "output_choice", about(question, goal) | dict(
            outputs=f"input: {described(tree, slots(tree), values)}\nA displays: {a[:900]}\nB displays: {b[:900]}"), lambda _: [], log, guard)
        if answer is None:
            return False
        good, bad = (answer["a_right"], answer["b_right"]) if first else (answer["b_right"], answer["a_right"])
        if bad and not good:
            return False
        proven = proven or good and not bad
    return proven


# ---- lines that Python cannot read ----

def broken_lines(code):
    """The lines that stay unreadable after the small repairs."""
    rows = code.splitlines()
    fixed, _, _ = proofs.mended(proofs.whole_names([proofs.CAPITAL.sub(lambda m: m[1] + m[2].lower(), r) for r in rows]))
    return [rows[i] for i in range(len(rows)) if fixed and fixed[i].strip() == "pass" and rows[i].strip() != "pass"]


def repaired(client, prompts, schemas, question, goal, code, log, guard):
    """(mistakes, code with these lines corrected or None)"""
    import difflib
    found = []
    for line in broken_lines(code)[:4]:
        def check(answer):
            if "\n" in answer["correct"].strip() or not readable(answer["correct"]):
                return ["Python cannot read \"correct\" either. Write one correct line of Python."]
            if difflib.SequenceMatcher(None, re.sub(r"\s", "", line), re.sub(r"\s", "", answer["correct"]), False).ratio() < .6:
                return ["\"correct\" is too different from the student's line. Change as little as possible."]
            return []
        answer = ask_for(client, prompts, schemas, "line_repair", about(question, goal) | dict(program=code, line=line), check, log, guard, 512)
        if answer is None or check(answer):
            return found, None
        fixed = line[:len(line) - len(line.lstrip())] + answer["correct"].strip()
        # The model's reason is often wrong, although its line is right. So this sentence is always the same.
        found.append(proofs.mistake(line, fixed, "Python cannot read this line, so the program does not start. Compare it with the correct line, sign by sign.", rule="broken"))
        code = code.replace(line, fixed, 1)
    return found, code


# ---- one program ----

class Unfollowed(Exception):
    """Python cannot follow this program, so the tests of V2.1 must check it."""


def check_program(client, prompts, schemas, question, goal, code, handwritten, earlier, log, guard):
    """Return (mistakes with "real", whether the result is unclear). Raise Unfollowed with the proven mistakes when Python cannot follow it."""
    found, fixed = proofs.find(code, question["text"], earlier, handwritten)
    failed = []
    if fixed is None and code.strip():
        more, whole = repaired(client, prompts, schemas, question, goal, code, log, guard)
        if whole is not None:
            again, fixed = proofs.find(whole, question["text"], earlier, handwritten)
            found = more + [m for m in again if m["wrote"] not in {n["correct"] for n in more}]
    before = outputs(code) if fixed is not None else None
    breaks = before and not any(e for _, _, e in before) and any(e for _, _, e in outputs(fixed) or [])
    for m in found:
        m["real"] = not breaks  # a correction that makes the program stop is not a correction
    if breaks:
        return found, True
    if fixed is None:
        raise Unfollowed(found)
    missing = unknown_names(fixed) & set(earlier)
    if missing:
        raise Unfollowed(found)  # a notebook cell that uses values of an earlier cell
    for _ in range(3):
        known = proofs.verdict(fixed, question["text"])
        if known and known["right"]:
            return found + failed, False
        rows = results(fixed)
        if rows is None:
            raise Unfollowed(found)
        answer = judged(client, prompts, schemas, question, goal, fixed, rows, log, guard)
        if answer is None:
            return found + failed, bool(known)
        if all(r["right"] for r in answer["rows"]) or not answer["mistakes"]:
            return found + failed, bool(known) or any(not r["right"] for r in answer["rows"])
        rows = [dict(kind="code", wrote=m["wrote"], correct=m["correct"], why=m["why"], ocr_doubt=False, rule="output") for m in answer["mistakes"]
                if len(m["wrote"].strip().splitlines()) <= 2]
        rows, tested = [only_changed(m) for m in rows], fixed
        if trace.further:  # v0 0.3: the same correction named twice. Each copy made the other one look needless, so neither was proven
            rows = list({(m["wrote"].strip(), m["correct"].strip()): m for m in reversed(rows)}.values())[::-1]
        good, fixed = proven_together(client, prompts, schemas, question, goal, fixed, rows, known, log, guard)
        failed += [dict(m, real=False, wrote=as_written(m["wrote"], tested, code)) for m in rows if m not in good]
        good = [dict(m, real=True) for m in good]
        if not good:
            # The model said "wrong", but no correction stands up. A known answer makes this certain, otherwise it was a wrong claim.
            return found + failed, bool(known)
        for m in good:
            ours = next((o for o in found if o["correct"].strip() == m["wrote"].strip()), None)
            if ours:
                ours.update(correct=m["correct"], why=ours["why"] + " " + m["why"])
            else:
                found.append(dict(m, wrote=as_written(m["wrote"], tested, code)))
    return found + failed, False


def only_changed(m):
    """The quote without the neighbouring lines that stay the same."""
    a, b = m["wrote"].strip("\n").splitlines(), m["correct"].strip("\n").splitlines()
    changed = [(x, y) for x, y in zip(a, b) if x.strip() != y.strip()]
    if len(a) != len(b) or len(changed) in (0, len(a)):
        return m
    return dict(m, wrote="\n".join(x for x, _ in changed), correct="\n".join(y for _, y in changed))


def as_written(line, tested, code):
    """The student's own line. The tested program can have earlier corrections in it, such as a missing colon."""
    ours, theirs = tested.splitlines(), code.splitlines()
    places = [i for i, row in enumerate(ours) if row.strip() == line.strip()]
    return theirs[places[0]].strip() if len(ours) == len(theirs) and places else line


def unknown_names(code):
    tree = parsed(code)
    return set() if tree is None else set(proofs.loaded(tree)) - proofs.stored(tree) - proofs.BUILTIN


# ---- where the programs stand ----

def record_rows(pages):
    """(lines, page of each line)"""
    rows, places = [], []
    for page in sorted(pages):
        for row in pages[page].splitlines():
            rows.append(row)
            places.append(page)
    return rows, places


def record_programs(pages, asked):
    """{question id: dict(pages, programs)} for the questions whose place in the record is certain."""
    rows, places = record_rows(pages)
    found = {}
    for name, (first, last) in segments(rows, asked).items():
        while last > first + 1 and not rows[last - 1].strip():
            last -= 1
        found[name] = dict(pages=sorted(set(places[first:last])), text="\n".join(rows[first:last]),
                           programs=["\n".join(lines) for _, lines, _ in programs(rows[first:last])])
    return found


def commented(text):
    """Texts that stand alone, such as \"\"\"PROGRAM 2: ...\"\"\" from Colab, become comments. So a program never starts in the middle of one."""
    tree, rows = parsed(text), text.splitlines()
    for node in tree.body if tree else []:
        if isinstance(node, ast.Expr) and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
            first, last = node.lineno - 1, node.end_lineno
            if not rows[first][:node.col_offset].strip() and not rows[last - 1][len(rows[last - 1].encode()[:node.end_col_offset].decode(errors="ignore")):].strip():
                rows[first:last] = ["# " + r.replace('"""', "").replace("'''", "") for r in rows[first:last]]
    return "\n".join(rows)


def file_programs(text, asked):
    """{question id: program} for one file with all questions. Only used when every question that is there has its heading."""
    rows = commented(text).splitlines()
    places = segments(rows, asked)
    if len(asked) > 1 and len(places) < max(2, len(asked) * .6):
        return {}
    return {name: "\n".join(rows[first:last]) for name, (first, last) in places.items()}


def cell_places(cells, asked):
    """{question id: code cells} from the headings of a notebook, such as "Question 9" or "# 9. Slicing". Empty when they are not clear.

    cells: {index: (kind, text)}. The headings must rise like the questions of the manual, and most questions must have one.
    """
    numbers = {int(q["number"].split(".")[-1]): q for q in asked}
    if len(numbers) != len(asked) or len(asked) < 2:
        return {}
    heads = []  # (cell, question number)
    for index, (kind, text) in sorted(cells.items()):
        rows = [r for r in text.splitlines() if r.strip()]
        if kind == "code":
            rows = [r for r in rows[:2] if r.strip().startswith(("#", '"""', "'''"))]
        for row in rows:
            number = number_at(row.replace("*", "").replace("_", " "))
            if number in numbers:
                heading, wanted = words(row), words(numbers[number]["text"] or "")
                if len(heading) < 3 or set(heading) & set(wanted):  # words of another task: a list inside a description
                    heads.append((index, number))
    chain = []  # the longest rising list
    for i, (_, number) in enumerate(heads):
        before = max((chain[j] for j in range(i) if heads[j][1] < number and heads[j][0] < heads[i][0]), key=len, default=[])
        chain.append(before + [heads[i]])
    best = max(chain, key=len, default=[])
    if len(best) < max(2, len(asked) * .6):
        return {}
    places = {}
    for (start, number), after in zip(best, best[1:] + [(max(cells) + 1, None)]):
        # When a number is left out, its work would be counted here.
        if after[1] == number + 1 or after[1] is None and number == max(numbers):
            places[numbers[number]["id"]] = [i for i in range(start, after[0]) if i in cells and cells[i][0] == "code" and cells[i][1].strip()]
    return {name: found for name, found in places.items() if found}


def names_before(cells, index):
    """Names that earlier code cells of the notebook set."""
    found = set()
    for number, (kind, text) in sorted(cells.items()):
        if number < index and kind == "code" and (tree := parsed(text)) is not None:
            found |= proofs.stored(tree)
    return found


def asked_functions(question, code):
    """Functions that the question names, such as split(), and the program never calls."""
    tree = parsed(code)
    if tree is None:
        return []
    used = {n.attr for n in ast.walk(tree) if isinstance(n, ast.Attribute)} | {n.id for n in ast.walk(tree) if isinstance(n, ast.Name)}
    return [n for n in dict.fromkeys(re.findall(r"\b([a-z_]+)\(\)", question or "")) if n not in used]


__all__ = ["HEADER", "Unfollowed", "asked_functions", "cell_places", "check_program", "file_programs", "names_before", "record_programs"]
