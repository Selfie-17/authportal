"""Find the program of each question in the record pages or in one long file, and put its layout in order.

The model names pages and files, but a page often holds two programs and a file all fifteen. Then a line of one question was
judged for another. Here Python looks for the place where each question starts, by its number and its words.
No character inside a line changes. Only lines that were broken on paper are joined, and lost indents are restored.
"""
import ast
import difflib
import html
import re
import warnings

CODE_LINE = re.compile(r"\s*(?:(?:if|elif|while)\b.*[:(=<>]|else\s*:?\s*$|else\s*:\s*\w+\s*[(=]|try\s*:|except\b.*:|finally\s*:|for\s+\w+.*\bin\b|def\s+\w+\s*\(|return\b|break\s*$|continue\s*$|pass\s*$"
                       r"|import\s+\w|from\s+\w+\s+import|class\s+\w+.*:|@\w|#"
                       r"|[A-Za-z]\w* \d\s*=(?!=)\s*\S"  # a gap inside a name: String 2 = ...
                       r"|[A-Za-z_][\w.\[\]'\"]*(?:\s*,\s*[A-Za-z_]\w*)*\s*(?:[-+*/%]|//|\*\*)?=(?!=)\s*\S|[A-Za-z_][\w.]*\s*\(.*)")
STOP = re.compile(r"\s*(?:\W*\d*\W*)(?:sample|expected|test\s*cases?|in\s*puts?\b|out\s*puts?\b|i/p|o/p|results?\b|observations?\b|conclusion|aims?\b|description|algorithm|procedure|theory|question"
                  r"|write\s+a|case\s*\d)", re.I)
START = re.compile(r"\s*\W*\s*(?:source\s+)?(?:programs?|codes?|coder)\b\s*\d*\s*[:.\-;]*\s*", re.I)
RESULTS = re.compile(r"\s*\W*\d*\W*(?:sample|expected|test\s*cases?|in\s*puts?\b|out\s*put\W?s?\b|i/p|o/p|results?\b|observations?\b|conclusion|case\s*\d)", re.I)
STRING = re.compile(r"\"[^\"\n]*\"|'[^'\n]*'")
SMALL = set("a an the to of and or in is it on for with using write python program java c such as given whether that by from its their two your you code lab "
            "question programme demonstrate display perform".split())


DIGITS = dict(two="2", three="3", four="4", five="5")


def words(text):
    found = [DIGITS.get(w, w) for w in re.findall(r"[a-z]+|(?<![\w.])[2-5](?![\w.])", html.unescape(text).lower())]
    return [w for w in found if w not in SMALL and (len(w) > 2 or w.isdigit())]


def number_at(row):
    """The question number at the start of a line: "3. Write", "Q3)", "(3) Aim", "PROGRAM 3:", "# Question 3"."""
    match = re.match(r"\W*(?:(?:question|program|programme|experiment|exercise|task|problem|exp|ques|q|ex)\s*(?:no|number|num)?\s*[.:-]?\s*)?(\d{1,2})(?!\d|\s*[-+*/%=<>]|\.\d)\W", row + " ", re.I)
    return int(match[1]) if match else None


def starts(rows, asked):
    """{question id: index of the line where its work starts}, in rising order. Questions that are not found are left out."""
    found = []
    for q in asked:
        wanted = set(words(q["text"] or ""))
        if len(wanted) < 2:
            continue
        best = (0, None)
        for i, row in enumerate(rows):
            if not row.strip() or RESULTS.match(row) or is_code(row) and not row.strip().startswith("#"):
                continue  # a question starts with its text, never inside a program or an output
            seen = words(" ".join(rows[i:i + 4]))
            near = sum(1 for w in wanted if w in seen or difflib.get_close_matches(w, seen, 1, .8))
            score = near / len(wanted)
            numbered = number_at(row) == int(q["number"].split(".")[-1])
            if not numbered and not words(row):
                continue
            # "18. Aim: ... the largest among the 3 numbers": a heading, although its number was misread.
            heading = re.match(r"\W*(?:(?:q|question|program|experiment)\W*(?:no\W*)?)?\d{1,2}\s*[.):-]\s*[A-Za-z]|\W*aims?\b", row, re.I)
            score += .5 if numbered else .1 if heading and near >= 3 else 0
            if set(words(row)) & wanted or numbered or heading:
                if score > best[0] + 1e-9:
                    best = (score, i)
        if best[0] >= .6:
            found.append((q["id"], best[1], best[0]))
    # Keep the longest rising list. One wrong place must not move all the others.
    count = len(found)
    chain = [[found[i][2], [found[i]]] for i in range(count)]
    for i in range(count):
        for j in range(i):
            if found[j][1] < found[i][1] and chain[j][0] + found[i][2] > chain[i][0]:
                chain[i] = [chain[j][0] + found[i][2], chain[j][1] + [found[i]]]
    return {q: at for q, at, _ in max(chain, key=lambda c: c[0])[1]} if chain else {}


def segments(rows, asked):
    """{question id: (first line, line after the last)} for the questions whose place is certain."""
    places = starts(rows, asked)
    order = [q["id"] for q in asked]
    result = {}
    for i, name in enumerate(order):
        if name not in places:
            continue
        after = [places[n] for n in order[i + 1:] if n in places]
        # When the next question was not found, its work would be counted here. So the end must be the very next question.
        if i + 1 < len(order) and order[i + 1] not in places:
            continue
        result[name] = (places[name], min(after) if after else len(rows))
    return result


def is_code(row):
    row = html.unescape(row)
    if STOP.match(row) and not re.match(r"\s*(?:in|out)puts?\w*\s*=|\s*input\s*\(", row) or not CODE_LINE.match(row):
        return False
    # "print() is used to show" and "replace(), split(), and len()" are sentences, not calls.
    call = re.match(r"\s*[A-Za-z_][\w.]*\s*\(", row)
    if call and not re.match(r"\s*(?:if|elif|while|for|def|return|print)\b", row, re.I):
        rest = STRING.sub("_", row[call.end():])
        after = rest.partition(")")[2] if rest.count("(") < rest.count(")") else ""
        return not re.search(r"[A-Za-z]{2,}\s+[A-Za-z]{2,}|,\s*(?:and\s+)?[a-z]\w*\s*\(", after) and not re.match(r"\s*[,.]?\s*(?:is|are|and|to|for|function|method)\b", after)
    return not re.match(r"\s*print\s*\(\s*\)\s*\W*\s*[a-z]", row, re.I)


def blocks(rows):
    """[(first, last + 1)] for each run of program lines. Up to one other line inside a program does not end it."""
    found, i = [], 0
    while i < len(rows):
        if not is_code(rows[i]):
            i += 1
            continue
        end = i + 1
        while end < len(rows):
            if is_code(rows[end]):
                end += 1
            elif end + 1 < len(rows) and (not rows[end].strip() or open_brackets("\n".join(rows[i:end])) or rows[end].rstrip().endswith(":")) \
                    and (is_code(rows[end + 1]) or open_brackets("\n".join(rows[i:end]))):
                end += 1
            elif re.match(r"\s*\w[\w%\s!=<>()]*\)?\s*:\s*$", rows[end]) and re.match(r"\s*(?:if|elif|while)\b", rows[end - 1]):
                end += 1  # the second half of a long condition
            elif not HEADER.match(rows[end].strip()) and not readable(rows[end - 1]) and (readable(two := rows[end - 1].rstrip() + " " + rows[end].strip())
                                                                                          or two.endswith(";") and readable(two[:-1] + ":")):
                end += 1  # the rest of a line that did not fit on the paper
            elif STOP.match(rows[end]) or number_at(rows[end]) and words(rows[end]) or START.fullmatch(rows[end]):
                break
            elif open_brackets("\n".join(rows[i:end])) or re.fullmatch(r"\s*(?:if|elif|for|while|\W{1,3})\s*", rows[end]):
                end += 1
            else:
                break
        found.append((i, end))
        i = end
    return found


def open_brackets(text):
    text = re.sub(r"\"[^\"\n]*\"|'[^'\n]*'", "", text)
    last = text.splitlines()[-1] if text else ""
    return last.count("(") + last.count("[") + last.count("{") > last.count(")") + last.count("]") + last.count("}") \
        and (last.rstrip().endswith((",", "(", "+", ":", "and", "or")) or not re.search(r"[)\"'\w]\s*$", last))


HEADER = re.compile(r"(?:if|elif|else|for|while|def|try|except|finally|with|class)\b")


def readable(row):
    """Whether Python can read this one line on its own. It is parsed, never run."""
    text = row.strip()
    if HEADER.match(text):
        if not text.endswith(":"):
            return False
        text = {"elif": "if x: pass\n", "else": "if x: pass\n", "except": "try: pass\n", "finally": "try: pass\n"}.get(re.match(r"\w+", text)[0], "") + text + " pass"
        if row.strip().startswith("try"):
            text += "\nexcept: pass"
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            ast.parse(text)
        return True
    except (SyntaxError, ValueError, RecursionError, MemoryError):
        return False


def rejoined(rows):
    """Join the parts of a line that did not fit on the paper: up to five lines that Python can only read together."""
    result, i = [], 0
    while i < len(rows):
        row = rows[i]
        if not readable(row):
            for more in (1, 2, 3, 4):
                rest = [r.strip() for r in rows[i + 1:i + 1 + more]]
                if len(rest) == more and not any(HEADER.match(r) for r in rest):
                    whole = " ".join([row.rstrip(), *rest])
                    if readable(whole) or whole.endswith(";") and HEADER.match(row.strip()) and readable(whole[:-1] + ":"):
                        row, i = whole, i + more
                        break
        result.append(row)
        i += 1
    return result


def laid_out(rows):
    """(program lines, whether the indents are certain). Lines broken on paper are joined and lost indents are restored."""
    joined = []
    for row in rows:
        row = html.unescape(row).rstrip().replace("\t", "    ")
        if row.strip() and not re.fullmatch(r"\s*(?:if|elif|for|while)\s*", row):  # a single word is a line that was started again
            joined.append(re.sub(r"(?<=\))\s*\.$", "", row))  # the full stop of a sentence
    joined = rejoined(joined)
    if not joined:
        return [], True
    first = min(len(r) - len(r.lstrip()) for r in joined)
    joined = [r[first:] for r in joined]
    for i in range(len(joined)):  # an indent without a reason is the writing on the paper, not the program
        above = joined[i - 1] if i else ""
        if not HEADER.match(above.strip()) and len(joined[i]) - len(joined[i].lstrip()) > len(above) - len(above.lstrip()):
            joined[i] = " " * (len(above) - len(above.lstrip())) + joined[i].lstrip()
    if len(joined) > 1 and joined[0][:1] == " " and joined[1][:1] != " ":
        joined[0] = joined[0].lstrip()
    # A header without its colon is still a header.
    lost = any(HEADER.match(a.strip()) and (a.endswith(":") or not readable(a)) and len(b) - len(b.lstrip()) <= len(a) - len(a.lstrip())
               for a, b in zip(joined, joined[1:]))
    if not lost:
        return joined, True
    result, stack, certain = [], [], True  # stack: indents of the open blocks
    for i, row in enumerate(joined):
        text = row.strip()
        above = result[-1].strip() if result else ""
        if re.match(r"(?:elif|else)\b", text):
            while len(stack) > 1 and not any(re.match(r"(?:if|elif|for|while)\b", r.strip()) and len(r) - len(r.lstrip()) == stack[-1] for r in result):
                stack.pop()
            indent = stack.pop() if stack else 0
        elif HEADER.match(above) and (above.endswith(":") or re.match(r"(?:if|elif|for|while)\b", above)):
            indent = (stack[-1] if stack else 0) + 4
        elif stack:
            inside = result and len(result[-1]) - len(result[-1].lstrip()) or 0
            indent = inside
            later = [r.strip() for r in joined[i + 1:]]
            if not any(re.match(r"(?:elif|else)\b", r) for r in later[:3]):
                certain = False  # it can stand after the block as well
        else:
            indent = 0
        if HEADER.match(text):
            while stack and stack[-1] >= indent:
                stack.pop()
            stack.append(indent)
        result.append(" " * indent + text)
    return result, certain


def whole_texts(rows):
    """A text in quotation marks that goes on over up to five lines of the paper becomes one line. The other lines become empty."""
    rows = list(rows)
    for i, row in enumerate(rows):
        if not re.search(r"\w\s*\(", row) or not is_code(row):
            continue
        left = re.sub(r"\"[^\"]*\"|'[^']*'", "", row)
        mark = next((c for c in left if c in "\"'"), None)
        if mark is None or re.search(r"\)\s*$", left):  # a missing quotation mark in a finished line is a mistake
            continue
        for end in range(i + 1, min(i + 6, len(rows))):
            if re.match(rf"[^\"']*{mark}\s*[),]", rows[end]) and rows[end].count(mark) % 2 and not re.match(r"\s*(?:print\b|\w+\s*=)", rows[end], re.I):
                rows[i] = " ".join([row.rstrip(), *(r.strip() for r in rows[i + 1:end + 1])])
                rows[i + 1:end + 1] = [""] * (end - i)
                break
            if re.search(r"[\"']", rows[end]) or HEADER.match(rows[end].strip()):
                break
    return rows


def programs(rows):
    """[(first line, program lines, indents certain)] for one question: usually one, or more when the student wrote it again."""
    rows = whole_texts(rows)
    heads = [i for i, row in enumerate(rows) if START.match(row) and (START.fullmatch(row) or is_code(START.sub("", row, count=1)))]
    rows = [START.sub("", row, count=1) if i in heads and not START.fullmatch(row) else row for i, row in enumerate(rows)]
    found = []
    for start, end in blocks(rows):
        if heads and end <= heads[0]:
            continue  # words of the description that look like code
        marks = [i for i in range(start) if RESULTS.match(rows[i]) and not is_code(rows[i])]
        if marks and not any(h > marks[-1] for h in heads) and (end - start < 3 or not re.search(r"\bprint\s*\(|\bdef\s", "\n".join(rows[start:end]), re.I)):
            continue  # an output that the student wrote
        between = rows[found[-1][1]:start] if found else []
        if found and not any(STOP.match(r) or START.fullmatch(r) or number_at(r) and words(r) for r in between):
            found[-1][1] = end
            found[-1][2] += rows[start:end]
        else:
            found.append([start, end, rows[start:end]])
    result = []
    for start, _, lines in found:
        lines, certain = laid_out(lines)
        if lines:
            result.append((start, lines, certain))
    if len(result) > 1 and needs_earlier([r[1] for r in result]):
        result = [(result[0][0], [row for _, lines, _ in result for row in lines], all(c for _, _, c in result))]
    return result


def needs_earlier(parts):
    """A later part uses names that only an earlier part sets. Then the parts are one program."""
    def names(lines):
        text = "\n".join(lines)
        return set(re.findall(r"^\s*([A-Za-z_]\w*)\s*=(?!=)", text, re.M)) | set(re.findall(r"\bfor\s+(\w+)|\bdef\s+(\w+)", text) and
                                                                                 [n for pair in re.findall(r"\bfor\s+(\w+)|\bdef\s+(\w+)", text) for n in pair if n])
    for i, lines in enumerate(parts[1:], 1):
        code = STRING.sub("_", re.sub(r"\{([^}]*)\}", r"\" \1 \"", "\n".join(lines)))
        before = set().union(*map(names, parts[:i]))
        if any(n not in names(lines) and re.search(rf"\b{re.escape(n)}\b", code) for n in before):
            return True
    return False
