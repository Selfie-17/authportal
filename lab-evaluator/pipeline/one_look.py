"""The program tests of v0: one test, and one joint second look at everything that the test reports.

V2.1 asks about each reported mistake alone and then tests a corrected copy again, up to four rounds, and once more for each
correction. On 49 web records that was three quarters of the model's time, and nine mistakes were proven. Here

1. the program is tested once. A line that the model quotes wrongly is found or dropped by Python, and never asked for again;
2. all reported mistakes that Python cannot decide go into one second look;
3. only programs with a result that can be compared (Java, C, Python) are tested again with the corrections in place;
4. a web page has no "three new inputs". It has its own question, and code reads its tags, braces, scripts and names first. For the second look
   the model gets two versions of a line and is not told which one the student wrote: told that a line is wrong, it agrees too easily.

A mistake reaches the student only when the second look or the corrected copy confirms it, as before.
"""
import difflib
import functools
import hashlib
import re

from .code_reader import compact
from .facts import changed_branches, conversion_gaps, facts, gaps, open_lines
from .feedback import (OUR_TAGS, cleaned, confirmed, contains, disagreement, errors_of, gap_errors, kind_of, narrow, only_known_inputs, only_rounds,
                       program_text, quoted, rounding_errors, same_line, same_result, same_text, squeezed, unfit, whole_line, with_correction, without_idle,
                       without_outputs)
from .ingest import BASE, load_json, read
from .llm import Review, ask
from . import web_facts

FOLDER = BASE / "v0"
SHORT = 4096   # tokens for one answer
ROUNDS = 3     # (0.3: 2) tests of one program that has results to compare. A right program needs one, a program with one mistake two
CLAIMS = 6     # in one joint look
LAST_LOOK = True  # time to think. Not in 0.3: for programs with a result it took 103 seconds for a student and confirmed nothing, for web pages it was often cut off
THINK = 3456   # tokens for the thoughts and the answer of the last look at a refuted mistake
LONG = 13000   # characters of the program and its facts. On a longer page the thoughts need more than THINK: each last look at a real page was cut off (7 of 7)
NEAR = .8      # so much of a quoted line must stand in a line of the student
PLAIN_WHY = "This line is not right."
NUMBER = re.compile(r"^ *\d+ \| ?", re.M)


@functools.lru_cache(maxsize=None)
def asset(name):
    data = read(FOLDER / name)
    return load_json(data) if name.endswith(".json") else data.decode()


def quick(on=True):
    """The limits of v0 0.3 for programs that Python cannot follow. 0.2 keeps its own."""
    global ROUNDS, LAST_LOOK
    ROUNDS, LAST_LOOK = (2, False) if on else (3, True)


def nearest(text, wrote):
    """The student's own lines that the model meant, or None. A small model often leaves out a sign when it copies."""
    lines = {}
    for row in text.splitlines():
        if len(squeezed(row)) > 2:
            lines.setdefault(squeezed(row), row)
    found = []
    for row in quoted(wrote):
        best = difflib.get_close_matches(squeezed(row), lines, 1, NEAR)
        if not best:
            return None
        found.append(lines[best[0]])
    return "\n".join(dict.fromkeys(found)) or None


# ---- the goal of a question ----

OUTSIDE = re.compile(r"\b(below|under|above|over|(?:less|lower|smaller|fewer|more|greater|larger|higher|bigger) than)\s+(\d+(?:\.\d+)?)(?![\d.]*\d)", re.I)
INSIDE = r"\b(?:at least|at most|from|up to|until|minimum|maximum|equal to|exactly|or equal(?: to)?)\s+{0}(?![\d.]*\d)|(?<![\d.]){0}\s+(?:or|and)\s+(?:more|less|fewer|above|below|over|under|up|down|higher|lower)\b(?!\s+(?:than|\d))"
THEN = re.compile(r"(?:\s*,?\s*(?:or|and)\s+(?:below|under|above|over|(?:less|lower|smaller|fewer|more|greater|larger|higher|bigger) than)\s+\d+(?:\.\d+)?)?\s*,?\s*"
                  r"(?:(?:it|the (?:page|program)|then)\s+)?(?:must\s+|should\s+)?(?:shows?|prints?|displays?|gives?|writes?|says?)\s+(?:the\s+(?:text|message|word)\s+)?"
                  r"[\"\u201c]([^\"\u201d]+)[\"\u201d](?!\s*(?:otherwise|if not|else))", re.I)  # the result that stands directly behind the limit
RESULT = re.compile(r"\b(?:shows?|gives?|prints?|displays?|returns?|is|are|must show|should show)\b\s*:?\s*(.+)$", re.I)


def sure_goal(goal, question):
    """The goal without a hard case that contradicts the question.

    "Empty or below 0 shows Wrong price" became the case "0 gives Wrong price". The goal is the same for a whole class, so one wrong case blames the
    right line of every student. Code sees it: the case has the number itself, and the result that the question has only for what is below it."""
    cases = list(goal["hard_cases"])
    for sentence in re.split(r"(?<=[.;!?])\s+|\n", question or ""):
        for m in OUTSIDE.finditer(sentence):
            word, number = " ".join(m[0].split()), m[2]
            if re.search(INSIDE.format(re.escape(number)), sentence, re.I):
                continue  # the sentence also speaks about the number itself
            follows = THEN.match(sentence, m.end())
            result = squeezed(follows[1]).lower() if follows else None
            for i, case in enumerate(cases):
                told = RESULT.search(case)
                before = case[:told.start()] if told else ""
                if result and told and squeezed(told[1].strip(" .\"'\u201c\u201d")).lower() == result and re.search(
                        rf"(?<![\d.\-]){re.escape(number)}(?:\.0+)?(?![\d.]*\d)", before) and not OUTSIDE.search(before):
                    cases[i] = f"{number} itself is not \"{word}\""
    return dict(goal, hard_cases=list(dict.fromkeys(cases)))


def settle(answer, text, most=5):
    """Correct or drop what Python can decide about the reported mistakes. Nothing here needs another answer of the model."""
    kept = []
    for m in answer["mistakes"]:
        if not contains(text, m["wrote"]):
            line = nearest(text, m["wrote"])
            if line is None or squeezed(line) == squeezed(m["correct"]):
                continue  # not a line of the student, or the student wrote it correctly
            m["wrote"] = line
        if len(quoted(narrow(dict(m))["wrote"])) > most:
            continue
        if unfit(m["why"]):
            m["why"] = PLAIN_WHY
        kept.append(m)
    answer["mistakes"] = kept


def ask_test(client, prompt, request, schema, text, more, log, guard, most=5):
    """One answer about a program. Only an answer that has no use as it is costs a second one."""
    accepted = []

    def check(answer):
        if accepted and accepted[0] is answer:
            return []
        found = errors_of(answer, schema)
        if found:
            return found
        settle(answer, text, most)
        return more(answer)

    def accept(answer):
        if errors_of(answer, schema):
            return False
        accepted[:] = [answer]
        return True
    return ask(client, prompt, request, schema, check, log, guard, accept, SHORT, early=not LAST_LOOK, retries=1)  # 0.3 uses the first answer that has the right form


def joint(client, name, question, goal, text, listed, known, log, guard, tag="claims", think=False):
    """{number of the claim: its entry} from one request about all claims, or None when there is no usable answer."""
    schema = asset(f"{name}_schema.json")
    request = program_text(question, goal, text, known, schema)
    request = request.replace("<output_schema>", f"<{tag}>\n{OUR_TAGS.sub('&lt;', compact(listed))}\n</{tag}>\n\n<output_schema>", 1)
    if think and len(text) + len(known) > LONG:
        return None  # the same result as an answer that was cut off, one minute sooner: nothing is proven, and faculty looks

    def check(answer):
        found = errors_of(answer, schema)
        missing = [] if found else sorted({m["id"] for m in listed} - {x["id"] for x in answer["looks"]})
        return found or ([f"looks has no entry for claim {', '.join(map(str, missing))}."] if missing else [])
    try:
        answer = ask(client, asset(f"{name}.md"), request, schema, check, log("last_look" if think else "second_look"), guard, None,
                     THINK if think else SHORT, retries=0 if think else 1, think=think)
    except Review:
        return None
    return {x["id"]: x for x in reversed(answer["looks"])}


# ---- web pages ----

# A text that the program uses as a name: an id, a key, a file, an address. One wrong letter in it is a mistake in the program, not a spelling mistake.
# What a call shows to the visitor is text.
SHOWS = r"alert|confirm|prompt|log|error|warn|info|write|writeln|text|html|val|append|prepend|before|after|send|end|json|Error|createTextNode|insertAdjacentHTML"
NAMED = re.compile(rf"((?:(?<![\w$])(?!(?:{SHOWS})\s*\()[A-Za-z_$][\w$]*\(\s*|\b(?:id|class|name|for|href|src|rel|type|action|method|target|style|on\w+)\s*=\s*)"
                   r"(?:\"([^\"\n]*)\"|'([^'\n]*)'))")


def requoted(m):
    """A small model loses quotation marks inside its JSON: $(#one) is $("#one"). Only when the student's line has them."""
    if re.search(r"\(\s*[\"'][#.]", m["wrote"]):
        m["correct"] = re.sub(r"\(\s*([#.][A-Za-z][\w-]*)\s*\)", r'("\1")', m["correct"])
    return m


ADDRESS = re.compile(r"(?:https?:)?//(?!localhost|127\.)[^\s\"'<>)]+")  # of a page on the internet, not of the student's own server


DIGITS = re.compile(r"\d+(?:\.\d+)?")


def web_kind(m):
    """kind_of(), but a name between quotation marks is code."""
    bare = {k: NAMED.sub(lambda x: x[0].replace(chr(34), "").replace("'", ""), m[k]) for k in ("wrote", "correct")}
    return kind_of(dict(m, **bare))


def switched_off(m):
    """The "corrected" line does nothing any more: it is a comment or it is gone. That hides a mistake and corrects none."""
    left = web_facts.uncommented(re.sub(r"<!--.*?-->", "", m["correct"], flags=re.S))
    return len(squeezed(left)) < 3 <= len(squeezed(web_facts.uncommented(m["wrote"])))


def by_code(m, sources):
    """True or False when code can settle the claim, otherwise None. Nothing is run: the files are read with the corrected line in place."""
    if switched_off(m) or ADDRESS.search(m["wrote"]) and ADDRESS.sub("", m["wrote"]) == ADDRESS.sub("", m["correct"]):
        return False  # nobody can see here what a page on the internet answers
    if "@media" in m["wrote"] and DIGITS.sub("#", m["wrote"]) == DIGITS.sub("#", m["correct"]) and all(
            abs(float(a) - float(b)) <= 1 for a, b in zip(DIGITS.findall(m["wrote"]), DIGITS.findall(m["correct"]))):
        return False  # one pixel at the limit of a screen size is nothing that a visitor sees
    if m["place"] != "file":  # a computer read the page. A space, and which quotation mark it is, are its own guess
        return False if web_facts.bare(".js", m["wrote"]) == web_facts.bare(".js", m["correct"]) or len({squeezed(m[k]).replace("'", '"') for k in ("wrote", "correct")}) == 1 else None
    files = sources.submission.texts
    fixed = with_correction(m, files[m["file"]])
    if not fixed:
        return None
    still = web_facts.missing(dict(files, **{m["file"]: fixed}))
    if any(f'"{name}"' in row for name in re.findall(r"[\"'][#.]?([\w-]+)[\"']", m["wrote"]) for row in web_facts.missing(files) if row in still and " looks for " in row):
        return False  # the line looks for a name that no page has, and with the correction it still does
    if web_facts.bare(m["file"], fixed) == web_facts.bare(m["file"], files[m["file"]]):
        return False  # only a comment, a space or a sign that no browser needs
    for faults in (lambda f: web_facts.errors(m["file"], f[m["file"]]), web_facts.missing):
        before, after = len(faults(files)), len(faults(dict(files, **{m["file"]: fixed})))
        if before != after:
            return True if after < before and near_name(m["wrote"], m["correct"]) else None if after < before else False
    return None


WORDS = dict(zip("one two three four five six seven eight nine ten eleven twelve".split(), range(1, 13)))
DENIES = re.compile(r"\b(?:this|it|line|code) is (?:actually |already )?(?:correct|right)\b|\bif the intended\b", re.I)


def foreign_number(m, question):
    """The correction only changes a number into one that the question never names. Seen in real pages: a discount of 10% "must be 5%"."""
    a, b = (DIGITS.sub("#", squeezed(m[k])) for k in ("wrote", "correct"))
    if a != b:
        return False
    text = re.sub(r"(?m)^\s*\d+(?:[.)]|\s{2,})|\bpage\s+\d+|-+ *manual page \d+ *-+", " ", question, flags=re.I)  # a number at the start of a line only counts the lines
    known = {float(n) for n in re.findall(r"(?<![\w.])\d+(?:\.\d+)?(?![\w]*\.\d)", text)} | {float(n) for w, n in WORDS.items() if re.search(rf"\b{w}\b", text, re.I)}
    known |= {n * k for n in known for k in (1000, 100, .01, 60, 3600)} | {60., 100., 1000.}  # seconds, minutes and per cent
    return any(abs(x - y) > 1 and not any(abs(y - n) < 1e-9 for n in known) for x, y in zip(*([float(n) for n in DIGITS.findall(m[k])] for k in ("wrote", "correct"))))


def picture(m):
    """Only the address or the description of a picture changes. A browser reads "images\\a.jpeg" like "images/a.jpeg", and the pictures are not uploaded, so nobody can
    know their real names here. The model wrote: "You have a backslash in the image path. This breaks the image loading." """
    def rest(text):
        text = re.sub(r"<img\b[^>]*>?", lambda t: re.sub(r"""\b(?:src|alt)\s*=\s*(?:"[^"]*"+|'[^']*'+)""", "", t[0]), text, flags=re.I)
        return squeezed(re.sub(r""""[^"\n]*"|'[^'\n]*'""", "", text))
    return "<img" in m["wrote"].lower() and "<img" in m["correct"].lower() and rest(m["wrote"]) == rest(m["correct"])


def settled(m, sources, question):
    """by_code, and what no look has to answer."""
    if not LAST_LOOK and picture(m):
        return False
    if DENIES.search(m["why"]) or foreign_number(m, question["text"]):
        return False
    if re.fullmatch(r"(?:\s*</[\w-]+\s*>)+\s*", m["wrote"]) and re.search(r"<[a-z]", m["correct"], re.I):
        return False  # a closing tag does not become an opening one. What is wrong with it, code says itself (stray)
    return by_code(m, sources)


def stray(text, line, what):
    """(line, wrote, correct, why) for a closing tag without an opening one, written by code. None when nobody can know where the opening tag belongs."""
    tag, rows = re.match(r"</([\w-]+)> closes nothing", what), text.splitlines()
    if not tag or not 0 < line <= len(rows):
        return None
    tag = tag[1]
    if not re.search(rf"<{tag}\b", text, re.I) and tag in ("html", "head", "body"):
        first = next((i for i, r in enumerate(rows, 1) if re.match(r"\s*<!doctype html[^>]*>\s*$", r, re.I)), None)
        return (first, rows[first - 1], rows[first - 1] + "\n<html>", "The page has </html> at its end, but the opening tag <html> is missing.") if first and tag == "html" else None
    row = rows[line - 1]
    for hit in reversed(list(re.finditer(rf"</{tag}\s*>", row, re.I))):
        return line, row, (row[:hit.start()] + row[hit.end():]).rstrip(), f"This </{tag}> closes nothing, because no <{tag}> is open here. Delete it, or open the tag before it."
    return None


def versions(claims, text, turned=None):
    """(text with a mark in place of each line, the two versions, which one is the student's). The model must not know who wrote which."""
    listed, mine = [], {}
    for i, m in enumerate(claims, 1):
        blank = with_correction(dict(m, correct=f"[LINE {i}]"), text)
        text = blank or text  # the lines of two claims can overlap. Then the text keeps the student's line
        first = int(hashlib.sha256(squeezed(m["wrote"] + m["correct"]).encode()).hexdigest(), 16) % 2 == bool(turned and turned[i - 1])
        mine[i] = "a" if first else "b"
        listed.append(dict(id=i, A=m["wrote"] if first else m["correct"], B=m["correct"] if first else m["wrote"]))
    return text, listed, mine


def web_claims(found, place, q, sources):
    """The reported mistakes with their place, each one once. The rules of V2.1 about style are for Python programs."""
    kept, seen = [], set()
    for m in found:
        m = narrow(dict(requoted(m), place="record" if place == "record" else "file", ocr_doubt=place == "record" and m["ocr_doubt"]))
        there = sources.locate(m, q)
        m["kind"] = web_kind(m)
        key = m["page"], m["file"], squeezed(m["wrote"])
        if there and not same_text(m) and key not in seen:
            seen.add(key)
            kept.append(m)
    return kept[:CLAIMS]


def exchanged(claims, files):
    """Two claims that only change places ("show the book" and "not found" stand in the wrong branches) are one mistake. Each of them alone helps nothing,
    so a look at one line refuted both. They become one claim with all the lines from the first to the second."""
    def core(text):
        return re.sub(r"^\s*return\b|;\s*$|\s", "", text.strip())
    for a in claims:
        for b in claims:
            if a is b or {a["place"], b["place"]} != {"file"} or a["file"] != b["file"] or a["file"] not in files or "\n" in (a["wrote"] + b["wrote"]).strip("\n"):
                continue
            if core(a["wrote"]) != core(b["correct"]) or core(b["wrote"]) != core(a["correct"]) or core(a["wrote"]) == core(b["wrote"]):
                continue
            rows = files[a["file"]].splitlines()
            at = [[i for i, r in enumerate(rows) if r.strip() == m["wrote"].strip()] for m in (a, b)]
            if len(at[0]) != 1 or len(at[1]) != 1 or not 0 < at[1][0] - at[0][0] < 5:
                continue
            (first,), (last,) = at
            new = [*rows[first:last + 1]]
            for m, i in ((a, 0), (b, -1)):
                new[i] = re.match(r"\s*", new[i])[0] + m["correct"].strip()
            one = dict(a, wrote="\n".join(rows[first:last + 1]), correct="\n".join(new), why=a["why"] if len(a["why"]) >= len(b["why"]) else b["why"])
            return [one if m is a else m for m in claims if m is not b]
    return claims


def near_name(before, after):
    """A corrected name must look like the name of the student. Another name of the page also "exists", but that would be a guess."""
    old, new = (set(re.findall(r"[A-Za-z_][\w-]*", t)) for t in (before, after))
    return all(difflib.get_close_matches(n, old - new, 1, .5) for n in new - old) if old - new else True


def fewer(files, name, fixed):
    """Does the corrected file remove a fault that code sees, without a new one?"""
    after = dict(files, **{name: fixed})
    was, now = len(web_facts.errors(name, files[name])), len(web_facts.errors(name, fixed))
    return now <= was and now + len(web_facts.missing(after)) < was + len(web_facts.missing(files))


def hopeless(what, files):
    """The script looks for a name, and no page has one that is like it. Then no change of this line can be more than a guess, and faculty looks."""
    missed = re.search(r"looks for the (id|class) \"([^\"]+)\"", what)
    pages = [web_facts.Page(t) for n, t in files.items() if n.lower().endswith((".html", ".htm"))]
    return bool(missed) and not difflib.get_close_matches(missed[2], {n for p in pages for n in (p.ids if missed[1] == "id" else p.classes)}, 1, .5)


def named_by_code(client, found, q, sources, log, guard, most=2):
    """Faults that code sees in the uploaded files and that no proven mistake explains: one small question each for the line. Code checks the answer.

    Returns (mistakes that remove their fault, whether one stays without a line)."""
    schema, mistakes, asked = asset("web_error_schema.json"), [], 0
    files = dict(sources.submission.texts)
    names = [n for n in q["files"] if n in files] or list(files)
    for m in found:
        if m.get("real") and m["file"] in files:
            files[m["file"]] = with_correction(m, files[m["file"]]) or files[m["file"]]
    given_up, strays = set(), {}

    def faults():
        ours = web_facts.missing({n: files[n] for n in names})  # of this question, and not solved by a file of another one
        return [(n, *e) for n in names for e in web_facts.errors(n, files[n])] + [(*(web_facts.where(r, files) or (None, 0)), r) for r in web_facts.missing(files) if r in ours]

    while (left := [f for f in faults() if f[2] not in given_up]) and asked < most:
        asked += 1
        name, line, what = left[0]
        if name is None or hopeless(what, files):
            given_up.add(what)
            asked -= 1
            continue
        text = files[name]
        rows = text.splitlines()
        if "closes nothing" in what:  # code knows the answer, no question is needed
            asked -= 1
            ours = stray(text, line, what)
            fixed = ours and "\n".join([*rows[:ours[0] - 1], *([ours[2]] if ours[2].strip() else []), *rows[ours[0]:]])
            if not ours or not fewer(files, name, fixed):
                given_up.add(what)
                continue
            files[name] = fixed
            if same := strays.get((name, what)):  # one remark for all tags of this kind
                same["count"] += 1
                same["of"]["why"] = f"{same['why']} The page has {same['count']} such tags."
                continue
            mistakes.append(dict(wrote=ours[1], correct=ours[2], why=ours[3], kind="code", ocr_doubt=False, place="file", page=None, cell_index=None, file=name, real=True))
            strays[name, what] = dict(of=mistakes[-1], why=ours[3], count=1)
            continue
        part = "\n".join(f"{i:4} | {r}" for i, r in enumerate(rows, 1) if line - 25 <= i <= line + 8)
        request = (f"<error>\n{name}, line {line}: {what}\n</error>\n\n<part>\n{OUR_TAGS.sub('&lt;', part)}\n</part>\n\n"
                   f"<output_schema>\n{compact(schema)}\n</output_schema>\n")

        def changed(answer):
            return "\n".join([*rows[:answer["line"] - 1], *NUMBER.sub("", answer["correct"]).splitlines(), *rows[answer["line"]:]])

        def check(answer):
            wrong = errors_of(answer, schema)
            if wrong:
                return wrong
            if answer["line"] <= len(rows):
                old, new = rows[answer["line"] - 1], NUMBER.sub("", answer["correct"])
                if fewer(files, name, changed(answer)) and not switched_off(dict(wrote=old, correct=new)) and ("looks for" not in what or near_name(old, new)):
                    return []
            return ["the program read the file again with your line, and the error is still there, or the line does nothing any more. Find the line that causes it."]
        try:
            answer = ask(client, asset("web_error.md"), request, schema, check, log("line_repair"), guard, None, 1024, retries=1)
        except Review:
            given_up.add(what)
            continue
        at = answer["line"] - 1
        first = max(0, at - 1) if len(squeezed(rows[at])) < 6 else at  # a lone bracket says nothing without the line above it
        mistakes.append(dict(wrote="\n".join(rows[first:at + 1]), correct="\n".join([*rows[first:at], NUMBER.sub("", answer["correct"])]),
                             why=PLAIN_WHY if unfit(answer["why"]) else answer["why"], kind="code", ocr_doubt=False, place="file", page=None,
                             cell_index=None, file=name, real=True))
        files[name] = changed(answer)
    return mistakes, bool(faults())


def better(client, m, fails, question, goal, text, known, log, guard):
    """The line is wrong, but its correction does not help either: one small question for another correction. True when there is one."""
    schema = asset("web_line_schema.json")
    wrong = compact(dict(line=m["wrote"], fails=fails, did_not_help=m["correct"]))
    request = program_text(question, goal, text, known, schema).replace("<output_schema>", f"<wrong>\n{OUR_TAGS.sub('&lt;', wrong)}\n</wrong>\n\n<output_schema>", 1)

    def check(answer):
        found = errors_of(answer, schema)
        if found:
            return found
        new = dict(m, correct=answer["correct"])
        return ["this line does the same as the student's line or as the correction that did not help, or it does nothing. Write another one."] if (
            squeezed(new["correct"]) in (squeezed(m["wrote"]), squeezed(m["correct"])) or switched_off(new)) else []
    try:
        answer = ask(client, asset("web_line.md"), request, schema, check, log("line_repair"), guard, None, 1024, retries=1)
    except Review:
        return False
    m.update(correct=answer["correct"], why=PLAIN_WHY if unfit(answer["why"]) else answer["why"])
    return True


def second_opinion(client, prompts, schemas, question, goal, text, first, failed, place, q, sources, log, guard):
    """The mistakes that the program test of V2.2 finds, when the web test proves none. Each question finds mistakes that the other one overlooks: of 57
    planted ones the web test alone found 40, the other test alone 30, and both together 49. One test and at most two looks, and no other round.

    first: what the web test reported. When both tests report the same correction and the look tried a case in which both versions work, the look has
    decided nothing, and the two tests agree.
    failed: what the web test wrote about the tasks that it saw fail."""
    schema = schemas["program_test_schema"]
    try:
        answer = ask_test(client, prompts["program_test"], program_text(question, goal, text, facts(text, False, True), schema), schema, text, lambda a: [],
                          log("program_test"), guard)
    except Review:
        return []
    found = [m for m in exchanged(web_claims([whole_line(narrow(m), text) for m in answer["mistakes"]], place, q, sources), sources.submission.texts)
             if m["kind"] != "spelling"]
    same = {(squeezed(m["wrote"]), squeezed(m["correct"])) for m in first}
    for m in found:
        m["real"] = settled(m, sources, question)
    quiet = all(same_result(t["student"], t["wanted"]) for t in answer["tries"])
    if quiet:
        for m in found:  # every try went well. Then the web test must have named this very line in a task that fails. In real submissions all other claims were wrong
            if squeezed(m["wrote"]).rstrip("{;") not in squeezed(failed):
                m["real"] = m["real"] or False
    for turned in (False, True):  # more than one mistake, or one that only the web test saw: each one must pass the look from both sides
        claims = [m for m in found if m["real"] is None] if not turned else [m for m in found if m.pop("seen_once", False) and m["real"]]
        if not claims or turned and not quiet and sum(bool(m["real"]) for m in found) < 2:
            break
        hidden, listed, mine = versions(claims, text, [turned] * len(claims))
        looks = joint(client, "web_look", question, goal, hidden, listed, "", log, guard, "versions")
        for i, m in enumerate(claims, 1):
            m["real"] = bool(looks) and not looks[i][f"{mine[i]}_works"] and looks[i][f"{'b' if mine[i] == 'a' else 'a'}_works"]
            m["seen_once"] = not turned and m["real"]
            if looks and not turned and looks[i]["a_works"] and looks[i]["b_works"] and (squeezed(m["wrote"]), squeezed(m["correct"])) in same:
                m["real"] = True
    for m in found:
        m.pop("seen_once", None)
    return [m for m in found if m["real"]]


def web_test(client, prompts, schemas, question, goal, place, q, sources, log, guard):
    text = sources.work(place, q)
    names = [n for n in q["files"] if n in sources.submission.texts] or list(sources.submission.texts)
    known = "\n".join(web_facts.facts({n: sources.submission.texts[n] for n in names})) if place == "upload" else ""
    schema = asset("web_test_schema.json")
    try:
        answer = ask_test(client, asset("web_test.md"), program_text(question, goal, text, known, schema), schema, text, lambda a: [],
                          log("program_test"), guard)
    except Review:  # one program must not hold back the whole submission
        return [], [], True
    found = web_claims([whole_line(narrow(m), text) for m in answer["mistakes"]], place, q, sources)
    found = exchanged(found, sources.submission.texts)
    for m in found:
        if m["kind"] != "spelling":
            m["real"] = settled(m, sources, question)
    open_, unsure, repaired = [m for m in found if "real" in m and m["real"] is None], False, []
    long = len(text) + len(known) > LONG
    broken = []
    for think in (False, True):
        if think:
            # The test saw a task fail, and the look refuted the line that it blamed. One of the two is wrong: the model looks once more, with time to
            # think and with the two versions the other way round. Not when the proven mistakes are enough for the tasks that failed.
            enough = sum(not t["works"] for t in answer["tasks"]) <= sum(bool(m.get("real")) and m["kind"] != "spelling" for m in found)
            open_ = repaired if enough else [m for m in open_ if not m.get("real")]
            if long:
                unsure = unsure or bool(open_)  # nobody can prove more here. Faculty looks
                break
        if open_:
            hidden, listed, mine = versions(open_, text, [think] * len(open_))
            looks = joint(client, "web_look", question, goal, hidden, listed, known, log, guard, "versions", think and LAST_LOOK)
            unsure = looks is None
            for i, m in enumerate(open_, 1):
                other = "b" if mine[i] == "a" else "a"
                m["real"] = bool(looks) and not looks[i][f"{mine[i]}_works"] and looks[i][f"{other}_works"]
                m["turned"] = think
                if looks and not think and not looks[i][f"{mine[i]}_works"] and not m["real"]:
                    broken.append(m)
                    if not long and len(repaired) < 2 and better(client, m, looks[i][f"{mine[i]}_steps"], question, goal, text, known, log, guard):
                        repaired.append(m)
    # A page that fails makes the model blame its right lines as well. So when a page has more than one mistake, each one that only the model proved must
    # pass a second look with the two versions the other way round.
    voted = [m for m in found if m.get("turned") is not None and m["real"]]
    if voted and sum(bool(m.get("real")) and m["kind"] != "spelling" for m in found) > 1:
        hidden, listed, mine = versions(voted, text, [not m["turned"] for m in voted])
        looks = joint(client, "web_look", question, goal, hidden, listed, known, log, guard, "versions")
        for i, m in enumerate(voted, 1):
            m["real"] = bool(looks) and not looks[i][f"{mine[i]}_works"] and looks[i][f"{'b' if mine[i] == 'a' else 'a'}_works"]
            unsure = unsure or not m["real"]
    for m in found:
        m.pop("turned", None)
    unsure = unsure or any(not m["real"] for m in broken)  # the line fails, and nobody found a correction that works. Faculty looks
    for m in found:
        if place == "record" and m.get("real") and not same_line(sources.uploaded, m["wrote"]):
            m["ocr_doubt"] = True  # one reading of handwriting cannot prove a sign in a tag. Faculty compares it with the page
    if place == "upload":
        more, left = named_by_code(client, found, q, sources, log, guard)
        proven_ = [(m["file"], squeezed(m["wrote"])) for m in found if m.get("real") and m["kind"] != "spelling"]
        more = [m for m in more if not any(m["file"] == f and (w in squeezed(m["wrote"]) or squeezed(m["wrote"]) in w) for f, w in proven_)]  # one mistake, one entry
        have = {(m["file"], squeezed(m["wrote"])) for m in more}
        found, unsure = [m for m in found if (m["file"], squeezed(m["wrote"])) not in have] + more, unsure or left
        if not any(m.get("real") and m["kind"] != "spelling" for m in found):
            other = second_opinion(client, prompts, schemas, question, goal, text, found, " ".join(t["steps"] for t in answer["tasks"] if not t["works"]), place, q,
                                   sources, log, guard)
            have = {(m["file"], squeezed(m["wrote"])) for m in other}
            found = [m for m in found if (m["file"], squeezed(m["wrote"])) not in have] + other
    return found, [], unsure or not any(m.get("real") for m in found) and any(not t["works"] for t in answer["tasks"])


# ---- programs with a result ----

def proven(look, label):
    return label and look["label_wrong"] or any(
        not same_result(t["student"], t["wanted"]) and same_result(t["corrected"], t["wanted"]) for t in look["tries"])


TEXTS = r"(\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])*')"
REMARK = {True: re.compile(TEXTS + r"|#[^\n]*"), False: re.compile(TEXTS + r"|//[^\n]*|/\*.*?\*/", re.S)}


def without_remarks(m, python):
    """A correction must not bring a comment that the student did not write. When only that was new, nothing is corrected."""
    def plain(text):
        return REMARK[python].sub(lambda x: x[1] or "", text)
    left = "\n".join(r.rstrip() for r in plain(m["correct"]).splitlines() if r.strip())
    if left and plain(m["correct"]) != m["correct"] and plain(m["wrote"]) == m["wrote"]:
        m["correct"] = left
    return m


def result_test(client, prompts, schemas, question, goal, place, q, sources, python, log, guard):
    written, original, schema = sources.work(place, q), sources.code(place, q), schemas["program_test_schema"]
    good, failed, held, waiting, first_wrong, passed, holes, answer = [], [], [], [], None, False, [], dict(tries=[], mistakes=[])

    def corrected(code, but=None):
        for m in good:
            if m is not but:
                code = with_correction(m, code) or code
        return code

    def branches(m, code):
        """Python knows inputs for which the corrected condition takes another branch. Then only one question is left: which branch does the question want?
        The model is not told which one the student wrote. True when this settled the claim."""
        fixed = with_correction(m, code) if m["kind"] == "code" else None
        rows = (changed_branches(code, fixed) or [])[:3] if fixed else []
        if not rows:
            return False
        hidden, _, mine = versions([m], code)
        listed = [dict(id=i, input=a, **({"A": b, "B": c} if mine[1] == "a" else {"A": c, "B": b})) for i, (a, b, c) in enumerate(rows, 1)]
        looks = joint(client, "branch_look", question, goal, without_outputs(hidden), listed, "", log, guard, "branches")
        if looks and not any(looks[i]["a_right"] != looks[i]["b_right"] for i in looks):
            return False  # A and B are the two branches of one condition, so exactly one is right. This answer decides nothing, and the values are tested
        if looks:
            other = "b" if mine[1] == "a" else "a"
            m["real"] = all(looks[i][f"{other}_right"] for i in looks) and any(not looks[i][f"{mine[1]}_right"] for i in looks)
        return bool(looks)

    def look(claims, think=False, code=original):
        """Decide these claims in one request. The student's own program is tested, without the other corrections."""
        if not think:
            claims = [m for m in claims if not branches(m, code)]
            if not claims:
                return
        known, extra = facts(code, python, place == "upload"), []
        for i, m in enumerate(claims, 1):
            fixed = with_correction(m, code)
            rows = fixed and changed_branches(code, fixed)
            if rows:
                extra.append(f"Claim {i}: only here the corrected line changes something. Use these inputs: " + "; ".join(
                    f"{a}: the student's program goes to {b}, with the corrected line it goes to {c}" for a, b, c in rows[:4]))
        text = without_outputs(code) if code != original else written if any(m["kind"] == "output" for m in claims) else (
            without_outputs(written) if place == "record" else original)
        listed = [dict(id=i, **{k: m[k] for k in ("wrote", "correct", "why")}) for i, m in enumerate(claims, 1)]
        looks = joint(client, "joint_look", question, goal, text, listed, "\n".join([known, *extra]).strip(), log, guard, think=think)
        for i, m in enumerate(claims, 1):
            m["real"] = bool(looks) and proven(looks[i], m["kind"] == "output")
        if think or code != original:
            return
        if LAST_LOOK and wrong and not any(m["real"] for m in claims):
            look(claims, True)  # the test saw a wrong result, and this look refuted every line that it blamed. Once more, with time to think
        # Two corrections can each repair the same mistake. With the first one in place, is the other one still needed?
        shown = [m for m in claims if m["real"] and m["kind"] == "code"]
        if len(shown) > 1 and (fixed := with_correction(shown[0], original)):
            look(shown[1:], code=fixed)

    def problems(code):
        return gaps(code, question["text"]) + (conversion_gaps(code, question["text"]) + open_lines(code) if python else [])

    for round_ in range(ROUNDS):
        code = corrected(original)
        text = without_outputs(code) if good else written  # the student's outputs belong to the uncorrected program
        holes = problems(code)
        request = program_text(question, goal, text, facts(code, python, place == "upload"), schema)
        if failed:
            request += ("\nAn earlier test reported these corrections, but with real values they did not give the wanted result or changed nothing. "
                        "Do not report them again. Find the real mistake, or return an empty list when there is none:\n"
                        + compact([{k: m[k] for k in ("wrote", "correct")} for m in failed]) + "\n")

        def more(a):
            found = [f"with input {off['input'][:60]!r} you wrote that the program gives {off['student'][:60]!r} and the question wants "
                     f"{off['wanted'][:60]!r}. Report the line that causes this, or correct your try."] if (off := disagreement(a)) else []
            if not good and not a["mistakes"] and only_known_inputs(a, text):
                found.append("every input in tries is already in the student's text, and the output that the student wrote there can be wrong. Use three "
                             "new inputs, and calculate each step yourself.")
            return found + gap_errors(a, holes) + rounding_errors(a, question["text"])
        try:
            answer = ask_test(client, prompts["program_test"], request, schema, text, more, log("program_test"), guard)
        except Review:  # one program must not hold back the whole submission. Faculty checks this question
            answer, first_wrong = dict(tries=[], mistakes=[]), True
            break
        wrong = any(not same_result(t["student"], t["wanted"]) for t in answer["tries"])
        first_wrong = wrong if first_wrong is None else first_wrong
        ours = {squeezed(r) for m in good for r in (m["correct"], *quoted(m["correct"]))}
        fresh = [n for m in answer["mistakes"] if not only_rounds(m, question["text"]) and squeezed((n := whole_line(narrow(without_remarks(m, python)), text))["wrote"]) not in ours]
        found, missing = cleaned(fresh, place, q, sources)
        before = {(squeezed(m["wrote"]), squeezed(m["correct"])) for m in good + failed}
        found = [m for m in found if (squeezed(m["wrote"]), squeezed(m["correct"])) not in before]
        held += missing
        if waiting and not wrong and not found and not ours & {squeezed(m["wrote"]) for m in answer["mistakes"]}:
            for m in waiting:
                m["real"] = True  # the student's program gave a wrong result, and the corrected copy passes
            waiting = []
        for m in found:
            if m["kind"] == "spelling":
                continue
            fixed = with_correction(m, code) if m["kind"] == "code" else None
            m["real"] = confirmed(m, sources)
            if m["real"] is None and fixed and changed_branches(code, fixed) == []:
                m["real"] = False  # the corrected condition leads to the same branch for every input
        open_ = waiting + [m for m in found if "real" in m and m["real"] is None]
        good += [m for m in found if m.get("real") is not False]
        failed += [m for m in found if m.get("real") is False]
        if len(open_) == 1 and not waiting and wrong and open_[0]["kind"] == "code" and with_correction(open_[0], original) and round_ + 1 < ROUNDS:
            waiting = open_  # the test of the corrected copy decides
        elif open_:
            look(open_[:CLAIMS])
            waiting = []
            failed += [m for m in good if m.get("real") is False]
            good = [m for m in good if m.get("real") is not False]
        if not found:
            passed = not wrong and not holes
            break
        if all(m["kind"] == "spelling" for m in good) and not failed:
            break
    if waiting:
        look(waiting)
        failed += [m for m in good if m.get("real") is False]
        good = [m for m in good if m.get("real") is not False]
    left = [m for m in good if m.get("real", True) is None]  # more claims than one look can hold
    failed, good = failed + [dict(m, real=False) for m in left], [m for m in good if m not in left]
    good = without_idle(good, original)
    if not passed:
        for m in good:
            if m["kind"] != "spelling" and not confirmed(m, sources):
                m["unproven"] = True
    refuted = {(squeezed(m["wrote"]), squeezed(m["correct"])): m for m in failed}
    return good + list(refuted.values()), held, (bool(first_wrong and not good) or any(m.get("unproven") for m in good) or bool(holes)
                                                 or disagreement(answer) is not None)


def tester(client, prompts, schemas, question, goal, place, q, sources, python, log, guard):
    """Takes the place of feedback.test_program: (mistakes, held mistakes, whether faculty must look)."""
    if sources.language == "web_technologies_lab":
        return web_test(client, prompts, schemas, question, goal, place, q, sources, log, guard)
    return result_test(client, prompts, schemas, question, goal, place, q, sources, python, log, guard)
