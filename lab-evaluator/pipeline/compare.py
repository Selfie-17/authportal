"""Put each saved program output beside the record lines that report an output.

For faculty only. No model is used and no mark changes. "Same values" needs a record line that
names the program and shows exactly its values. Anything less is "check" or "not compared".
"""
import html
import re

SAME, CHECK, SKIPPED = "same values", "check", "not compared"
OTHER = "other test values"  # V2.1: normal, not a mismatch
SHOWN_LINES, SHOWN_CHARS, SHOWN_LEFT = 12, 300, 15

TOKEN = re.compile(r"(?<![\w.])-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|\d+(?:\.\d+)?|[^\W\d_]+")
SAYS_OUTPUT = re.compile(r"\b(outputs?|results?|prints?|printed|displays?|displayed|returns?|returned|answer)\b", re.I)
MARK = re.compile(SAYS_OUTPUT.pattern + r"|[=:]|\b(?:is|are|gives?|gave)\b", re.I)
HEADING = re.compile(r"^\W*(?:(?:sample|program|expected|the|final)\s+)*(?:outputs?|results?)\b[^\w]*$", re.I)
SECTION = re.compile(r"^\W*(?:aim|algorithm|procedure|program|code|conclusion|observations?|theory|question|q|exp\w*|steps?)\b", re.I)
NOT_OUTPUT = re.compile(r"^\W*(?:aim|algorithm|procedure|theory|steps?)\b", re.I)  # these lines describe, they do not report
# Numbers that label something. They are not output.
LABEL = re.compile(r"\b(?:q|question|exp|experiment|ex|step|page|program|problem|task|cell|no|row)\b[.\s]*(?:no\b[.\s]*)?\d+(?:\s*\([a-z]\))?", re.I)
LIST_NUMBER = re.compile(r"^\s*\(?\d+[.)](?=\s)")
CALL = re.compile(r"\w+\s*\([^()]*\)")
OURS = re.compile(r"^\[(?:image/\S+ output saved in the notebook\..*|the same output is also saved as \S+)\]$|^\[\w+/\S+\]$")
OBJECT = re.compile(r"<[^<>]*(?:Figure|Axes|\bat 0x[0-9a-fA-F]+)[^<>]*>")
VERBS = {"is", "get", "find", "calc", "calculate", "compute", "check", "count", "print", "show", "display", "make", "do", "to",
         "has", "my", "the", "of", "a", "an", "and"}
COMMON = {"print", "len", "range", "int", "str", "float", "list", "dict", "set", "tuple", "input", "round", "sorted", "sum", "min",
          "max", "abs", "type", "map", "zip", "enumerate", "format", "open", "bool", "main", "init", "self", "super", "join",
          "output", "result", "results", "value", "values", "text", "num", "number", "numbers", "item", "items", "data", "end", "sep"}


def norm(token):
    """77 and 77.0 are the same value. Words keep their capitals."""
    try:
        return float(token)
    except ValueError:
        return token


def tokens(text):
    # float("nan") and float("inf") are words here
    return [norm(t) if any(c.isdigit() for c in t) else t for t in TOKEN.findall(text)]


def numbers(items):
    return [t for t in items if isinstance(t, float)]


def written(token):
    if not isinstance(token, float):
        return token
    return str(int(token)) if token.is_integer() and abs(token) < 1e15 else repr(token)


def in_order(wanted, found):
    rest = iter(found)
    return all(any(w == f for f in rest) for w in wanted)


def plain(text):
    text = re.sub(r"</(?:tr|p|div|li|h\d)>|<br\s*/?>", "\n", text, flags=re.I)
    text = html.unescape(re.sub(r"</?[a-zA-Z][^<>]*>", " ", text))
    return text.replace("$", " ").replace("\\_", "_").replace("\u2212", "-")


def record_lines(transcription):
    """Every line as dict(page, text, output). output: it is under or on a line that says output."""
    rows = []
    for section in transcription["sections"]:
        inside = describes = False
        for line in plain(section["text"]).split("\n"):
            if not line.strip():
                inside = describes = False
                continue
            heading = bool(HEADING.match(line))
            if not heading and SECTION.match(line):
                inside = False
            if NOT_OUTPUT.match(line):
                describes = True  # only keeps algorithm steps out of the list of other lines
            elif heading or SECTION.match(line) or SAYS_OUTPUT.match(line.strip()):
                describes = False
            rows.append(dict(page=section["pages"][0], text=" ".join(line.split()),
                             plain=bool(NOT_OUTPUT.match(line)), describes=describes,
                             output=not heading and not NOT_OUTPUT.match(line) and (inside or bool(SAYS_OUTPUT.search(line)))))
            inside = inside or heading
    return rows


def names_in(source):
    """Words a student would use for this program: functions it defines or calls, and variables it prints."""
    code = re.sub(r"#.*", "", source)
    code = re.sub(r"'''.*?'''|\"\"\".*?\"\"\"|'[^'\n]*'|\"[^\"\n]*\"", " ", code, flags=re.S)
    found = re.findall(r"\b(?:def|class)\s+(\w+)", code) + re.findall(r"(?<![.\w])(\w+)\s*\(", code)
    for inner in re.findall(r"\bprint\s*\((.*)\)", code):
        while CALL.search(inner):  # in print(average(marks)) the program is average, not marks
            inner = CALL.sub(" ", inner)
        found += re.findall(r"(?<![.\w])([^\W\d]\w*)\b(?!\s*\()", inner)
    last = [r for r in code.splitlines() if r.strip()][-1:]
    found += [last[0].strip()] if last and re.fullmatch(r"\s*[^\W\d]\w*\s*", last[0]) else []
    patterns = []
    for name in dict.fromkeys(found):
        words = [w.lower() for w in re.findall(r"[A-Z]?[a-z]+|[A-Z]+(?![a-z])", name)]
        if name.lower() in COMMON or not words:
            continue
        kept = [w for w in words if w not in VERBS | COMMON and len(w) > 2] or [w for w in words if len(w) > 3]
        if kept and not (len(kept) == 1 and kept[0] in COMMON):
            patterns.append([re.compile(rf"(?<![^\W_]){re.escape(w[:-1] if w.endswith('s') and len(w) > 4 else w)}", re.I) for w in kept])
    return patterns


def mentions(patterns, text):
    """Where the first program name in this line ends, or None."""
    ends = []
    for words in patterns:
        hits = [w.search(text) for w in words]
        if all(hits):
            ends.append(max(h.end() for h in hits))
    return min(ends) if ends else None


def value_part(text, after=0):
    """The text after the first =, : or "output is" that follows the program name."""
    mark = MARK.search(text, after) or MARK.search(text)
    return CALL.sub(" ", LABEL.sub(" ", text[mark.end():] if mark else LIST_NUMBER.sub(" ", text)))


def verdict(wanted, given):
    """Compare one record line. Return (same, reason)."""
    missing = [t for t in dict.fromkeys(wanted) if t not in given]
    if missing:
        shown = ", ".join(map(written, missing[:6]))
        return False, f"{shown}{f' and {len(missing) - 6} more' if len(missing) > 6 else ''} not found in the record line"
    if not in_order(wanted, given):
        return False, "the same values are in a different order"
    extra = [t for t in dict.fromkeys(numbers(given)) if t not in wanted]
    if extra:
        return False, f"the record line also shows {', '.join(map(written, extra[:6]))}"
    return True, ""


def clip(text):
    return text if len(text) <= SHOWN_CHARS else text[:SHOWN_CHARS] + f" [... {len(text) - SHOWN_CHARS} more characters on this page]"


def compare_cell(where, source, outputs, record):
    row = dict(where=where, saved=[], more=0, record=[], record_more=0, status=SKIPPED, reason="", used=[])
    texts = ["\n".join(r for r in OBJECT.sub("", text).splitlines() if not OURS.match(r)) for _, text, _ in outputs]
    pictures = any(hidden for _, _, hidden in outputs)
    saved = [r.rstrip() for t in texts for r in t.splitlines() if r.strip()]
    if not saved:
        return dict(row, reason="the saved output is a picture" if pictures else "no saved output")
    row.update(saved=[clip(r) for r in saved[:SHOWN_LINES]], more=max(0, len(saved) - SHOWN_LINES))
    wanted = tokens("\n".join(saved))
    if any(kind == "error" for kind, _, _ in outputs):
        return dict(row, status=CHECK, reason="the saved output is an error message")
    if not wanted:
        return dict(row, reason="the output has no words or numbers")

    names, linked = names_in(source), []
    for i, line in enumerate(record):
        end = mentions(names, line["text"])
        if end is None or line["plain"]:
            continue
        named_value = re.search(r"[=:]|\b(?:is|gives?|gave)\b", line["text"][end:], re.I)
        if not (line["output"] or named_value and re.search(r"[=:]", line["text"][end:end + 30])):
            continue
        given = tokens(value_part(line["text"], end))
        # A line that carries no value, such as "average = total / n", reports no output.
        if numbers(given) if numbers(wanted) else given:
            linked.append((i, given))
    if linked:
        results = [verdict(wanted, given) for _, given in linked]
        if len(wanted) > 1 and not all(ok for ok, _ in results):
            # An output of several lines may be copied over several lines of one output block.
            first, last = linked[0][0], linked[-1][0]
            while last + 1 < len(record) and record[last + 1]["output"] and record[last + 1]["page"] == record[last]["page"] \
                    and mentions(names, record[last + 1]["text"]) is None and last + 1 - first < len(saved):
                last += 1
            if last - first < max(len(saved), 1):
                whole = [t for i in range(first, last + 1) for t in tokens(value_part(record[i]["text"]) if i == first else record[i]["text"])]
                joined = verdict(wanted, whole)
                if joined[0]:
                    results, linked = [joined], [(i, None) for i in range(first, last + 1)]
        bad = [reason for ok, reason in results if not ok]
        row.update(status=CHECK if bad else SAME, reason=bad[0] if bad else "", used=[i for i, _ in linked])
        if bad and len(bad) < len(results):
            row["reason"] = f"record lines disagree: {bad[0]}"
    else:
        near = [i for i, line in enumerate(record) if line["output"] and verdict(wanted, tokens(value_part(line["text"])))[0]]
        row.update(status=CHECK, used=near[:3], reason="these values are on an output line that does not name this program" if near
                   else "no record line found for this program")
    if row["status"] == SAME and any(not tokens(r) for r in saved):
        row.update(status=CHECK, reason="words and numbers are the same, but lines of symbols are not compared")
    row["record"] = [dict(page=record[i]["page"], text=clip(record[i]["text"])) for i in row["used"][:5]]
    row["record_more"] = max(0, len(row["used"]) - 5)
    return row


def compare(submission, transcription, same_values=True):
    """Return dict(rows, counts, left, left_more). Nothing here is sent to the model or to the student."""
    record, rows = record_lines(transcription), []
    several = len(submission.cells) > 1
    for (name, index), (kind, source) in submission.sources.items():
        if kind == "code" and source.strip():
            where = f"{name} cell {index}" if several else f"cell {index}"
            rows.append(compare_cell(where, source, submission.outputs[name, index], record))
    for name in submission.files:
        suffix = "." + name.rsplit(".", 1)[-1] if "." in name.rsplit("/", 1)[-1] else "source"
        rows.append(dict(where=name, saved=[], more=0, record=[], record_more=0, status=SKIPPED, used=[],
                         reason=f"no saved output in a {suffix} file"))
    states = (SAME, CHECK, SKIPPED)
    if not same_values:
        states = (SAME, OTHER, CHECK, SKIPPED)
        for r in rows:
            if r["status"] == CHECK and "error message" not in r["reason"]:
                r.update(status=OTHER, reason="")
    used = {i for r in rows for i in r["used"]}
    left = [line for i, line in enumerate(record) if i not in used and line["output"] and not line["describes"] and tokens(value_part(line["text"]))]
    return dict(rows=rows, counts=[(s, sum(r["status"] == s for r in rows)) for s in states],
                left=[dict(page=r["page"], text=clip(r["text"])) for r in left[:SHOWN_LEFT]], left_more=max(0, len(left) - SHOWN_LEFT))
