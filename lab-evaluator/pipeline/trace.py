"""What a simple Python program displays for given inputs, worked out without running it.

A small model often calculates a program wrongly. So this module reads the syntax tree and works out each step itself.
Student code is never executed: there is no exec, eval, import, file, network or attribute access here. Only the numbers,
texts, lists and functions named below are known. Everything else raises Unknown, and then the model must judge alone.
Steps, sizes and depth are limited, so a program that never ends or grows cannot hold up the evaluation.
"""
import ast
import itertools
import operator
import re
import textwrap
import warnings

STEPS, SIZE, DEPTH = 20000, 5000, 25
NUMBER = 10 ** 15
further = None  # v0 0.3: follow.py, which knows more of Python. V2.2 and older versions of v0 never set it


class Unknown(Exception):
    """The program uses something that is not known here."""


class Stops(Exception):
    """The student's program would stop with this error."""


class Leave(Exception):
    def __init__(self, kind, value=None):
        self.kind, self.value = kind, value


class Kind:
    """The result of type(x)."""

    def __init__(self, value):
        self.name = type(value).__name__

    def __str__(self):
        return f"<class '{self.name}'>"

    __repr__ = __str__

    def __eq__(self, other):
        return isinstance(other, Kind) and other.name == self.name

    def __hash__(self):
        return hash(self.name)


BINARY = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul, ast.Div: operator.truediv,
          ast.FloorDiv: operator.floordiv, ast.Mod: operator.mod, ast.Pow: operator.pow}
COMPARE = {ast.Lt: operator.lt, ast.LtE: operator.le, ast.Gt: operator.gt, ast.GtE: operator.ge, ast.Eq: operator.eq, ast.NotEq: operator.ne,
           ast.In: lambda a, b: a in b, ast.NotIn: lambda a, b: a not in b, ast.Is: lambda a, b: a is b, ast.IsNot: lambda a, b: a is not b}
PLAIN = (int, float, str, bool, list, tuple, dict, set, range, type(None), Kind)
FUNCTIONS = dict(int=int, float=float, str=str, bool=bool, len=len, abs=abs, min=min, max=max, sum=sum, round=round, sorted=sorted, list=list,
                 tuple=tuple, set=set, dict=dict, range=range, reversed=lambda v: list(reversed(v)), enumerate=lambda v, start=0: list(enumerate(v, start)),
                 zip=lambda *v: list(zip(*v)), divmod=divmod, ord=ord, chr=chr, repr=repr)
TEXT = set("upper lower title capitalize swapcase strip lstrip rstrip replace split rsplit join find rfind index count startswith endswith "
           "isdigit isalpha isalnum isupper islower isspace casefold splitlines partition".split())
LISTS = set("append extend insert remove pop index count sort reverse copy clear".split())
DICTS = set("keys values items get update pop copy".split())
SETS = set("add remove discard union intersection difference copy".split())
ERRORS = (TypeError, ValueError, ZeroDivisionError, IndexError, KeyError, AttributeError, OverflowError)


class Program:
    def __init__(self, tree, inputs, fixed=None):
        self.tree, self.inputs, self.fixed = tree, iter(inputs), fixed or {}
        self.names, self.out, self.steps, self.depth, self.at = {}, [], 0, 0, 0

    def run(self):
        """(displayed text, name of the error or None)"""
        try:
            self.block(self.tree.body, self.names)
        except Stops as exc:
            return "".join(self.out), str(exc)
        except Leave:
            raise Unknown("return outside a function") from None
        except (RecursionError, MemoryError):
            raise Unknown("too deep") from None
        return "".join(self.out), None

    # ---- limits ----

    def step(self):
        self.steps += 1
        if self.steps > STEPS:
            raise Unknown("too many steps")

    def small(self, value):
        if isinstance(value, (int, float)) and not isinstance(value, bool) and value == value and abs(value) > NUMBER:
            raise Unknown("a very large number")
        if isinstance(value, (str, list, tuple, dict, set, range)) and len(value) > SIZE:
            raise Unknown("a very large value")
        if not isinstance(value, PLAIN):
            raise Unknown("another kind of value")
        return value

    def call(self, function, *values, **named):
        """One harmless operation on plain values. The errors of Python are the errors of the student's program."""
        for value in (*values, *named.values()):
            if isinstance(value, str) and function in (format, operator.mod) and re.search(r"\d{4}", value):
                raise Unknown("a wide format")
        try:
            return self.small(function(*values, **named))
        except ERRORS as exc:
            raise Stops(type(exc).__name__) from None

    # ---- statements ----

    def block(self, body, names):
        for node in body:
            self.statement(node, names)

    def store(self, target, value, names):
        if isinstance(target, ast.Name):
            names[target.id] = value
        elif isinstance(target, (ast.Tuple, ast.List)) and not any(isinstance(t, ast.Starred) for t in target.elts):
            values = self.call(list, value)
            if len(values) != len(target.elts):
                raise Stops("ValueError")
            for one, item in zip(target.elts, values):
                self.store(one, item, names)
        elif isinstance(target, ast.Subscript):
            box, key = self.value(target.value, names), self.value(target.slice, names)
            if not isinstance(box, (list, dict)):
                raise Stops("TypeError")
            try:
                box[key] = value
            except ERRORS as exc:
                raise Stops(type(exc).__name__) from None
            self.small(box)
        else:
            raise Unknown("an assignment")

    def statement(self, node, names):
        self.step()
        self.at = node.lineno
        if isinstance(node, ast.Assign):
            value = self.value(node.value, names)
            for target in node.targets:
                if names is self.names and isinstance(target, ast.Name) and (node.lineno, target.id) in self.fixed:
                    value = self.fixed[node.lineno, target.id]
                self.store(target, value, names)
        elif isinstance(node, ast.AnnAssign) and node.value is not None:
            self.store(node.target, self.value(node.value, names), names)
        elif isinstance(node, ast.AugAssign) and type(node.op) in BINARY:
            self.store(node.target, self.binary(node.op, self.value(node.target, names), self.value(node.value, names)), names)
        elif isinstance(node, ast.Expr):
            self.value(node.value, names)
        elif isinstance(node, ast.If):
            self.block(node.body if self.value(node.test, names) else node.orelse, names)
        elif isinstance(node, (ast.For, ast.While)):
            self.loop(node, names)
        elif isinstance(node, ast.FunctionDef):
            if node.decorator_list or node.args.vararg or node.args.kwarg or node.args.kwonlyargs:
                raise Unknown("a special function")
            names[node.name] = node
        elif isinstance(node, ast.Return):
            raise Leave("return", self.value(node.value, names) if node.value else None)
        elif isinstance(node, ast.Break):
            raise Leave("break")
        elif isinstance(node, ast.Continue):
            raise Leave("continue")
        elif isinstance(node, ast.Try) and not node.finalbody:
            try:
                self.block(node.body, names)
            except Stops as exc:
                wanted = next((h for h in node.handlers if h.type is None or isinstance(h.type, ast.Name) and h.type.id in (str(exc), "Exception")), None)
                if wanted is None or wanted.name:
                    raise
                self.block(wanted.body, names)
            else:
                self.block(node.orelse, names)
        elif not isinstance(node, (ast.Pass, ast.Global)):
            raise Unknown(type(node).__name__)

    def loop(self, node, names):
        def rounds():
            if isinstance(node, ast.For):
                values = self.value(node.iter, names)
                if not isinstance(values, (list, tuple, str, range, dict, set)):
                    raise Stops("TypeError")
                for value in list(values):
                    self.store(node.target, value, names)
                    yield
            else:
                while self.value(node.test, names):
                    yield
        for _ in rounds():
            self.step()
            try:
                self.block(node.body, names)
            except Leave as exc:
                if exc.kind == "break":
                    return
                if exc.kind != "continue":
                    raise
        self.block(node.orelse, names)

    # ---- values ----

    def binary(self, op, a, b):
        if type(op) not in BINARY:
            raise Unknown("an operator")
        if isinstance(op, ast.Pow) and not (isinstance(a, (int, float)) and isinstance(b, (int, float)) and abs(a) < 10 ** 6 and abs(b) <= 40):
            raise Unknown("a large power")
        if isinstance(op, ast.Mult) and any(isinstance(x, (str, list, tuple)) for x in (a, b)) and any(isinstance(x, int) and x > SIZE for x in (a, b)):
            raise Unknown("a very large value")
        return self.call(BINARY[type(op)], a, b)

    def value(self, node, names):
        self.step()
        self.depth += 1
        try:
            if self.depth > DEPTH * 8:
                raise Unknown("too deep")
            return self.small(self._value(node, names)) if not isinstance(node, ast.Call) else self._value(node, names)
        finally:
            self.depth -= 1

    def _value(self, node, names):
        if isinstance(node, ast.Constant):
            return node.value
        if isinstance(node, ast.Name):
            for place in (names, self.names):
                if node.id in place:
                    if isinstance(place[node.id], ast.FunctionDef):
                        raise Unknown("a function as a value")
                    return place[node.id]
            if node.id in FUNCTIONS or node.id in ("print", "input", "type"):
                raise Unknown("a built-in function as a value")
            raise Stops("NameError")
        if isinstance(node, ast.BinOp):
            return self.binary(node.op, self.value(node.left, names), self.value(node.right, names))
        if isinstance(node, ast.BoolOp):
            for part in node.values:
                result = self.value(part, names)
                if bool(result) != isinstance(node.op, ast.And):
                    break
            return result
        if isinstance(node, ast.UnaryOp):
            inner = self.value(node.operand, names)
            if isinstance(node.op, ast.Not):
                return not inner
            return self.call({ast.USub: operator.neg, ast.UAdd: operator.pos}.get(type(node.op)) or self.refuse, inner)
        if isinstance(node, ast.Compare):
            left = self.value(node.left, names)
            for op, right in zip(node.ops, node.comparators):
                right = self.value(right, names)
                if not self.call(COMPARE[type(op)], left, right):
                    return False
                left = right
            return True
        if isinstance(node, ast.IfExp):
            return self.value(node.body if self.value(node.test, names) else node.orelse, names)
        if isinstance(node, (ast.List, ast.Tuple, ast.Set)):
            return self.call({ast.List: list, ast.Tuple: tuple, ast.Set: set}[type(node)], [self.value(e, names) for e in node.elts])
        if isinstance(node, ast.Dict) and None not in node.keys:
            return self.call(dict, [(self.value(k, names), self.value(v, names)) for k, v in zip(node.keys, node.values)])
        if isinstance(node, ast.Subscript):
            box = self.value(node.value, names)
            if isinstance(node.slice, ast.Slice):
                key = self.call_slice(node.slice, names)
            else:
                key = self.value(node.slice, names)
            return self.call(operator.getitem, box, key)
        if isinstance(node, ast.JoinedStr):
            return "".join(self.value(v, names) for v in node.values)
        if isinstance(node, ast.FormattedValue):
            shown = self.value(node.value, names)
            shown = {115: str, 114: repr}.get(node.conversion, lambda v: v)(shown)
            return self.call(format, shown, self.value(node.format_spec, names)) if node.format_spec else str(shown)
        if isinstance(node, ast.ListComp) and len(node.generators) == 1 and not node.generators[0].is_async:
            part, inner, result = node.generators[0], dict(names), []
            for item in self.call(list, self.value(part.iter, names)):
                self.store(part.target, item, inner)
                if all(self.value(test, inner) for test in part.ifs):
                    result.append(self.value(node.elt, inner))
            return result
        if isinstance(node, ast.Call):
            return self.function(node, names)
        if isinstance(node, ast.Attribute) and node.attr == "__name__":
            kind = self.value(node.value, names)
            if isinstance(kind, Kind):
                return kind.name
        raise Unknown(type(node).__name__)

    def refuse(self, *_):
        raise Unknown("an operator")

    def call_slice(self, node, names):
        return slice(*(self.value(p, names) if p else None for p in (node.lower, node.upper, node.step)))

    def function(self, node, names):
        if any(isinstance(a, ast.Starred) for a in node.args) or any(k.arg is None for k in node.keywords):
            raise Unknown("star arguments")
        if isinstance(node.func, ast.Attribute):
            box, method = self.value(node.func.value, names), node.func.attr
            allowed = {str: TEXT | {"format"}, list: LISTS, dict: DICTS, set: SETS}.get(type(box), set())
            values, named = [self.value(a, names) for a in node.args], {k.arg: self.value(k.value, names) for k in node.keywords}
            if method not in allowed:
                if not hasattr(type(box), method):
                    raise Stops("AttributeError")
                raise Unknown(f"the method {method}")
            if method == "format" and re.search(r"\d{4}|[.\[]\w*[_a-zA-Z]", " ".join(re.findall(r"\{[^}]*\}", box))):
                raise Unknown("a special format")
            if method == "replace" and len(values) > 1 and isinstance(values[1], str) and len(box) * len(values[1]) > SIZE * 10:
                raise Unknown("a very large value")
            result = self.call(lambda *v, **k: self.listed(getattr(box, method)(*v, **k)), *values, **named)
            self.small(box)
            return result
        if not isinstance(node.func, ast.Name):
            raise Unknown("a call")
        name = node.func.id
        own = names.get(name, self.names.get(name))
        if isinstance(own, ast.FunctionDef):
            return self.own(own, node, names)
        if own is not None:
            raise Stops("TypeError")  # str = "text", and later str(5)
        if name == "map" and len(node.args) == 2 and isinstance(node.args[0], ast.Name) and node.args[0].id in ("int", "float", "str"):
            return [self.call(FUNCTIONS[node.args[0].id], v) for v in self.call(list, self.value(node.args[1], names))]
        values, named = [self.value(a, names) for a in node.args], {k.arg: self.value(k.value, names) for k in node.keywords}
        if name == "print":
            if set(named) - {"sep", "end", "flush"}:
                raise Unknown("print options")
            ends = [named.get(k, d) for k, d in (("sep", " "), ("end", "\n"))]
            sep, end = (d if v is None else v for v, d in zip(ends, (" ", "\n")))
            self.out.append(self.call(lambda: sep.join(map(str, values)) + end))
            if sum(map(len, self.out)) > SIZE:
                raise Unknown("a long output")
            return None
        if name == "input":
            try:
                return next(self.inputs)
            except StopIteration:
                raise Unknown("more input") from None
        if name == "type" and len(values) == 1:
            return Kind(values[0])
        if name == "isinstance":
            raise Unknown("isinstance")
        if name not in FUNCTIONS:
            raise Stops("NameError") if not hasattr(__import__("builtins"), name) else Unknown(f"the function {name}")
        if name == "range" and any(isinstance(v, int) and abs(v) > SIZE for v in values):
            raise Unknown("a very long loop")
        return self.call(FUNCTIONS[name], *values, **named)

    @staticmethod
    def listed(result):
        return list(result) if type(result).__name__ in ("dict_keys", "dict_values", "dict_items") else result

    def own(self, function, node, names):
        parameters = [a.arg for a in function.args.args]
        values = [self.value(a, names) for a in node.args]
        if len(values) > len(parameters) or any(k.arg not in parameters for k in node.keywords):
            raise Stops("TypeError")
        inner = dict(zip(parameters, values)) | {k.arg: self.value(k.value, names) for k in node.keywords}
        for name, default in zip(parameters[::-1], function.args.defaults[::-1]):
            inner.setdefault(name, self.value(default, self.names)) if name not in inner else None
        if len(inner) < len(parameters):
            raise Stops("TypeError")
        self.depth += 8
        try:
            if self.depth > DEPTH * 8:
                raise Unknown("too deep")
            self.block(function.body, inner)
        except Leave as exc:
            if exc.kind != "return":
                raise
            return exc.value
        finally:
            self.depth -= 8
        return None


# ---- inputs ----

def parsed(text):
    """The syntax tree, or None. Notebook commands such as "%matplotlib" are left out."""
    rows = ["pass" if re.match(r"[%!?]", r) else r for r in textwrap.dedent(text).splitlines()]
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            return ast.parse("\n".join(rows))
    except (SyntaxError, ValueError, RecursionError, MemoryError):
        return None


def slots(tree):
    """What the program is given: [("input" or "fixed", kind, key)] in the order of the program, or None when that is not certain."""
    parents = {child: node for node in ast.walk(tree) for child in ast.iter_child_nodes(node)}
    found = []
    for node in sorted((n for n in ast.walk(tree) if isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and n.func.id == "input"),
                       key=lambda n: (n.lineno, n.col_offset)):
        above, kind = parents.get(node), "text"
        up = above
        while up is not None:
            if isinstance(up, (ast.For, ast.While, ast.FunctionDef, ast.If, ast.ListComp, ast.Try)):
                return None  # the number of inputs is not certain
            up = parents.get(up)
        if isinstance(above, ast.Call) and isinstance(above.func, ast.Name) and above.func.id in ("int", "float"):
            kind = above.func.id
        elif isinstance(above, ast.Attribute):
            return None
        found.append(("input", kind, None))
    if found:
        return found
    changed = [n.id for n in ast.walk(tree) if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Store)]
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            if changed.count(node.targets[0].id) > 1:
                continue  # total = 0 before a loop is not an input
            try:
                literal = ast.literal_eval(node.value)
            except (ValueError, SyntaxError, TypeError):
                continue
            kind = {int: "int", float: "float", str: "text"}.get(type(literal))
            if kind:
                found.append(("fixed", kind, (node.lineno, node.targets[0].id)))
    return found


def trials(tree, given, limit=14):
    """Lists of values that show most mistakes: the limits in the conditions, ties, each number as the largest, zero, a decimal."""
    limits, mods = set(), set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Compare):
            limits |= {n.value for n in (node.left, *node.comparators) if isinstance(n, ast.Constant) and type(n.value) in (int, float)}
        if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Mod) and isinstance(node.right, ast.Constant) and type(node.right.value) is int:
            mods.add(node.right.value)
    numbers = [i for i, (_, kind, _) in enumerate(given) if kind != "text"]
    words, own = itertools.cycle(("Ravi Kumar", "hello world", "Lab")), values_of(tree)
    # A fixed text stays as the student wrote it, because other lines can depend on it: s.replace("Python", "Java").
    base = [own.get(key, "text") if place == "fixed" and kind == "text" else next(words) if kind == "text" else 7 for place, kind, key in given]
    if len(numbers) == 1:
        decimal = given[numbers[0]][1] == "float"
        top = max(mods, default=0)
        picked = [6, 7, 0, -4]
        if top >= 100:
            picked = [2024, 2023, 1900, 2000]
        picked += [v for n in sorted(limits) if n not in (0, 1) and n < 1000 and n not in mods for v in ((n, n - 1, n + .5) if decimal else (n, n - 1))]
        rows = [(v,) for v in picked]
    elif len(numbers) == 2:
        rows = [(9, 4), (4, 9), (7, 7), (15, 2)]
    elif len(numbers) == 3:
        rows = [(3, 5, 8), (8, 5, 3), (5, 8, 3), (3, 8, 5), (5, 3, 8), (8, 3, 5), (8, 8, 3), (3, 8, 8), (8, 3, 8), (6, 6, 6)]
    else:
        rows = [tuple(range(3, 3 + 2 * len(numbers), 2)), tuple(range(12, 12 - len(numbers), -1))] if numbers else [()]
    result = [[own[key] for _, _, key in given]] if given and all(key in own for _, _, key in given) else []  # the student's own values first
    for row in rows[:limit]:
        values = list(base)
        for i, v in zip(numbers, row):
            values[i] = float(v) if given[i][1] == "float" else int(v)
        if values not in result:
            result.append(values)
    return result


def values_of(tree):
    """{(line, name): fixed value} for lines such as n = 5."""
    found = {}
    for node in tree.body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            try:
                found[node.lineno, node.targets[0].id] = ast.literal_eval(node.value)
            except (ValueError, SyntaxError, TypeError):
                pass
    return found


def described(tree, given, values):
    """"a = 9, b = 4" for the values of one test."""
    if given is None:
        return values.words  # follow.py
    names = [key[1] if key else None for _, _, key in given]
    if any(place == "input" for place, _, _ in given):
        targets = {id(n): node.targets[0].id for node in ast.walk(tree) if isinstance(node, ast.Assign) and isinstance(node.targets[0], ast.Name)
                   for n in ast.walk(node.value) if isinstance(n, ast.Call)}
        calls = sorted((n for n in ast.walk(tree) if isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and n.func.id == "input"),
                       key=lambda n: (n.lineno, n.col_offset))
        names = [targets.get(id(c)) for c in calls]
    return ", ".join(f"{n} = {v!r}" if n else repr(v) for n, v in zip(names, values)) or "no input"


def stops_at(text):
    """(line number, name of the error) when the program stops for every test, otherwise None."""
    tree = parsed(text)
    given = tree and slots(tree)
    if given is None:
        return further.stops_at(tree) if further and tree else None
    places = set()
    for values in trials(tree, given):
        texts = [str(v) for v, (place, _, _) in zip(values, given) if place == "input"]
        program = Program(tree, texts, {key: v for v, (place, _, key) in zip(values, given) if place == "fixed"})
        if further:
            program = further.Wide(tree, 0, texts, program.fixed)
        try:
            _, error = program.run()
        except Unknown:
            return None
        if error is None:
            return None
        places.add((program.at, error))
    return places.pop() if len(places) == 1 else None


def shown(tree, given, values):
    """(displayed text, error or None) for these values, or None when it is not known."""
    texts = [str(v) for v, (place, _, _) in zip(values, given) if place == "input"]
    fixed = {key: v for v, (place, _, key) in zip(values, given) if place == "fixed"}
    if further:
        return further.shown(tree, texts, fixed)
    try:
        return Program(tree, texts, fixed).run()
    except Unknown:
        return None


def outputs(text, tests=None):
    """[(values, displayed text, error or None)], or None when this program cannot be worked out here."""
    tree = parsed(text)
    if tree is None:
        return None
    given = slots(tree)
    if given is None:
        return further.runs(tree) if further and tests is None else None
    rows = []
    for values in tests if tests is not None else trials(tree, given):
        if len(values) != len(given):
            return None
        result = shown(tree, given, values)
        if result is None:
            return further.runs(tree) if further and tests is None else None
        rows.append((values, *result))
    return rows


def said(output, error):
    text = " / ".join(r.strip() for r in output.splitlines() if r.strip())
    return (text + (" / " if text else "") + f"then it stops with {error}") if error else text or "nothing"


def compared(text, corrected):
    """[(values, output now, output with the correction)] where they differ. None when it is not known, [] when nothing changes."""
    one, two = parsed(text), parsed(corrected)
    if one is None or two is None:
        return None
    given, after = slots(one), slots(two)
    if further and given is None and after is None:
        return further.compared(one, two)
    if given is None or after is None or [g[0] for g in given] != [g[0] for g in after] or not given and not after and ast.dump(one) == ast.dump(two):
        return None
    tests = trials(one, given)
    tests += [t for t in trials(two, after) if t not in tests]
    rows = []
    for values in tests:
        def fit(kinds):
            return [v if k == "text" or isinstance(v, str) else float(v) if k == "float" else int(v) for v, (_, k, _) in zip(values, kinds)]
        a, b = shown(one, given, fit(given)), shown(two, after, fit(after))
        if a is None or b is None:
            return None
        if a != b:
            rows.append((values, said(*a), said(*b)))
    return rows
