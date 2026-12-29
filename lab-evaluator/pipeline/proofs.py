"""Mistakes in a simple Python program that Python can prove from its text. Nothing is executed and no model is asked.

find(code, question) returns the mistakes with the student's exact line, a corrected line and a short reason. For questions
that everyone knows (even or odd, leap year, the largest number, ...) verdict() also knows the right results, so a right program
is proven right and a corrected line is proven to help.
"""
import ast
import builtins
import calendar
import difflib
import html
import math
import re
import warnings

from .facts import COMPARE as COMPARES, chains, conversion_gaps, reached
from .programs import readable
from .trace import Unknown, outputs, parsed, said, slots, stops_at, trials

NUMBERS = (int, float)


def mistake(wrote, correct, why, kind="code", rule=""):
    return dict(kind=kind, wrote=wrote, correct=correct, why=why, ocr_doubt=False, rule=rule)


# ---- lines that Python cannot read ----

TOKENS = re.compile(r"(\"[^\"\n]*\"|'[^'\n]*'|\w+|\s+|.)")


def error_line(rows):
    """Number of the line that Python cannot read, or None. The text is parsed, never run."""
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            ast.parse("\n".join(rows))
        return None
    except SyntaxError as exc:
        return min(max(exc.lineno or 1, 1), len(rows))
    except (ValueError, RecursionError, MemoryError):
        return 1


def fixes(row):
    """(corrected line, reason) for one missing or wrong mark in this line."""
    text, name = row.rstrip(), re.match(r"\s*(\w+)", row)
    if name and name[1] in ("if", "elif", "else", "for", "while", "def", "try", "except") and not text.endswith(":"):
        yield text + ":", f"The line that starts with `{name[1]}` needs a colon `:` at the end."
        if text[-1:] in ";.,":
            yield text[:-1] + ":", f"The line that starts with `{name[1]}` must end with a colon `:`."
    if re.fullmatch(r"\s*elif\s*:", text):
        yield text.replace("elif", "else"), "`elif` needs a condition. The last branch without a condition is `else:`."
    if name and name[1] in ("if", "elif", "while") and (one := re.sub(r"(?<![=!<>])=(?!=)", "==", text)) != text:
        yield one, "One `=` stores a value. Two `==` compare."
    parts = [t for t in TOKENS.findall(text)]
    solid = [i for i, t in enumerate(parts) if t.strip()]
    for a, b in zip(solid, solid[1:]):
        one, two = parts[a], parts[b]
        if (one[0] in "\"'" and (re.match(r"\w", two)) or re.match(r"[\w)\]]", one[-1]) and two[0] in "\"'" and not re.fullmatch(r"[rRfFbBuU]{1,2}", one)) \
                and one not in ("print", "return", "in", "and", "or", "not", "if", "elif", "else"):
            yield "".join(parts[:a + 1]) + "," + "".join(parts[a + 1:]), \
                f"A comma is missing between {tick(one)} and {tick(two)}."
    plain = re.sub(r"\"[^\"\n]*\"|'[^'\n]*'", lambda m: "_" * len(m[0]), text)
    for opened, closed in ("()", "[]"):
        missing = plain.count(opened) - plain.count(closed)
        if missing == 1:
            yield (text[:-1] + closed + ":" if text.endswith(":") else text + closed), f"A closing bracket `{closed}` is missing."
        elif missing == -1 and text.endswith((closed, closed + ":")):
            at = text.rindex(closed)
            yield text[:at] + text[at + 1:], f"There is one closing bracket `{closed}` too many."
    for quote in "\"'":
        if text.count(quote) % 2:
            first = text.index(quote)
            for i in [m.start() for m in re.finditer(r"\s*[,)]", text[first + 1:])]:
                yield text[:first + 1 + i] + quote + text[first + 1 + i:], f"A closing quotation mark `{quote}` is missing."
            if re.match(r"\s*\w+\s*=\s*['\"][\d.]+$", text):
                yield text.replace(quote, ""), "A number needs no quotation mark."


def tick(token):
    return f"`{token[:30]}`"


def mended(rows):
    """(rows that Python can read, mistakes, whether every line could be repaired). Each repair must move the first error further down.

    A line that no small repair helps is left out here, so that the mistakes below it are still found.
    """
    rows, found, whole = list(rows), [], True
    if error_line(rows) is not None:  # first the lines that are wrong on their own
        for i, row in enumerate(rows):
            if row.strip() and not readable(row) and not any(readable(" ".join([row, *(r.strip() for r in rows[i + 1:i + 1 + n])])) for n in (1, 2)):
                fixed = next((f for f in fixes(row) if readable(f[0])), None)
                if fixed:
                    found.append(mistake(row, fixed[0], fixed[1], rule="mark"))
                    rows[i] = fixed[0]
    for _ in range(3 * len(rows) + 3):
        at = error_line(rows)
        if at is None:
            return rows, found, whole
        best = None
        for i in [at - 1, *([at - 2] if at > 1 else [])]:
            for fixed, why in fixes(rows[i]):
                trial = rows[:i] + [fixed] + rows[i + 1:]
                then = error_line(trial)
                if (then is None or then > at and then > i + 1) and (best is None or then is None and best[2] is not None):
                    best = (i, fixed, then, why)
            if best and best[2] is None:
                break
        if best:
            i, fixed, _, why = best
            found.append(mistake(rows[i], fixed, why, rule="mark"))
            rows[i] = fixed
        else:
            row = rows[at - 1]
            if row.strip() == "pass":
                return None, found, False
            rows[at - 1], whole = row[:len(row) - len(row.lstrip())] + "pass", False
    return None, found, False


# ---- names ----

BUILTIN = set(dir(builtins)) | {"__name__"}


def stored(node):
    names = set()
    for n in ast.walk(node):
        if isinstance(n, ast.Name) and isinstance(n.ctx, (ast.Store, ast.Del)):
            names.add(n.id)
        elif isinstance(n, (ast.FunctionDef, ast.ClassDef)):
            names.add(n.name)
        elif isinstance(n, ast.arg):
            names.add(n.arg)
        elif isinstance(n, (ast.Import, ast.ImportFrom)):
            names |= {(a.asname or a.name).split(".")[0] for a in n.names}
        elif isinstance(n, ast.ExceptHandler) and n.name:
            names.add(n.name)
    return names


def loaded(node):
    return [n.id for n in ast.walk(node) if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Load)]


def rename(row, old, new):
    parts = TOKENS.findall(row)
    return "".join(new if t == old else t for t in parts)


def wrong_names(tree, rows, earlier=()):
    """A name that gets no value in this program, although one that is written almost the same does."""
    here, reads, found = stored(tree), loaded(tree), []
    for name in dict.fromkeys(reads):
        if name in here or name in BUILTIN:
            continue
        same = [n for n in here if n.lower() == name.lower()] or [n for n in here if (n not in reads or n.rstrip("0123456789_") == name) and len(name) > 3 and
                                                                   difflib.SequenceMatcher(None, n, name, False).ratio() >= .8]
        if len(same) != 1:
            continue
        other, old = same[0], f" `{name}` still holds a value from an earlier program." if name in earlier else ""
        lines = [i for i, r in enumerate(rows) if name in TOKENS.findall(r)]
        source = [i for i, r in enumerate(rows) if re.match(rf"\s*{re.escape(other)}\s*=(?!=)", r)]
        if other not in reads and len(source) == 1:
            row = rows[source[0]]
            found.append(mistake(row, rename(row, other, name), f"You store the value in `{other}`, but the program reads `{name}`. For Python these are "
                                 f"two different names.{old}", rule="name"))
        elif lines:
            row = rows[lines[0]]
            found.append(mistake(row, rename(row, name, other), f"`{name}` has no value. The value is in `{other}`.{old}", rule="name"))
    if found:
        return found
    # A value that is read before it is stored, for example s3 = s1 + s3.
    known = set()
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for name in loaded(node.value):
                if name in here and name not in known and name not in earlier and name not in BUILTIN:
                    unused = [n for n in known if n not in reads and n != name]
                    if len(unused) == 1:
                        row = rows[node.lineno - 1]
                        left, sign, right = row.partition("=")
                        found.append(mistake(row, left + sign + rename(right, name, unused[0]),
                                             f"`{name}` has no value yet on the right side. Use `{unused[0]}`, which is never used.", rule="unset"))
        known |= stored(node)
    return found


def named_values(tree, rows):
    """print("same:", a = b) gives an option with the name "a" to print. It does not compare."""
    found = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "print":
            for option in node.keywords:
                row = rows[option.lineno - 1]
                if option.arg and option.arg not in ("sep", "end", "file", "flush"):
                    fixed = row[:option.col_offset] + re.sub(r"^(\w+)(\s*)=(?!=)", r"\1\2==", row[option.col_offset:])
                    found.append(mistake(row, fixed, "One `=` stores a value. Two `==` compare.", rule="equal"))
    return found


# ---- conditions and types ----

def impossible(tree, rows):
    """x % 100 is never 100, so "x % 100 != 100" is always true."""
    found = []
    for node in ast.walk(tree):
        if not (isinstance(node, ast.Compare) and len(node.ops) == 1 and isinstance(node.ops[0], (ast.Eq, ast.NotEq))):
            continue
        left, right = node.left, node.comparators[0]
        if isinstance(left, ast.BinOp) and isinstance(left.op, ast.Mod) and isinstance(left.right, ast.Constant) and isinstance(right, ast.Constant) \
                and type(left.right.value) is int and type(right.value) is int and left.right.value > 1 and not 0 <= right.value < left.right.value:
            row = rows[node.lineno - 1]
            part = row[right.col_offset:right.end_col_offset]
            fixed = row[:right.col_offset] + "0" + row[right.end_col_offset:]
            always = "true" if isinstance(node.ops[0], ast.NotEq) else "false"
            if part == str(right.value) and node.lineno == right.lineno:
                found.append(mistake(row, fixed, f"A remainder of `% {left.right.value}` is never {right.value}, so this test is always {always}. "
                                     "Compare the remainder with 0.", rule="impossible"))
    return found


def text_as_number(tree, rows):
    """input() gives text. A comparison or a calculation with a number then fails."""
    texts, numbers = {}, set()
    change = "float" if re.search(r"\bfloat\s*\(\s*input", "\n".join(rows)) and not re.search(r"\bint\s*\(\s*input", "\n".join(rows)) else "int"

    def is_number(node):
        return isinstance(node, ast.Constant) and type(node.value) in NUMBERS or isinstance(node, ast.Name) and node.id in numbers
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            call = node.value
            if isinstance(call, ast.Call) and isinstance(call.func, ast.Name) and call.func.id == "input":
                texts[node.targets[0].id] = node
                numbers.discard(node.targets[0].id)
                continue
            texts.pop(node.targets[0].id, None)
            if is_number(call) or isinstance(call, ast.Call) and isinstance(call.func, ast.Name) and call.func.id in ("int", "float"):
                numbers.add(node.targets[0].id)
                continue
            numbers.discard(node.targets[0].id)
        for n in ast.walk(node):
            sides = [n.left, *n.comparators] if isinstance(n, ast.Compare) and any(isinstance(o, (ast.Lt, ast.LtE, ast.Gt, ast.GtE)) for o in n.ops) \
                else [n.left, n.right] if isinstance(n, ast.BinOp) and isinstance(n.op, (ast.Sub, ast.Div, ast.FloorDiv, ast.Mod, ast.Pow)) \
                or isinstance(n, ast.BinOp) and isinstance(n.op, ast.Add) and (is_number(n.left) or is_number(n.right)) else []
            used = [s.id for s in sides if isinstance(s, ast.Name) and s.id in texts]
            if isinstance(n, ast.BinOp) and isinstance(n.op, ast.Mod) and not (used and isinstance(n.left, ast.Name) and n.left.id in used and isinstance(n.right, ast.Constant)
                                                                               and type(n.right.value) is int):
                continue  # "%" with text on the left can be a format
            if used and (isinstance(n, ast.BinOp) or any(map(is_number, sides))):
                line = texts[used[0]]
                call, row = line.value, rows[line.lineno - 1]
                if line.lineno == call.end_lineno:
                    fixed = row[:call.col_offset] + f"{change}(" + row[call.col_offset:call.end_col_offset] + ")" + row[call.end_col_offset:]
                    return [mistake(row, fixed, "`input()` gives text. Change it to a number before you " + ("compare." if isinstance(n, ast.Compare) else "calculate."), rule="text")]
    return []


def holes(code, tree, rows, question):
    """89.5 is not <= 89 and not >= 90, so it falls through to the last branch."""
    if re.search(r"\b(whole|integers?)\b", question, re.I):
        return []
    given = {float(n) for n in re.findall(r"\d+(?:\.\d+)?", question)}
    found = []
    for branches in chains(code):
        names = sorted({n for t, _ in branches if t for n in t[1]})
        if len(names) != 1 or any(isinstance(n, ast.Mod) for t, _ in branches if t for n in ast.walk(t[0])):
            continue
        name = re.escape(names[0])
        if not re.search(rf"\b{name}\s*=\s*float\s*\(", code):
            continue
        limits = sorted({n.value for t, _ in branches if t for n in ast.walk(t[0]) if isinstance(n, ast.Constant)})
        for low, high in reversed(list(zip(limits, limits[1:]))):
            if high - low > 1 or {float(low), float(high)} <= given:
                continue
            middle = (low + high) / 2
            try:
                a, b, c = (reached(branches, {names[0]: v}) for v in (low, middle, high))
            except (ArithmeticError, TypeError, KeyError):
                continue
            row = next((r for r in rows if re.match(r"\s*(?:if|elif)\b", r) and re.search(rf"<=\s*{re.escape(f'{low:g}')}(?![\d.])", r)), None)
            if b in (a, c) or row is None:
                continue
            fixed = re.sub(rf"<=\s*{re.escape(f'{low:g}')}(?![\d.])", f"< {high:g}", row, count=1)
            shown = re.search(r"print\s*\((.*)\)\s*;?\s*$", b)
            text = f"For {middle:g} your program goes to `{b[:60]}`" if shown else f"For {middle:g} no branch runs"
            found.append(mistake(row, fixed, f"{text}, because {middle:g} is more than {low:g} and less than {high:g}. Do the same for the other limits.", rule="hole"))
            break
    return found


# ---- labels that do not fit ----

SIGNS = dict(add="+", addition="+", sum="+", plus="+", sub="-", subtract="-", subtraction="-", difference="-", minus="-", mul="*", mult="*", multiply="*",
             multiplication="*", product="*", div="/", divide="/", division="/", mod="%", modulo="%", modulus="%", remainder="%")
SYMBOL = {ast.Add: "+", ast.Sub: "-", ast.Mult: "*", ast.Div: "/", ast.FloorDiv: "//", ast.Mod: "%"}
METHODS = set("upper lower title capitalize swapcase strip lstrip rstrip replace split rsplit join find count startswith endswith len isdigit isalpha".split())
CONVERSION = re.compile(r"\b(int|integer|float|decimal|str|string)\s+(?:to|into|-+>)\s+(int|integer|float|decimal|str|string)\b", re.I)
TYPES = dict(int="int", integer="int", float="float", decimal="float", str="str", string="str", text="str")


def shown_pairs(tree):
    """(label, value node) for each text that print() shows in front of a value."""
    for node in ast.walk(tree):
        if not (isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "print"):
            continue
        items = []
        for arg in node.args:
            items += [(v.value if isinstance(v, ast.FormattedValue) else v) for v in arg.values] if isinstance(arg, ast.JoinedStr) else [arg]
        for i, (a, b) in enumerate(zip(items, items[1:])):
            if isinstance(a, ast.Constant) and isinstance(a.value, str) and not (isinstance(b, ast.Constant) and isinstance(b.value, str)):
                yield a.value, b, [x for x in items[i + 1:] if not isinstance(x, ast.Constant)]


def replaced(rows, node, new):
    row = rows[node.lineno - 1]
    return row[:node.col_offset] + new + row[node.end_col_offset:] if node.lineno == node.end_lineno else None


def source_of(node, rows):
    return rows[node.lineno - 1][node.col_offset:node.end_col_offset]


def wrong_labels(tree, rows, question, code):
    found, calls = [], [n.func.attr if isinstance(n.func, ast.Attribute) else getattr(n.func, "id", "") for n in ast.walk(tree) if isinstance(n, ast.Call)]
    made = {}
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            made[node.targets[0].id] = node
    for label, value, following in shown_pairs(tree):
        said_words = [w.lower() for w in re.findall(r"[A-Za-z]+", label)]
        row = rows[value.lineno - 1]
        # ---- an operation
        if isinstance(value, ast.BinOp) and type(value.op) in SYMBOL and all(isinstance(s, ast.Name) for s in (value.left, value.right)):
            named = {SIGNS[w] for w in said_words if w in SIGNS}
            sign = SYMBOL[type(value.op)]
            whole = {"floor", "integer", "whole", "quotient", "int"} & set(said_words) or "//" in label
            if len(named) == 1 and sign not in named and not (sign == "//" and whole):
                right = named.pop()
                if sign == "//" and not (re.search(r"\bdivision\b|\bdivide\b", question, re.I) and not re.search(r"floor|integer division|quotient|//", question, re.I)):
                    continue
                fixed = replaced(rows, value, f"{source_of(value.left, rows)} {right} {source_of(value.right, rows)}")
                why = ("`//` removes the decimal part. For 7 and 2 it gives 3, but the right answer is 3.5. Use `/`." if sign == "//" else
                       f"The label says \"{label.strip(' :=')}\", but the line uses `{sign}`. Use `{right}`.")
                if fixed:
                    found.append(mistake(row, fixed, why, rule="sign"))
        # ---- a method
        call = value if isinstance(value, ast.Call) else None
        name = call and (call.func.attr if isinstance(call.func, ast.Attribute) else getattr(call.func, "id", ""))
        named = [w for w in re.findall(r"[a-z]+", label.lower()) if w in METHODS]
        if name in METHODS and len(set(named)) == 1 and named[0] != name:
            wanted = named[0]
            if calls.count(wanted) or not isinstance(call.func, ast.Attribute):  # the other line already calls it, so the label is wrong
                changed = re.sub(rf"\b{wanted}\b", name, label, flags=re.I)
                if label in row:
                    found.append(mistake(row, row.replace(label, changed, 1), f"The value comes from `{name}()`, so the label must say `{name}`, not `{wanted}`.", "output", "label"))
            elif re.search(rf"\b{wanted}\b", question + label, re.I):
                at = call.func
                start = at.value.end_col_offset
                fixed = row[:start] + f".{wanted}" + row[at.end_col_offset:]
                if at.lineno == at.end_lineno:
                    found.append(mistake(row, fixed, f"The label says `{wanted}()`, but the line calls `{name}()`.", rule="method"))
        # ---- a conversion
        match = CONVERSION.search(label)
        if match:
            start, end = TYPES[match[1].lower()], TYPES[match[2].lower()]
            wrong = conversion(following, start, end, made, rows)
            if wrong and not any(squeezed_equal(wrong["wrote"], f["wrote"]) for f in found):
                found.append(wrong)
    return found


def wrong_comments(tree, rows):
    """text = str(count)  # float to string, but count is an integer and another variable is the float."""
    made = {n.targets[0].id: n for n in tree.body if isinstance(n, ast.Assign) and len(n.targets) == 1 and isinstance(n.targets[0], ast.Name)}
    for name, node in made.items():
        match = CONVERSION.search(rows[node.lineno - 1].partition("#")[2])
        if match:
            wrong = conversion([ast.Name(name, ast.Load())], TYPES[match[1].lower()], TYPES[match[2].lower()], made, rows, all_names=True)
            if wrong:
                return [wrong]
    return []


def squeezed_equal(a, b):
    return re.sub(r"\s", "", a) == re.sub(r"\s", "", b)


def kind_of(node, made, depth=0):
    """int, float or str when this value certainly has that type."""
    if depth > 6:
        return None
    if isinstance(node, ast.Constant):
        return {int: "int", float: "float", str: "str"}.get(type(node.value))
    if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id in ("int", "float", "str", "input"):
        return "str" if node.func.id == "input" else node.func.id
    if isinstance(node, ast.Name) and node.id in made:
        return kind_of(made[node.id].value, made, depth + 1)
    return None


def conversion(following, start, end, made, rows, all_names=False):
    """The label says "float to string". Is there a value of the first type that becomes the second one?"""
    direct = [n for item in following for n in ast.walk(item) if isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and n.func.id in ("int", "float", "str") and len(n.args) == 1]
    if direct:
        call = direct[0]
        if call.func.id != end and kind_of(call.args[0], made) == start and not any(c.func.id == end for c in direct):
            row = rows[call.lineno - 1]
            inner = source_of(call.args[0], rows)
            fixed = re.sub(rf"\b{call.func.id}(\s*\(\s*{re.escape(inner)}\s*\))", rf"{end}\1", row)
            return mistake(row, fixed, f"The label says {full(start)} to {full(end)}, but `{call.func.id}()` does not give {article(end)}. Use `{end}()`.", rule="conversion")
        return None
    names = [n.id for item in following for n in ast.walk(item) if isinstance(n, ast.Name) and n.id in made]
    for name in names:
        line = made[name]
        call = line.value
        if isinstance(call, ast.Call) and isinstance(call.func, ast.Name) and call.func.id == end and len(call.args) == 1 and isinstance(call.args[0], ast.Name):
            used = call.args[0].id
            real = kind_of(call.args[0], made)
            right = [n for n in (made if all_names else names) if n != name and n != used and kind_of(ast.Name(n, ast.Load()), made) == start]
            right = right if len(right) == 1 or not all_names else []
            if real and real != start and right:
                row = rows[line.lineno - 1]
                return mistake(row, rename(row, used, right[0]) if used != name else row,
                               f"You wanted {full(start)} to {full(end)}. But `{used}` is {article(real)}. The {full(start)} is `{right[0]}`.", rule="conversion")
    return None


def full(kind):
    return dict(int="integer", float="float", str="string")[kind]


def article(kind):
    return dict(int="an integer", float="a float", str="a string")[kind]


# ---- questions with a known answer ----

def leap(n):
    return "leap" if calendar.isleap(int(n)) else "not"


KNOWN = (
    (r"\bleap\s+year\b", 1, leap),
    (r"\beven\b.*\bodd\b|\bodd\b.*\beven\b", 1, lambda n: int(n) % 2),
    (r"\bpositive\b.*\bnegative\b", 1, lambda n: (n > 0) - (n < 0)),
    (r"\b(?:largest|greatest|maximum|biggest)\b.*\b(?:three|3)\b", 3, None),
)


def verdict(code, question):
    """None when nothing is known. Otherwise dict(right=True or False, input, got) for a question with a known answer."""
    entry = next((k for k in KNOWN if re.search(k[0], question or "", re.I | re.S)), None)
    tree = parsed(code)
    if entry is None or tree is None:
        return None
    given = slots(tree)
    if given is None or len(given) != entry[1] or any(k == "text" and entry[2] for _, k, _ in given) and not all(k != "text" for _, k, _ in given):
        return None
    tests = trials(tree, given)
    if entry[2] is leap:
        tests = [[v] for v in (2024, 2023, 1900, 2000, 2100, 2025)]
    elif entry[2]:
        tests = [t for t in tests if entry[0] != KNOWN[1][0] or float(t[0]).is_integer()]
    rows = outputs(code, tests)
    if not rows:
        return None
    shown = []
    for values, text, error in rows:
        if error:
            return dict(right=False, input=values, got=said(text, error))
        shown.append((values, neutral(text, values)))
    if entry[2] is None:  # the largest number must be named, and no other number alone
        for (values, text, _), _ in zip(rows, shown):
            last = [float(n) for n in re.findall(r"-?\d+(?:\.\d+)?", text)]
            extra = [n for n in last if n != max(values) and n not in map(float, values)]
            # Some programs show all three numbers first, so only the last number counts.
            if not last or extra:
                return None
            if last[-1] != max(values):
                return dict(right=False, input=values, got=said(text, None))
        return dict(right=True)
    groups = {}
    for (values, text), (_, full_text, _) in zip(shown, rows):
        right = entry[2](values[0])
        other = next((w for w, (t, _, _) in groups.items() if t == text and w != right), None)
        if other is not None or right in groups and groups[right][0] != text:
            return dict(right=False, input=values, got=said(full_text, None), like=groups[other][2] if other is not None else None)
        groups.setdefault(right, (text, values, said(full_text, None)))
    return dict(right=True) if len(groups) > 1 and "" not in {t for t, _, _ in groups.values()} else None


def neutral(text, values):
    """The message without the numbers of the input: "7 is odd" and "9 is odd" say the same."""
    for v in values:
        for form in {str(v), f"{v:g}" if isinstance(v, NUMBERS) else str(v)}:
            text = re.sub(rf"(?<![\w.]){re.escape(form)}(?![\w.])", "#", text)
    return re.sub(r"\s+", " ", text).strip().lower()


# ---- all together ----

CAPITAL = re.compile(r"(\s*)(Print|Input|If|Elif|Else|For|While|Def|Return)\b(?=\s*[(:\w])")


def whole_names(rows):
    """On paper roll_no looks like roll.no or "roll no", and String2 like "String 2". For the analysis these are one name."""
    text = "\n".join(rows)
    for match in re.finditer(r"^\s*([A-Za-z]\w*)(\.[A-Za-z]\w*| \d)\s*=(?!=)", text, re.M):
        if not re.search(rf"^\s*{match[1]}\s*=(?!=)", text, re.M):
            name = match[1] + match[2].replace(".", "_").replace(" ", "")
            pattern = re.compile(rf"(\"[^\"\n]*\"|'[^'\n]*')|\b{re.escape(match[1] + match[2])}\b")
            rows = [pattern.sub(lambda m: m[1] or name, r) for r in rows]
    return rows


def find(code, question="", earlier=(), handwritten=False):
    """(mistakes, the program with every correction or None when Python cannot read it)."""
    rows, written = html.unescape(code).splitlines(), {}
    rows = ["pass" if re.match(r"[%!?]", r) else r for r in rows]
    if handwritten:  # a large P at the start of a line is the way of writing, not a mistake
        plain = whole_names([CAPITAL.sub(lambda m: m[1] + m[2].lower(), r) for r in rows])
        written, rows = {p: r for p, r in zip(plain, rows) if p != r}, plain
    found, fixed = _find(rows, question, earlier)
    for m in found:
        m["wrote"] = written.get(m["wrote"], m["wrote"])
    return grouped(found), fixed


def grouped(found):
    """The same small mark on many lines is one mistake."""
    result = []
    def same(m, o):
        if m["rule"] != o["rule"]:
            return False
        return m["why"].split(" The same")[0] == o["why"].split(" The same")[0] if m["rule"] == "name" else \
            m["rule"] == "mark" and re.sub(r"`[^`]*`", "", m["why"]) == re.sub(r"`[^`]*`", "", o["why"])
    for m in found:
        first = next((o for o in result if same(m, o)), None)
        if first is None:
            result.append(dict(m, others=[]))
        else:
            first["others"].append(m)
    for m in result:
        if others := m.get("others"):
            m["why"] += f" The same is true for {len(others)} more line{'s' if len(others) > 1 else ''} of this program."
    return result


def next_line(rows, m):
    """After c = str(b) the text is "10.0", and int(c) in the next line stops. Correct that line too and say so."""
    stop = stops_at("\n".join(rows))
    line = rows[stop[0] - 1] if stop and stop[1] == "ValueError" else ""
    match = re.match(r"(\s*\w+\s*=\s*)int\s*\(\s*(\w+)\s*\)\s*$", line)
    if match:
        rows[stop[0] - 1] = f"{match[1]}int(float({match[2]}))"
        m["why"] += f" Then the line `{line.strip()}` must be `{rows[stop[0] - 1].strip()}`, because `int()` cannot read a text with a decimal point."


def _find(rows, question, earlier):
    fixed, found, whole = mended(rows)
    if fixed is None:
        return found, None
    question = question or ""
    for _ in range(20):  # one mistake can hide another
        tree = parsed("\n".join(fixed))
        if tree is None:
            return found, None
        text = "\n".join(fixed)
        # When a line is missing, a name can seem to have no value. Then only the checks of single lines are certain.
        new = named_values(tree, fixed) or whole and (wrong_names(tree, fixed, earlier) or text_as_number(tree, fixed)) or impossible(tree, fixed) \
            or whole and (wrong_comments(tree, fixed) or wrong_labels(tree, fixed, question, text) or holes(text, tree, fixed, question)) or []
        fresh = [m for m in new if m["wrote"] != m["correct"] and m["wrote"] in fixed]
        if not fresh:
            break
        for m in fresh:
            at = fixed.index(m["wrote"]) if m["wrote"] in fixed else None
            if at is None:
                continue
            fixed[at] = m["correct"]
            mine = next((o for o in found if o["correct"] == m["wrote"]), None)
            if mine:  # the same line has two mistakes
                mine.update(correct=m["correct"], why=mine["why"] + " " + m["why"])
            else:
                found.append(m)
            if m["rule"] == "conversion":
                next_line(fixed, m)
            if m["rule"] == "hole":  # the other limits have the same mistake, so one entry is enough
                for i, row in enumerate(fixed):
                    limit = re.search(r"<=\s*(\d+)(?![\d.])", row)
                    if limit and re.match(r"\s*(?:if|elif)\b", row) and any(re.search(rf">=?\s*{int(limit[1]) + 1}(?![\d.])", r) for r in fixed):
                        fixed[i] = re.sub(r"<=\s*\d+(?![\d.])", f"< {int(limit[1]) + 1}", row, count=1)
    return found, "\n".join(fixed) if whole else None


__all__ = ["COMPARES", "Unknown", "conversion_gaps", "find", "math", "verdict"]
