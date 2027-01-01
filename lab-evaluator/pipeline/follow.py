"""v0 0.3: more of Python for trace.py, so that lists, tuples, sets, dictionaries and programs that read many values are worked out by code.

Of 703 uploaded programs of one week trace.py followed 369. For 259 others it only did not know how many values the program asks for, such as
`list(map(int, input().split()))` or an input inside a loop. Then the model calculated each program by hand: 37 requests and ten minutes for one
student, and wrong results for right programs. Here each input() gets a fitting value at the moment when the program asks for it.

As in trace.py nothing is executed: this is a reader of the syntax tree with its own limits, and what it does not know raises Unknown.
It is used only after use() was called, so V2.2 and v0 0.2 work as before.
"""
import ast
import collections
import math
import operator
import re
import string

from . import trace
from .trace import COMPARE, FUNCTIONS, SIZE, Kind, Leave, Program, Stops, Unknown

DEEP, INPUTS, ROUNDS = 90 * 8, 40, 3
BITS = {ast.BitOr: operator.or_, ast.BitAnd: operator.and_, ast.BitXor: operator.xor, ast.LShift: operator.lshift, ast.RShift: operator.rshift}
IN_PLACE = {ast.Add: list.extend, ast.BitOr: lambda a, b: a.update(b)}
METHODS = {
    str: trace.TEXT | set("format zfill center ljust rjust rpartition removeprefix removesuffix istitle isnumeric isdecimal isidentifier expandtabs".split()),
    list: trace.LISTS, tuple: {"count", "index"}, collections.deque: set("append appendleft pop popleft extend clear count".split()),
    dict: trace.DICTS | set("setdefault popitem clear".split()),
    set: trace.SETS | set("update symmetric_difference issubset issuperset isdisjoint clear pop intersection_update difference_update".split()),
    int: {"bit_length"}, float: {"is_integer"}}
METHODS[collections.Counter] = METHODS[dict] | {"most_common", "elements"}
METHODS[collections.defaultdict] = METHODS[dict]
MODULES = {
    "math": {n: getattr(math, n) for n in "sqrt pow floor ceil gcd fabs pi e log log10 log2 sin cos tan radians degrees trunc hypot isqrt prod".split()},
    "string": {n: getattr(string, n) for n in "ascii_lowercase ascii_uppercase ascii_letters digits punctuation".split()},
    "operator": {n: getattr(operator, n) for n in "add sub mul truediv itemgetter".split()},
    "collections": dict(Counter=collections.Counter, defaultdict=collections.defaultdict, deque=collections.deque, OrderedDict=dict),
    "functools": {"reduce": None}}
KINDS = dict(int=int, float=float, str=str, bool=bool, list=list, tuple=tuple, set=set, dict=dict)
MORE = dict(complex=complex, any=any, all=all, pow=pow, bin=bin, hex=hex, oct=oct, frozenset=frozenset)
ROWS = ((4, 8, 2, 8, 5, 4, 9, 1), (9, 1, 7, 3, 12, 6, 2, 5), (15, 6, 15, 10, 3, 6, 8, 2))
SECOND = ((8, 5, 1, 9, 7, 3, 6, 2), (7, 1, 4, 10, 8, 2, 5, 11), (10, 6, 20, 1, 4, 9, 7, 5))  # two values in common with the first row, and others on both sides
PLACES = ((1, 3, 1), (0, 2, 1), (2, 4, 1))  # start, end and step of a slice
WORDS = (("apple", "banana", "cherry", "apple", "mango", "grape"), ("red", "blue", "green", "white", "black", "pink"), ("one", "two", "three", "two", "five", "six"))
SECOND_WORDS = (("banana", "mango", "kiwi", "orange", "pear", "lemon"), ("blue", "white", "grey", "brown", "gold", "silver"), ("two", "three", "ten", "nine", "four", "eight"))
TEXTS = (("hello world", "Ravi", "lab"), ("level", "Sita", "python"), ("Data Science", "Anil", "code"))
NUMBERS = ((7, 12, 3, 20, 5), (12, 5, 8, 4, 30), (4, 9, 15, 6, 2))
LOOKUP = re.compile(r"search|find|remove|delete|discard|count|check|exist|pop|old|which|target|occurr", re.I)
PLACE = re.compile(r"index|position|slice|start|stop|end\b|rotat|times|shift|step", re.I)


class Lazy(list):
    """What map, filter, zip, enumerate and reversed give: it can be walked through, and printing it does not show the values."""

    def __init__(self, values, kind):
        super().__init__(values)
        self.kind = kind


class View(list):
    """dict.keys(), dict.values(), dict.items()"""

    def __init__(self, values, kind):
        super().__init__(values)
        self.kind = kind


class Callable:
    """A function that is used as a value: key=len, a lambda, the name of the student's own function."""

    def __init__(self, run, name="function"):
        self.run, self.name = run, name


class Given(list):
    """The texts that one run typed, with their names."""

    def __init__(self, texts, words):
        super().__init__(texts)
        self.words = words


def text_of(value, inside=False):
    """str() and repr(). The order of a set of texts changes from run to run in Python, so here it is always the same."""
    if isinstance(value, Lazy):
        return f"<{value.kind} object>"
    if isinstance(value, View):
        return f"{value.kind}({text_of(list(value))})"
    parts = lambda v: ", ".join(text_of(x, True) for x in v)
    if type(value) is list:
        return f"[{parts(value)}]"
    if type(value) is tuple:
        return f"({parts(value)}{',' if len(value) == 1 else ''})"
    if isinstance(value, (set, frozenset)):
        shown = f"{{{parts(ordered(value))}}}" if value else ""
        return (shown or "set()") if isinstance(value, set) else f"frozenset({shown})"
    if type(value) is dict:
        return "{" + ", ".join(f"{text_of(k, True)}: {text_of(v, True)}" for k, v in value.items()) + "}"
    if isinstance(value, Callable):
        raise Unknown("a function is displayed")
    return repr(value) if inside else str(value)


def ordered(value):
    return sorted(value, key=repr) if isinstance(value, (set, frozenset)) and any(isinstance(x, (str, tuple)) for x in value) else value


class Wide(Program):
    def __init__(self, tree, trial=0, texts=(), fixed=None, numbers=False):
        super().__init__(tree, (), fixed)
        self.trial, self.supply, self.numbers = trial, list(texts), numbers
        self.parents = {child: node for node in ast.walk(tree) for child in ast.iter_child_nodes(node)}
        self.typed, self.size, self.items, self.turns, self.menu, self.rows, self.places = [], None, [], collections.Counter(), {}, 0, 0
        self.named = collections.defaultdict(set)  # what happens to a name later: int(n), range(n)
        for n in ast.walk(tree):
            if isinstance(n, ast.Call) and isinstance(n.func, ast.Name):
                for a in n.args:
                    for part in ast.walk(a) if n.func.id == "range" else [a]:
                        if isinstance(part, ast.Name):
                            self.named[part.id].add(n.func.id)

    # ---- what the program is given ----

    def about(self, node):
        """How one input() is used in its own statement."""
        up, seen, loop = node, [], False
        while up in self.parents and not isinstance(up, ast.stmt):
            up = self.parents[up]
            seen.append(up)
        calls = {n.func.id for n in ast.walk(up) if isinstance(n, ast.Call) and isinstance(n.func, ast.Name)} | {
            a.id for n in ast.walk(up) if isinstance(n, ast.Call) for a in n.args if isinstance(a, ast.Name)}
        split = next((n for n in seen if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == "split"), None)
        target = up.targets[0] if isinstance(up, ast.Assign) else None
        above = up
        comprehension = next((n for n in seen if isinstance(n, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp))), None)
        if comprehension is not None and not any(p.iter in seen or p.iter is node for p in comprehension.generators):
            loop = True
        whiles = False
        while above in self.parents:
            above = self.parents[above]
            loop, whiles = loop or isinstance(above, (ast.For, ast.While)), whiles or isinstance(above, ast.While)
        name = target.id if isinstance(target, ast.Name) else None
        later = self.named.get(name, set())
        return dict(split=split, loop=loop, whiles=whiles, name=name, count=len(target.elts) if isinstance(target, (ast.Tuple, ast.List)) else None,
                    kind="eval" if calls & {"eval", "literal_eval"} else "float" if "float" in calls or "float" in later else
                    "int" if "int" in calls or "int" in later or "range" in later else None, size="range" in later)

    def choices(self, name):
        """The constants that a menu compares this name with, in the order of the program."""
        if name not in self.menu:
            found = [c.value for n in ast.walk(self.tree) if isinstance(n, ast.Compare) and isinstance(n.left, ast.Name) and n.left.id == name
                     and isinstance(n.ops[0], ast.Eq) for c in n.comparators if isinstance(c, ast.Constant) and not isinstance(c.value, bool)]
            found += [p.value.value for n in ast.walk(self.tree) if isinstance(n, ast.Match) and isinstance(n.subject, ast.Name) and n.subject.id == name
                      for p in ast.walk(n) if isinstance(p, ast.MatchValue) and isinstance(p.value, ast.Constant)]
            self.menu[name] = list(dict.fromkeys(found))
        return self.menu[name]

    def answer(self, node, prompt):
        about, prompt = self.about(node), str(prompt or "")
        row, number = ROWS[self.trial % 3], about["kind"] in ("int", "float") or about["kind"] is None and self.numbers
        turn = self.turns[node]
        self.turns[node] += 1
        if about["kind"] == "eval":
            values = row[:5]
            low = prompt.lower()
            return repr(set(values) if "set" in low else tuple(values) if "tuple" in low else {"a": 1, "b": 2, "c": 3} if "dict" in low else
                        list(values) if re.search(r"list|element|items|values", low) else values[0])
        if about["split"] is not None:
            count = about["count"] or (self.size if self.size and 0 < self.size <= 8 else 5)
            mark = next((a.value for a in about["split"].args if isinstance(a, ast.Constant) and isinstance(a.value, str)), " ")
            source = (ROWS, SECOND, SECOND[::-1]) if number else (WORDS, SECOND_WORDS, SECOND_WORDS[::-1])
            values = source[min(self.rows, 2)][self.trial % 3][:count]
            self.rows += 1
            self.items += values
            return mark.join(map(str, values))
        menu = self.choices(about["name"]) if about["name"] else []
        if about["whiles"] and turn < len(menu):
            return str(menu[turn])
        if len(menu) > 1 and not about["loop"]:  # "1. ascending 2. descending" without a loop: each run takes another choice
            return str(menu[self.trial % len(menu)])
        if number:
            if about["size"] and not about["loop"] and not PLACE.search(prompt):
                self.size = value = (5, 4, 3)[self.trial % 3]
            elif about["loop"]:
                self.loops = getattr(self, "loops", [])
                if node not in self.loops:
                    self.loops.append(node)  # a second loop that reads values gets other ones than the first
                value = (ROWS, SECOND)[min(self.loops.index(node), 1)][self.trial % 3][turn % 8]
                self.items.append(value)
            elif self.items and PLACE.search(prompt):
                value = PLACES[self.trial % 3][min(self.places, 2)]
                self.places += 1
            elif self.items and not any(isinstance(i, str) for i in self.items):  # a value that is there, and once one that is not
                value = self.items[-2 if len(self.items) > 1 else -1] if self.trial % 3 != 1 else 11
            else:
                before = sum(self.turns.values()) - 1
                value = NUMBERS[self.trial % 3][before % 5]
                if re.search(r"how many|number of|size|length|count|limit|range", prompt, re.I):
                    self.size = value = (5, 4, 3)[self.trial % 3]
            return str(float(value)) if about["kind"] == "float" and self.trial % 3 == 1 else str(value)
        if about["loop"]:
            value = WORDS[self.trial % 3][turn % 6]
            self.items.append(value)
            return value
        words = [i for i in self.items if isinstance(i, str)]
        if words and LOOKUP.search(prompt) and self.trial % 3 != 1:
            return words[-1]
        return TEXTS[self.trial % 3][(sum(self.turns.values()) - 1) % 3]

    def type_in(self, node, prompt):
        if len(self.typed) >= INPUTS:
            raise Unknown("more input")
        text = self.supply.pop(0) if self.supply else self.answer(node, prompt)
        self.typed.append((self.about(node)["name"], text))
        return text

    def given(self):
        words = ", ".join(f"{n} = {t}" if n else t for n, t in self.typed)
        return Given([t for _, t in self.typed], (words or "no input")[:400])

    # ---- limits ----

    def small(self, value):
        if isinstance(value, int) and not isinstance(value, bool) and abs(value) < 10 ** 40 or isinstance(value, (Callable, frozenset, collections.deque, complex)):
            return value
        return super().small(value)

    # ---- statements ----

    def truth(self, value):
        return bool(value)

    def statement(self, node, names):
        if isinstance(node, ast.Import):
            self.step()
            for a in node.names:
                if a.name not in MODULES:
                    raise Unknown("a module")
                names[a.asname or a.name] = Callable(None, "module " + a.name)
        elif isinstance(node, ast.ImportFrom):
            self.step()
            for a in node.names:
                if a.name not in MODULES.get(node.module, ()):
                    raise Unknown("a module")
                names[a.asname or a.name] = self.member(node.module, a.name)
        elif isinstance(node, ast.Delete):
            self.step()
            self.at = node.lineno
            for target in node.targets:
                self.delete(target, names)
        elif isinstance(node, ast.Assert):
            if not self.value(node.test, names):
                raise Stops("AssertionError")
        elif isinstance(node, ast.Raise) and node.exc is not None:
            name = node.exc.func if isinstance(node.exc, ast.Call) else node.exc
            raise Stops(name.id) if isinstance(name, ast.Name) else Unknown("raise")
        elif isinstance(node, ast.Try):
            self.step()
            self.attempt(node, names)
        elif isinstance(node, ast.AugAssign):
            self.step()
            self.at = node.lineno
            old, new = self.value(node.target, names), self.value(node.value, names)
            change = IN_PLACE.get(type(node.op))
            if change and type(old) in (list, set) and (type(old) is list) == isinstance(node.op, ast.Add):
                self.call(change, old, ordered(new))  # a += [1] also changes every other name of the same list
                self.small(old)
            else:
                self.store(node.target, self.binary(node.op, old, new), names)
        elif isinstance(node, ast.Match):
            self.step()
            subject = self.value(node.subject, names)
            for case in node.cases:
                if self.fits(case.pattern, subject, names) and (case.guard is None or self.value(case.guard, names)):
                    self.block(case.body, names)
                    break
        elif isinstance(node, (ast.Global, ast.Nonlocal)):
            if names is not self.names:
                raise Unknown("global names")
        else:
            super().statement(node, names)

    def fits(self, pattern, subject, names):
        """One case of a match statement."""
        if isinstance(pattern, ast.MatchValue):
            return self.call(operator.eq, subject, self.value(pattern.value, names))
        if isinstance(pattern, ast.MatchSingleton):
            return subject is pattern.value
        if isinstance(pattern, ast.MatchOr):
            return any(self.fits(p, subject, names) for p in pattern.patterns)
        if isinstance(pattern, ast.MatchAs):
            if pattern.pattern is not None and not self.fits(pattern.pattern, subject, names):
                return False
            if pattern.name:
                names[pattern.name] = subject
            return True
        raise Unknown("a pattern")

    def attempt(self, node, names):
        try:
            try:
                self.block(node.body, names)
            except Stops as exc:
                for h in node.handlers:
                    kinds = [] if h.type is None else h.type.elts if isinstance(h.type, ast.Tuple) else [h.type]
                    if h.type is None or any(isinstance(k, ast.Name) and k.id in (str(exc), "Exception", "BaseException") or isinstance(k, ast.Name)
                                             and (k.id, str(exc)) in (("LookupError", "KeyError"), ("LookupError", "IndexError"), ("ArithmeticError", "ZeroDivisionError")) for k in kinds):
                        if h.name:
                            if any(isinstance(n, ast.Name) and n.id == h.name for b in h.body for n in ast.walk(b)):
                                raise Unknown("the text of an error") from None
                        self.block(h.body, names)
                        break
                else:
                    raise
            else:
                self.block(node.orelse, names)
        finally:
            self.block(node.finalbody, names)

    def delete(self, target, names):
        if isinstance(target, ast.Name):
            if target.id not in names:
                raise Stops("NameError")
            del names[target.id]
        elif isinstance(target, ast.Subscript):
            box = self.value(target.value, names)
            key = self.call_slice(target.slice, names) if isinstance(target.slice, ast.Slice) else self.value(target.slice, names)
            self.change(operator.delitem, box, key)
        elif isinstance(target, (ast.Tuple, ast.List)):
            for one in target.elts:
                self.delete(one, names)
        else:
            raise Unknown("del")

    def change(self, function, *values):
        try:
            function(*values)
        except trace.ERRORS as exc:
            raise Stops(type(exc).__name__) from None
        self.small(values[0])

    def store(self, target, value, names):
        if isinstance(target, (ast.Tuple, ast.List)) and any(isinstance(t, ast.Starred) for t in target.elts):
            values, at = self.walk(value), next(i for i, t in enumerate(target.elts) if isinstance(t, ast.Starred))
            behind = len(target.elts) - at - 1
            if len(values) < at + behind:
                raise Stops("ValueError")
            parts = [*values[:at], values[at:len(values) - behind], *values[len(values) - behind:]]
            for one, item in zip(target.elts, parts):
                self.store(one.value if isinstance(one, ast.Starred) else one, item, names)
        elif isinstance(target, ast.Subscript):
            box = self.value(target.value, names)
            key = self.call_slice(target.slice, names) if isinstance(target.slice, ast.Slice) else self.value(target.slice, names)
            self.change(operator.setitem, box, key, self.walk(value) if isinstance(key, slice) else value)
        else:
            super().store(target, ordered(value) if isinstance(target, (ast.Tuple, ast.List)) else value, names)

    def walk(self, value):
        """The items of something that a loop can walk through."""
        if not isinstance(value, (list, tuple, str, range, dict, set, frozenset, collections.deque)):
            raise Stops("TypeError") if isinstance(value, trace.PLAIN) else Unknown("a loop")
        return list(ordered(value))

    def loop(self, node, names):
        if isinstance(node, ast.While):
            return super().loop(node, names)
        box = self.value(node.iter, names)
        if isinstance(box, list) and type(box) is list:
            items = iter(box)  # a list that grows or shrinks during the loop, as in Python
        else:
            items = iter(self.walk(box))
        size = len(box) if isinstance(box, (dict, set)) else None
        for item in items:
            if size is not None and len(box) != size:
                raise Stops("RuntimeError")
            self.step()
            self.store(node.target, item, names)
            try:
                self.block(node.body, names)
            except Leave as exc:
                if exc.kind == "break":
                    return
                if exc.kind != "continue":
                    raise
        if size is not None and len(box) != size:
            raise Stops("RuntimeError")
        self.block(node.orelse, names)

    # ---- values ----

    def binary(self, op, a, b):
        if isinstance(a, (Callable, Kind)) or isinstance(b, (Callable, Kind)):
            raise Unknown("an operator")
        if type(op) in BITS:
            if isinstance(op, (ast.LShift, ast.RShift)) and not (isinstance(b, int) and 0 <= b < 64):
                raise Unknown("a large shift")
            return self.call(BITS[type(op)], a, b)
        if isinstance(op, ast.Mod) and isinstance(a, str):
            b = tuple(text_of(x) if not isinstance(x, (int, float, str)) else x for x in b) if isinstance(b, tuple) else b if isinstance(b, (int, float, str)) else text_of(b)
        return super().binary(op, a, b)

    def value(self, node, names):
        self.step()
        self.depth += 1
        try:
            if self.depth > DEEP:
                raise Unknown("too deep")
            return self.small(self._value(node, names))
        finally:
            self.depth -= 1

    def member(self, module, name):
        known = MODULES[module][name]
        if name == "reduce":
            return Callable(self.reduce, name)
        if name == "itemgetter":
            return Callable(lambda *keys: Callable(lambda box: self.call(operator.itemgetter(*keys), box)), name)
        if name == "defaultdict":
            return Callable(lambda *kind: self.call(collections.defaultdict, *(KINDS[k.name] if isinstance(k, Kind) else self.refuse() for k in kind)), name)
        return Callable(lambda *v: self.call(known, *v), name) if callable(known) else known

    def reduce(self, function, values, *start):
        items = [*start, *self.walk(values)]
        if not items:
            raise Stops("TypeError")
        result = items[0]
        for item in items[1:]:
            result = self.apply(function, result, item)
        return result

    def apply(self, function, *values, **named):
        self.step()
        if isinstance(function, Kind):
            return self.built_in(function.name, list(values), named)
        if not isinstance(function, Callable) or function.run is None:
            raise Stops("TypeError")
        self.depth += 8
        try:
            if self.depth > DEEP:
                raise Unknown("too deep")
            return self.small(function.run(*values, **named))
        finally:
            self.depth -= 8

    def as_value(self, name, names):
        """A function that is used as a value."""
        if name in KINDS:
            return Kind(KINDS[name]())
        if name in FUNCTIONS or name in MORE or name in ("print", "map", "filter", "type"):
            return Callable(lambda *v, **k: self.built_in(name, list(v), k), name)
        return None

    def own_function(self, node, names):
        def run(*values, **named):
            arguments = [ast.Constant(None) for _ in values]
            return self.start(node, list(values), named, arguments)
        return Callable(run, node.name)

    def _value(self, node, names):
        if isinstance(node, ast.Name):
            for place in (names, self.names):
                if node.id in place:
                    return self.own_function(place[node.id], names) if isinstance(place[node.id], ast.FunctionDef) else place[node.id]
            found = self.as_value(node.id, names)
            if found is None:
                raise Unknown("another name of Python") if hasattr(__import__("builtins"), node.id) or node.id.startswith("__") and node.id != "__name__" else Stops("NameError")
            return found
        if isinstance(node, ast.Lambda):
            if node.args.vararg or node.args.kwarg or node.args.kwonlyargs:
                raise Unknown("a special function")
            parameters, before = [a.arg for a in node.args.args], dict(names) if names is not self.names else names
            defaults = [self.value(d, names) for d in node.args.defaults]

            def run(*values):
                if not len(parameters) - len(defaults) <= len(values) <= len(parameters):
                    raise Stops("TypeError")
                inner = dict(before) if before is not self.names else {}
                inner |= dict(zip(parameters[len(parameters) - len(defaults):], defaults)) | dict(zip(parameters, values))
                return self.value(node.body, inner)
            return Callable(run, "lambda")
        if isinstance(node, ast.Compare):
            left = self.value(node.left, names)
            for op, right in zip(node.ops, node.comparators):
                right = self.value(right, names)
                if isinstance(left, Kind) and isinstance(right, Kind) and isinstance(op, (ast.Is, ast.IsNot)):
                    result = (left == right) == isinstance(op, ast.Is)
                elif isinstance(left, Callable) or isinstance(right, Callable):
                    raise Unknown("functions are compared")
                else:
                    result = self.call(COMPARE[type(op)], left, right)
                if not result:
                    return False
                left = right
            return True
        if isinstance(node, (ast.List, ast.Tuple, ast.Set)):
            values = self.arguments(node.elts, names)
            return self.call({ast.List: list, ast.Tuple: tuple, ast.Set: set}[type(node)], values)
        if isinstance(node, ast.Dict):
            result = {}
            for k, v in zip(node.keys, node.values):
                more = self.value(v, names)
                self.change(operator.ior, result, more) if k is None and isinstance(more, dict) else self.change(operator.setitem, result, self.value(k, names) if k else self.refuse(), more)
            return result
        if isinstance(node, ast.Subscript):
            box = self.value(node.value, names)
            if isinstance(box, (Lazy, View)):
                raise Stops("TypeError")
            key = self.call_slice(node.slice, names) if isinstance(node.slice, ast.Slice) else self.value(node.slice, names)
            return self.call(operator.getitem, box, key)
        if isinstance(node, ast.FormattedValue):
            shown = self.value(node.value, names)
            if node.conversion == 114:
                shown = text_of(shown, True)
            if node.format_spec:
                return self.call(format, shown if isinstance(shown, (int, float, str)) else text_of(shown), self.value(node.format_spec, names))
            return text_of(shown)
        if isinstance(node, (ast.ListComp, ast.SetComp, ast.GeneratorExp, ast.DictComp)):
            return self.comprehension(node, names)
        if isinstance(node, ast.NamedExpr):
            value = self.value(node.value, names)
            names[node.target.id] = value
            return value
        if isinstance(node, ast.Attribute):
            box = self.value(node.value, names)
            if isinstance(box, Callable) and box.name.startswith("module "):
                module = box.name[7:]
                if node.attr not in MODULES[module]:
                    raise Unknown("a function of a module")
                return self.member(module, node.attr)
            if isinstance(box, Kind) and node.attr == "__name__":
                return box.name
            if isinstance(box, Kind) and (box.name, node.attr) == ("dict", "fromkeys"):
                return Callable(lambda keys, v=None: self.call(dict.fromkeys, ordered(self.walk(keys)), v), node.attr)
            kind = KINDS.get(box.name) if isinstance(box, Kind) else None
            if kind and node.attr in METHODS.get(kind, ()):  # str.lower as a key
                return Callable(lambda first, *v: self.method(first, node.attr, list(v), {}), node.attr)
            if not isinstance(box, (Callable, Kind)) and node.attr in METHODS.get(type(box), ()):
                return Callable(lambda *v: self.method(box, node.attr, list(v), {}), node.attr)
            raise Unknown("an attribute") if hasattr(type(box), node.attr) or isinstance(box, (Callable, Kind)) else Stops("AttributeError")
        return super()._value(node, names)

    def comprehension(self, node, names):
        inner, result = dict(names), []

        def part(i):
            if i == len(node.generators):
                result.append((self.value(node.key, inner), self.value(node.value, inner)) if isinstance(node, ast.DictComp) else self.value(node.elt, inner))
                if len(result) > SIZE:
                    raise Unknown("a very large value")
                return
            one = node.generators[i]
            if one.is_async:
                raise Unknown("async")
            for item in self.walk(self.value(one.iter, inner)):
                self.store(one.target, item, inner)
                if all(self.value(test, inner) for test in one.ifs):
                    part(i + 1)
        part(0)
        if isinstance(node, ast.GeneratorExp):
            return Lazy(result, "generator")
        return self.call({ast.ListComp: list, ast.SetComp: set, ast.DictComp: dict}[type(node)], result)

    def arguments(self, nodes, names):
        values = []
        for a in nodes:
            values += self.walk(self.value(a.value, names)) if isinstance(a, ast.Starred) else [self.value(a, names)]
        return values

    # ---- calls ----

    def function(self, node, names):
        if any(k.arg is None for k in node.keywords):
            raise Unknown("star arguments")
        if isinstance(node.func, ast.Name):
            name = node.func.id
            own = names.get(name, self.names.get(name))
            if name == "input" and own is None:
                return self.type_in(node, self.value(node.args[0], names) if node.args else "")
            if name in ("eval", "literal_eval") and own is None and len(node.args) == 1:
                return self.literal(self.value(node.args[0], names))
            values, named = self.arguments(node.args, names), {k.arg: self.value(k.value, names) for k in node.keywords}
            if isinstance(own, ast.FunctionDef):
                return self.start(own, values, named, node.args)
            if own is not None:
                return self.apply(own, *values, **named)
            return self.built_in(name, values, named)
        if isinstance(node.func, ast.Attribute):
            box = self.value(node.func.value, names)
            values, named = self.arguments(node.args, names), {k.arg: self.value(k.value, names) for k in node.keywords}
            if isinstance(box, (Callable, Kind)):
                return self.apply(self._value(node.func, names), *values, **named)
            return self.method(box, node.func.attr, values, named)
        return self.apply(self.value(node.func, names), *self.arguments(node.args, names), **{k.arg: self.value(k.value, names) for k in node.keywords})

    def literal(self, text):
        """eval(input()): only a plain value such as [1, 2], never an expression."""
        if not isinstance(text, str) or text not in [t for _, t in self.typed]:
            raise Unknown("eval")
        try:
            return self.small(ast.literal_eval(text))
        except (ValueError, SyntaxError, TypeError):
            raise Unknown("eval") from None

    def python(self, value):
        """A function of the student for sorted(key=...) and similar."""
        return None if value is None else lambda *v: self.apply(value, *v)

    def method(self, box, name, values, named):
        kind = type(box)
        if kind in (Lazy, View, range, Kind, Callable, type(None), frozenset):
            raise Stops("AttributeError") if not hasattr(kind, name) or kind in (Lazy, View) and name in METHODS[list] else Unknown("a method")
        if name not in METHODS.get(kind, ()):
            raise Unknown(f"the method {name}") if hasattr(kind, name) else Stops("AttributeError")
        if name == "format":
            try:
                parts = list(string.Formatter().parse(box))
            except ValueError:
                raise Stops("ValueError") from None
            if any(re.search(r"[.\[]", field or "") or re.search(r"\d{4}|[{}]", spec or "") for _, field, spec, _ in parts):
                raise Unknown("a special format")
        if name == "format":
            values, named = [v if isinstance(v, (int, float, str)) else text_of(v) for v in values], {k: v if isinstance(v, (int, float, str)) else text_of(v) for k, v in named.items()}
        if name == "replace" and len(values) > 1 and isinstance(values[1], str) and len(box) * len(values[1]) > SIZE * 10:
            raise Unknown("a very large value")
        if name in ("zfill", "center", "ljust", "rjust", "expandtabs") and any(isinstance(v, int) and v > 500 for v in values):
            raise Unknown("a wide text")
        if name in ("join", "extend"):
            values = [ordered(v) for v in values]
        if name == "sort" and "key" in named:
            named = dict(named, key=self.python(named["key"]))
        if name == "pop" and isinstance(box, set):
            if not box:
                raise Stops("KeyError")
            first = self.walk(box)[0]
            box.remove(first)
            return first
        result = self.call(lambda *v, **k: self.listed(getattr(box, name)(*v, **k)), *values, **named)
        self.small(box)
        return result

    @staticmethod
    def listed(result):
        kind = type(result).__name__
        return View(result, kind) if kind in ("dict_keys", "dict_values", "dict_items") else result

    def built_in(self, name, values, named):
        if name == "print":
            if set(named) - {"sep", "end", "flush"}:
                raise Unknown("print options")
            sep, end = (d if named.get(k) is None else named[k] for k, d in (("sep", " "), ("end", "\n")))
            self.out.append(self.call(lambda: sep.join(map(text_of, values)) + end))
            if sum(map(len, self.out)) > SIZE:
                raise Unknown("a long output")
            return None
        if name == "type" and len(values) == 1:
            return Kind(values[0])
        if name in ("str", "repr") and len(values) == 1:
            return text_of(values[0], name == "repr")
        if name == "isinstance" and len(values) == 2:
            kinds = values[1] if isinstance(values[1], tuple) else (values[1],)
            if not all(isinstance(k, Kind) for k in kinds):
                raise Unknown("isinstance")
            return isinstance(values[0], tuple(KINDS[k.name] for k in kinds))
        if name == "map" and len(values) >= 2:
            return Lazy([self.apply(values[0], *v) for v in zip(*map(self.walk, values[1:]))], "map")
        if name == "filter" and len(values) == 2:
            return Lazy([v for v in self.walk(values[1]) if (v if values[0] is None else self.apply(values[0], v))], "filter")
        if name in ("zip", "enumerate", "reversed"):
            if name == "reversed" and isinstance(values[0] if values else None, set):
                raise Stops("TypeError")
            count = len(values) if name == "zip" else 1
            parts = [self.walk(v) for v in values[:count]]
            return Lazy(self.call(lambda *v, **k: list({"zip": zip, "enumerate": enumerate, "reversed": reversed}[name](*v, **k)), *parts, *values[count:], **named), name)
        if name in ("exit", "quit"):
            raise Unknown("exit")
        if name == "len" and values and isinstance(values[0], Lazy):
            raise Stops("TypeError")
        if name in ("list", "tuple"):
            values = [ordered(v) for v in values]
        if name in ("sorted", "min", "max") and "key" in named:
            named = dict(named, key=self.python(named["key"]))
        if name not in FUNCTIONS and name not in MORE:
            raise Unknown(f"the function {name}") if hasattr(__import__("builtins"), name) else Stops("NameError")
        if name == "range" and any(isinstance(v, int) and abs(v) > SIZE for v in values):
            raise Unknown("a very long loop")
        if name == "pow" and not (all(isinstance(v, (int, float)) and abs(v) < 10 ** 6 for v in values) and abs(values[1]) <= 40):
            raise Unknown("a large power")
        result = self.call(FUNCTIONS.get(name) or MORE[name], *values, **named)
        return result

    def start(self, function, values, named, _):
        """The student's own function with these values."""
        arguments = function.args
        parameters = [a.arg for a in arguments.args]
        if len(values) > len(parameters) or any(k not in parameters for k in named) or set(parameters[:len(values)]) & set(named):
            raise Stops("TypeError")
        inner = dict(zip(parameters, values)) | named
        for name, default in zip(parameters[::-1], arguments.defaults[::-1]):
            if name not in inner:
                inner[name] = self.value(default, self.names)
        if len(inner) < len(parameters):
            raise Stops("TypeError")
        self.depth += 8
        try:
            if self.depth > DEEP:
                raise Unknown("too deep")
            self.block(function.body, inner)
        except Leave as exc:
            if exc.kind != "return":
                raise
            return exc.value
        finally:
            self.depth -= 8
        return None


# ---- what trace.py asks for ----

def once(tree, trial, texts=(), numbers=False):
    """(what was typed, displayed text, error) or None."""
    program = Wide(tree, trial, texts, numbers=numbers)
    try:
        output, error = program.run()
    except Unknown:
        return None
    return program.given(), output, error


def runs(tree):
    """[(what was typed, displayed text, error)] for a program whose number of inputs is not certain before. None when it cannot be followed."""
    best = None
    for numbers in (False, True):  # plain input() can be a word or a number. The kind with which the program works is the right one
        rows = [once(tree, trial, numbers=numbers) for trial in range(ROUNDS)]
        good = [r for r in rows if r and not r[2]]
        if len(good) > len([r for r in best or [] if not r[2]]) or best is None and all(rows):
            best = good or rows  # a value that does not suit the program, such as an index behind the end, says nothing about it
        if len(good) == ROUNDS:
            break
    seen, result = set(), []
    for row in best or []:
        if tuple(row[0]) not in seen:
            seen.add(tuple(row[0]))
            result.append(row)
    return result or None


def shown(tree, texts, fixed):
    """(displayed text, error) for a program with a known number of inputs, or None."""
    program = Wide(tree, 0, texts, fixed)
    try:
        result = program.run()
    except Unknown:
        return None
    return result if len(program.typed) <= len(texts) else None


def use(on=True):
    """From now on trace.py asks this module for everything that it cannot follow itself."""
    import sys
    trace.further = sys.modules[__name__] if on else None


def stops_at(tree):
    """(line, error) when the program stops in every run at the same place."""
    places = set()
    for trial in range(ROUNDS):
        for numbers in (False, True):
            program = Wide(tree, trial, numbers=numbers)
            try:
                _, error = program.run()
            except Unknown:
                return None
            if error is None:
                return None
            places.add((program.at, error))
    return places.pop() if len(places) == 1 else None


def compared(one, two):
    """[(what was typed, output now, output with the correction)] where they differ. None when it is not known."""
    first = runs(one) or runs(two)
    if first is None:
        return None
    rows = []
    for given, _, _ in first:
        a, b = once(one, 0, given), once(two, 0, given)
        if a is None or b is None:
            return None
        if a[1:] != b[1:]:
            rows.append((given, trace.said(*a[1:]), trace.said(*b[1:])))
    return rows
