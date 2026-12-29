"""Facts about a program that Python can read from its text. Nothing is executed.

A small model often compares numbers wrongly ("89.5 <= 89 is true"). So Python compares them: it reads the conditions of
an if chain, puts numbers into them with its own small evaluator, and tells the model which branch each number reaches.
"""
import ast
import html
from itertools import permutations
import operator
import re
import warnings

COMPARE = {ast.Lt: operator.lt, ast.LtE: operator.le, ast.Gt: operator.gt, ast.GtE: operator.ge, ast.Eq: operator.eq, ast.NotEq: operator.ne}
MATHS = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul, ast.Mod: operator.mod,
         ast.Div: operator.truediv, ast.FloorDiv: operator.floordiv}
BRANCH = re.compile(r"^(\s*)(?:\}\s*)?(elif\b|else\s+if\b|if\b|else\b)\s*(.*)$")


def value(node, names):
    """Work out one condition. Only numbers, names, comparisons, and/or/not and + - * / // %. Anything else is refused."""
    if isinstance(node, ast.Constant) and type(node.value) in (int, float) and abs(node.value) < 1e9:
        return node.value
    if isinstance(node, ast.Name):
        return names[node.id]
    if isinstance(node, ast.BoolOp):
        parts = [value(v, names) for v in node.values]
        return all(parts) if isinstance(node.op, ast.And) else any(parts)
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.Not, ast.USub)):
        inner = value(node.operand, names)
        return not inner if isinstance(node.op, ast.Not) else -inner
    if isinstance(node, ast.BinOp) and type(node.op) in MATHS:
        return MATHS[type(node.op)](value(node.left, names), value(node.right, names))
    if isinstance(node, ast.Compare) and all(type(o) in COMPARE for o in node.ops):
        items = [value(n, names) for n in (node.left, *node.comparators)]
        return all(COMPARE[type(o)](a, b) for o, a, b in zip(node.ops, items, items[1:]))
    raise ValueError("not a simple condition")


def condition(text):
    """The condition of an if line in Python, C, Java, PHP or JavaScript form, or None."""
    text = re.sub(r"\s#.*$", "", html.unescape(text))
    for part in (text, re.sub(r"//.*$", "", text)):  # "//" divides in Python and starts a comment elsewhere
        part = part.strip().rstrip("{").rstrip().rstrip(":")
        part = re.sub(r"!(?!=)", " not ", part.replace("&&", " and ").replace("||", " or ").replace("===", "==").replace("!==", "!="))
        try:
            tree = ast.parse(part.replace("$", "").strip(), mode="eval").body
            names = sorted({n.id for n in ast.walk(tree) if isinstance(n, ast.Name)})
            value(tree, dict.fromkeys(names, 1))
        except (SyntaxError, ValueError, RecursionError, MemoryError, ArithmeticError, TypeError):
            continue
        if isinstance(tree, (ast.Compare, ast.BoolOp)) or isinstance(tree, ast.UnaryOp) and isinstance(tree.op, ast.Not):
            return tree, names
    return None


def chains(text):
    """[[(condition or None for else, first line of the branch)]] for every if chain that can be read for certain."""
    rows, found, open_ = [r.rstrip() for r in text.splitlines() if r.strip()], [], {}
    for i, row in enumerate(rows):
        match = BRANCH.match(row)
        if not match:
            continue
        indent, word, rest = len(match[1].expandtabs(4)), match[2], match[3]
        body = rows[i + 1] if i + 1 < len(rows) else ""
        inside = BRANCH.match(body)
        if inside and len(inside[1].expandtabs(4)) <= indent:
            return []  # OCR lost the indents, so it is not certain which "if" an "else" belongs to
        if word == "if":
            for deeper in [d for d in open_ if d >= indent]:
                del open_[deeper]
            open_[indent] = dict(branches=[], good=True)
            found.append(open_[indent])
        chain = open_.get(indent)
        if chain is None:
            continue
        test = None if word == "else" else condition(rest)
        chain["good"] &= bool(body.strip()) and (word == "else" or test is not None)
        chain["branches"].append((test, body.strip()))
        if word == "else":
            del open_[indent]
    return [c["branches"] for c in found if c["good"]]


def samples(branches, text):
    """Numbers that reach the difficult places of these conditions."""
    tests = [t for t, _ in branches if t]
    names = sorted({n for _, some in tests for n in some})
    numbers = sorted({n.value for tree, _ in tests for n in ast.walk(tree) if isinstance(n, ast.Constant)})
    mods = [n.right.value for tree, _ in tests for n in ast.walk(tree)
            if isinstance(n, ast.BinOp) and isinstance(n.op, ast.Mod) and isinstance(n.right, ast.Constant)]
    if len(names) == 1:
        name = names[0]
        if mods:
            top = max(mods)
            picked = sorted({top, *(m * k for m in mods for k in (1, 3) if m), *(m + 1 for m in mods)})[:8]
            if top >= 100 and all(m and top % m == 0 for m in mods):  # 2004 and 2100 are clearer than the years 4 and 100
                picked = [v + 5 * top for v in picked]
        else:
            whole = re.search(rf"\b{re.escape(name)}\s*=\s*(?:int\s*\(|\w+\.nextInt|parseInt|len\s*\()|\bint\b[^;=()\n]*\b{re.escape(name)}\b", text)
            between = [] if whole else [(a + b) / 2 for a, b in zip(numbers, numbers[1:]) if b - a <= 1]
            picked = sorted({*numbers, *between, *([numbers[0] - 1, numbers[-1] + 1] if numbers else [])})[:12]
        return [{name: v} for v in picked]
    if len(names) in (2, 3) and not numbers:
        ties = [(2, 2)] if len(names) == 2 else [(2, 2, 1), (2, 1, 2), (1, 2, 2)]  # ">=" and ">" differ only there
        return [dict(zip(names, p)) for p in [*permutations(range(1, len(names) + 1)), *ties]]
    return []


def reached(branches, names):
    return next((body for test, body in branches if test is None or value(test[0], names)), "no branch, so nothing here runs")


def changed_branches(text, corrected):
    """[(input, where the student's conditions lead, where the corrected ones lead)] for the inputs where they differ.

    None when the two programs cannot be compared this way. An empty list means that the correction changes nothing.
    """
    old, new = chains(text), chains(corrected)
    if not old or len(old) != len(new) or [b for c in old for _, b in c] != [b for c in new for _, b in c]:
        return None
    rows, changed = [], False
    for a, b in zip(old, new):
        if [t and ast.dump(t[0]) for t, _ in a] == [t and ast.dump(t[0]) for t, _ in b]:
            continue
        changed = True
        tried = samples(a + b, text)
        if not tried:
            return None
        for names in tried:
            try:
                one, two = reached(a, names), reached(b, names)
            except (ArithmeticError, TypeError, KeyError):
                return None
            if one != two:
                rows.append((", ".join(f"{k} = {v:g}" for k, v in names.items()), one, two))
    return rows if changed else None


def gaps(text, question=""):
    """Decimal numbers that fall between two limits into a branch that neither neighbour reaches, such as 89.5 for <= 89 and >= 90.

    Only for a value that the program reads as a decimal number, and not when the question itself gives both limits.
    """
    if re.search(r"\b(whole|integers?)\b", question, re.I):
        return []
    given, found = {float(n) for n in re.findall(r"\d+(?:\.\d+)?", question)}, []
    for branches in chains(text):
        tests = [t for t, _ in branches if t]
        names = sorted({n for _, some in tests for n in some})
        if len(names) != 1 or any(isinstance(n, ast.Mod) for tree, _ in tests for n in ast.walk(tree)):
            continue
        name = re.escape(names[0])
        if not re.search(rf"\b{name}\s*=\s*(?:float\s*\(|parseFloat|Number\s*\(|\w+\.next(?:Double|Float))|\b(?:float|double)\b[^;=()\n]*\b{name}\b", text):
            continue
        numbers = sorted({n.value for tree, _ in tests for n in ast.walk(tree) if isinstance(n, ast.Constant)})
        for a, b in zip(numbers, numbers[1:]):
            if b - a > 1 or {float(a), float(b)} <= given:
                continue
            try:
                low, middle, high = (reached(branches, {names[0]: v}) for v in (a, (a + b) / 2, b))
            except (ArithmeticError, TypeError, KeyError):
                continue
            if middle not in (low, high):
                found.append(f"{names[0]} = {(a + b) / 2:g} goes to: {middle}, but {a:g} goes to: {low} and {b:g} goes to: {high}")
    return found


def branch_facts(text):
    rows = []
    for branches in chains(text):
        for names in samples(branches, text):
            try:
                goes = reached(branches, names)
            except (ArithmeticError, TypeError, KeyError):
                continue
            rows.append(f"{', '.join(f'{k} = {v:g}' for k, v in names.items())} goes to: {goes}")
    return rows


def formula_facts(text, python=True):
    """What the student's formulas give for two sets of numbers. A model tends to calculate the right formula, not the written one."""
    formulas = []
    for row in text.splitlines():
        row = re.sub(r"(?:^|\s)#.*$" if python else r"//.*$", "", row)
        match = re.match(r"\s*(?:(?:int|float|double|long|let|var|const)\s+)?([A-Za-z_]\w*)\s*=(?!=)\s*(.+?)\s*;?\s*$", row)
        if not match:
            continue
        try:
            tree = ast.parse(match[2], mode="eval").body
        except (SyntaxError, ValueError, RecursionError, MemoryError):
            continue
        names = {n.id for n in ast.walk(tree) if isinstance(n, ast.Name)}
        operators = [n.op for n in ast.walk(tree) if isinstance(n, ast.BinOp)]
        plain = (ast.BinOp, ast.UnaryOp, ast.USub, ast.Name, ast.Load, ast.Constant, *MATHS)
        if not all(isinstance(n, plain) and type(getattr(n, "value", 0)) in (int, float) for n in ast.walk(tree)):
            continue
        # Python and C divide whole numbers differently. A total that grows in a loop is not a formula.
        if operators and names and match[1] not in names and (python or not any(isinstance(o, (ast.Div, ast.FloorDiv)) for o in operators)):
            formulas.append((match[1], match[2].strip(), tree, sorted(names)))
    rows = []
    for start in ((7, 2, 5, 3, 11, 4), (4, 10, 3, 6, 5, 9)):
        known, used, results = {}, {}, []
        numbers = iter(start)
        for name, written, tree, names in formulas[:8]:
            try:
                for n in names:
                    if n not in known:
                        known[n] = used[n] = next(numbers)
                known[name] = value(tree, known)
            except (StopIteration, ArithmeticError, TypeError, ValueError):
                continue
            results.append(f"`{name} = {written}` gives {known[name]:.6g}")
        if results:
            rows.append(f"{', '.join(f'{k} = {v}' for k, v in used.items())}: " + "; ".join(results))
    return rows


KINDS = {int: "a whole number", float: "a decimal number (float)", str: "text (string)", bool: "True or False", list: "a list", dict: "a dictionary",
         tuple: "a tuple", set: "a set"}
TURNS = dict(int="a whole number", float="a decimal number (float)", str="text (string)", list="a list", tuple="a tuple", set="a set")


def type_facts(text):
    """Which type goes into each conversion of a Python program, and which variables are text from input()."""
    kinds, found = {}, []
    for row in text.splitlines():
        match = re.match(r"\s*([A-Za-z_]\w*)\s*=(?!=)\s*(.+?)\s*(?:\s#.*)?$", row)
        try:
            tree = ast.parse(match[2], mode="eval").body if match else None
        except (SyntaxError, ValueError, RecursionError, MemoryError):
            tree = None
        for call in re.finditer(r"\b(int|float|str|list|tuple|set)\(\s*([A-Za-z_]\w*)\s*\)", row):
            if call[2] in kinds:
                found.append(f"`{call[0]}` turns `{call[2]}`, which holds {kinds[call[2]]}, into {TURNS[call[1]]}.")
        if not match:
            continue
        kinds.pop(match[1], None)
        try:
            literal = ast.literal_eval(tree) if tree is not None else None
        except (ValueError, TypeError, SyntaxError, MemoryError, RecursionError):
            literal = None
        name = tree.func.id if isinstance(tree, ast.Call) and isinstance(tree.func, ast.Name) else ""
        if type(literal) in KINDS:
            kinds[match[1]] = f"{KINDS[type(literal)]}, {match[2][:40]}"
        elif name == "input":
            kinds[match[1]] = "text (string) from input()"
        elif name in TURNS:
            kinds[match[1]] = TURNS[name]
    return list(dict.fromkeys(found))[:12]


def open_lines(text):
    """Python lines such as "if k % 2 == 0" without the colon. In a record this can also be a reading error."""
    found = []
    for row in text.splitlines():
        row = re.sub(r"\s#.*$", "", html.unescape(row)).strip()
        match = re.match(r"(?:if|elif|while)\b\s*(.+)$", row)
        if row == "else" or not row.endswith((":", "{", "\\", "and", "or", ",")) and (
                match and condition(match[1]) or re.fullmatch(r"for \w+ in (?:range\(.*\)|\w+)", row)):
            found.append(f"no colon at the end of this line: {row}")
    return found


def conversion_gaps(text, question):
    """A conversion that the question names ("a float to a string") and that no line of a Python program does.

    Only when the type of every converted variable is known. Otherwise nothing can be said.
    """
    words = {"float": "float", "decimal": "float", "integer": "int", "int": "int", "string": "str"}
    kinds = "|".join(words)
    wanted = {(words[a.lower()], words[b.lower()]) for a, b in
              re.findall(rf"\b(?:an?|the)\s+({kinds})\b[^.,;]{{0,30}}?\b(?:in)?to\s+(?:an?\s+)?({kinds})\b", question, re.I)}
    code = [re.sub(r"\s#.*$", "", r) for r in text.splitlines()]
    calls = sum(len(re.findall(r"\b(?:int|float|str)\(", r)) for r in code)
    lines = type_facts("\n".join(code))
    if not wanted or not lines or calls != len(lines):
        return []
    names = dict(float="a decimal number (float)", int="a whole number", str="text (string)")
    return [f"the question wants {names[a]} changed into {names[b]}, but no line does this" for a, b in sorted(wanted)
            if a != b and not any(f"holds {names[a]}" in line and line.endswith(f"into {names[b]}.") for line in lines)]


def unused_facts(text):
    """Python variables that get a value and are never read again."""
    rows = [re.sub(r"\s#.*$", "", r) for r in html.unescape(text).splitlines()]
    result = []
    for row in rows:
        match = re.match(r"\s*([A-Za-z_]\w*)\s*=(?!=)\s*\S", row)
        # The name in "Input: price = 5" or in a sentence is not a program line, so any other mention counts as used.
        if match and match[1] != "_" and len(re.findall(rf"\b{re.escape(match[1])}\b", "\n".join(rows))) == 1:
            result.append(f"`{match[1]}` gets a value but the program never uses it.")
    return result


def syntax_fact(text):
    """What Python says about uploaded code that it cannot read. The code is read, never run."""
    rows = ["pass" if re.match(r"[%!?]", r.lstrip()) and not r[:1].isspace() else r for r in text.splitlines()]
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            ast.parse("\n".join(rows))
    except SyntaxError as exc:
        line = rows[exc.lineno - 1].strip() if exc.lineno and exc.lineno <= len(rows) else ""
        return f"Python cannot read this program: {exc.msg}. It stops at or just after this line: {line}"
    except (ValueError, RecursionError, MemoryError):
        pass
    return ""


def facts(text, python=True, uploaded=False):
    """Text for the model, or an empty string."""
    if not uploaded:
        text = html.unescape(text)  # OCR can write &lt; for <
    found = branch_facts(text)[:40]
    parts = [syntax] if python and uploaded and (syntax := syntax_fact(text)) else []
    if found:
        parts.append("If the variables hold numbers, the student's conditions lead here. Compare each row with what the question wants:\n"
                     + "\n".join(found))
    if formulas := formula_facts(text, python):
        parts.append("If the variables hold numbers, the student's formulas, exactly as written, give these results. Use these numbers in tries and work "
                     "out from the question what the right results are:\n" + "\n".join(formulas))
    if python and (types := type_facts(text)):
        parts.append("Compare the types with the goal. Is each value that the goal names converted?\n" + "\n".join(types))
    if python and (unused := unused_facts(text)):
        parts.append("This can be right or wrong. Check it against the goal:\n" + "\n".join(unused))
    return "\n".join(parts)
