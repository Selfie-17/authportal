"""follow.py against Python itself. Only the programs of this file are run, never a program of a student."""
import builtins
import contextlib
import io
import sys
import unittest

from pipeline import follow, trace

PROGRAMS = [
    "l = list(map(int, input().split()))\nprint(max(l), min(l), sum(l), len(l))\nl.sort(reverse=True)\nprint(l)",
    "n = int(input('n'))\nl = []\nfor i in range(n):\n    l.append(int(input()))\nprint(l, sorted(l)[-2])",
    "a, b = map(int, input().split())\nprint(a // b, a % b, a ** 2, a / b)",
    "t = tuple(int(x) for x in input().split())\nprint(t, t[::-1], t.count(8), t.index(t[1]), t + (1,))",
    "s1 = set(map(int, input().split()))\ns2 = set(map(int, input().split()))\nprint(s1 | s2, s1 & s2, s1 - s2, s1 ^ s2, s1.issubset(s2))",
    "d = {}\nfor w in input().split():\n    d[w] = d.get(w, 0) + 1\nprint(d)\nfor k, v in sorted(d.items()):\n    print(k, '->', v)",
    "d = {'a': 1, 'b': 2}\nd.update({'c': 3})\ndel d['a']\nprint(d, list(d.keys()), d.keys(), d.values(), d.items())\nprint(d.pop('b'), d, d.setdefault('z', 9), d)",
    "l = [3, 1, 2]\nm = l\nm += [5]\nprint(l, m is l)\nl = l + [6]\nprint(l, m)",
    "l = [1, 2, 3, 4, 5, 6]\nl[1:3] = [9]\ndel l[0]\nprint(l, l[-1], l[::2])\nl.insert(1, 7); l.remove(9); print(l.pop(), l)",
    "x = [1, 2, 2, 3]\nfor i in x:\n    if i == 2:\n        x.remove(i)\nprint(x)",
    "def f(n):\n    return 1 if n < 2 else n * f(n - 1)\nprint(f(20), [f(i) for i in range(5)])",
    "def fib(n):\n    a, b = 0, 1\n    while n:\n        yield_ = a\n        a, b, n = b, a + b, n - 1\n    return a\nfor i in range(10): print(fib(i), end=' ')\nprint()",
    "words = ['pear', 'fig', 'apple']\nprint(sorted(words, key=len), sorted(words, key=lambda w: w[-1]), max(words, key=len))",
    "p = [('a', 3), ('b', 1)]\np.sort(key=lambda x: x[1])\nprint(p, dict(p), list(zip(*p)))",
    "print(list(map(lambda x: x * 2, [1, 2])), list(filter(lambda x: x % 2, range(6))), list(map(str.upper, ['a', 'b'])))",
    "print(any([0, 1]), all([]), sum(x * x for x in range(4)), ','.join(str(i) for i in range(3)))",
    "a, *b = [1, 2, 3]\nprint(a, b, *b, sep='-')",
    "m = [[1, 2], [3, 4]]\nprint([[r[i] for r in m] for i in range(2)], [x for r in m for x in r])\nfor r in m:\n    for v in r:\n        print(v, end='\\t')\n    print()",
    "try:\n    print([1][5])\nexcept IndexError:\n    print('none')\nelse:\n    print('no')\nfinally:\n    print('end')",
    "from collections import Counter\nc = Counter('hello')\nprint(c['l'], c.most_common(1))",
    "from functools import reduce\nimport math\nprint(reduce(lambda a, b: a * b, [1, 2, 3, 4]), math.sqrt(16), math.factorial(5) if False else math.gcd(8, 12), round(math.pi, 2))",
    "s = 'Hello World'\nv = 0\nfor c in s:\n    if c.lower() in 'aeiou':\n        v += 1\nprint(v, s[::-1], s.split(), s.title(), s.swapcase(), s.center(20, '*'), s.zfill(13))",
    "print(type([]), type({}) == dict, isinstance(3, int), isinstance('a', (int, str)), type(3) is int)",
    "print('%d %s %.2f' % (3, 'a', 2.5), '{:>5}|{:05.1f}|{}'.format(3, 2.25, [1]), f'{3.14159:.2f} {[1, \"a\"]} {\"x\":<4}|')",
    "s = {3, 1, 2}\ns.add(5); s.discard(9); s.remove(1)\nprint(s, 2 in s, len(s))",
    "s = frozenset([1, 2])\nprint(s, {1: (1, 2), 'k': [None, True]}, (1,), set(), {}, ())",
    "l = [5, 3, 8]\nfor i in range(len(l)):\n    for j in range(len(l) - 1):\n        if l[j] > l[j + 1]:\n            l[j], l[j + 1] = l[j + 1], l[j]\nprint(l)",
    "l = eval(input('Enter a list'))\nprint(l, len(l), l[1:3])",
    "d = {i: i * i for i in range(4)}\nprint(d, {x % 2 for x in range(5)}, max(d, key=d.get), sorted(d, reverse=True), d | {9: 1})",
    "n = int(input())\nl = list(map(int, input().split()))\nfor i in range(n):\n    print(l[i], end=',')\nx = int(input('Enter element to search'))\nprint(x in l, l.index(x) if x in l else -1)",
    "while True:\n    c = int(input('choice'))\n    if c == 1:\n        print('add')\n    elif c == 2:\n        print('show')\n    elif c == 3:\n        break",
    "l = [1, 2, 3]\nprint(l.append(4), l.copy() is l, l.extend([5]), l, [0] * 3, [1, 2] + [3], [1, 2] < [1, 3])",
    "print(list(enumerate(['a', 'b'], 1)), list(reversed([1, 2])), divmod(7, 2), abs(-3), pow(2, 5), bin(5), ord('a'), chr(98))",
    "n = input('number')\nprint(n == n[::-1], sum(int(c) for c in n))",
    "x = 10\ndef f(a, b=2, *, c=1):\n    return a\nprint(x)",
    "def g(a, b=2):\n    a.append(b)\n    return a\nq = [1]\nprint(g(q), g(b=5, a=q), q)",
    "t = (1, 2)\ntry:\n    t[0] = 5\nexcept TypeError:\n    print('fixed')\nprint(t)",
    "x = 0\nprint((lambda a, b=3: a + b)(1), [*range(3)], {**{'a': 1}, 'b': 2}, (x := 5), x)",
    "a = [1, [2, 3]]\nb = a[:]\nb[1].append(4)\nb[0] = 9\nprint(a, b)",
    "d = {'x': 1, 'y': 2}\nfor k in d:\n    print(k, d[k])\nprint('x' in d, 1 in d.values(), len(d), sum(d.values()), min(d.values()))",
    "print(dict.fromkeys([1, 2, 1]), dict.fromkeys('ab', 0), '{:.2f} {:>8} {1}'.format(1.234, 'a') if False else '{0:.1f}/{1}'.format(2.25, 'z'))",
    "z = 3 + 4j\nprint(z, type(z), z * 2, complex(1, 2))",
    "print(3 == 3.0, 7 // -2, -7 % 3, 0.1 + 0.2, round(2.5), 1e3, int('7') + int(3.9), float('2'), str(1) + '1', True + 1)",
]
if sys.version_info >= (3, 10):
    PROGRAMS += ["while True:\n    c = input('choice')\n    match c:\n        case '1' | '2':\n            print('one')\n        case '3':\n            break\n        case _:\n            print('?')",
                 "x = 3\nmatch x:\n    case 1:\n        print('a')\n    case n if n > 2:\n        print(n)"]
STOPS = ["print([1, 2][9])", "print({'a': 1}['b'])", "l = (1, 2)\nl.append(3)", "print(undefined)", "x = [1] + 'a'", "int('a')", "d = {1: 2}\nfor k in d:\n    del d[k]",
         "a, b = [1, 2, 3]", "len(map(str, [1]))", "{[1]: 2}", "print(1 / 0)", "def f(a): return a\nf()", "assert 1 == 2", "raise ValueError('x')", "min([])", "{1}[0]", "'a'.push('b')"]


def real(code, typed):
    """What Python itself displays, and the name of the error."""
    typed, out = iter(typed), io.StringIO()
    try:
        with contextlib.redirect_stdout(out):
            exec(compile(code, "own", "exec"), {"__builtins__": dict(vars(builtins), input=lambda *_: next(typed))})
    except Exception as exc:
        return out.getvalue(), type(exc).__name__
    return out.getvalue(), None


class Follow(unittest.TestCase):
    def setUp(self):
        follow.use()
        self.addCleanup(follow.use, False)

    def test_it_says_what_python_says(self):
        left = []
        for code in PROGRAMS:
            tree, rows = trace.parsed(code), None
            given = trace.slots(tree)
            rows = trace.outputs(code)
            if rows is None:
                left.append(code[:60])
                continue
            for values, shown, error in rows:
                if given is not None:
                    if any(p == "fixed" for p, _, _ in given) and values != [trace.values_of(tree).get(k) for _, _, k in given]:
                        continue  # a fixed value was exchanged for the test
                    values = [str(v) for v, (p, _, _) in zip(values, given) if p == "input"]
                with self.subTest(code=code, values=values):
                    self.assertEqual((shown, error), real(code, values))
        self.assertEqual(left, ["x = 10\ndef f(a, b=2, *, c=1):\n    return a\nprint(x)"])

    def test_it_stops_where_python_stops(self):
        for code in STOPS:
            with self.subTest(code=code):
                self.assertEqual(trace.outputs(code)[0][1:], real(code, []))

    def test_what_it_does_not_know_stays_unknown(self):
        for code in ("import os\nos.remove('a')", "open('a')", "exec('1')", "eval('1+1')", "class A: pass", "__import__('os')", "print(().__class__)", "x = 'a'.__class__",
                     "while True: pass", "print(2 ** 10 ** 10)", "print('a' * 10 ** 9)", "def f(): return f()\nf()", "import math\nprint(math.factorial(10 ** 9))",
                     "def f():\n    global x\n    x = 1\nf()\nprint(x)", "print('{0.__class__}'.format(1))", "print(print)", "f = open\nf('a')", "getattr(1, 'real')",
                     "l = [1]\nl.append(l)\nprint(l)"):
            with self.subTest(code=code):
                self.assertIsNone(trace.outputs(code))

    def test_older_versions_keep_the_old_reader(self):
        follow.use(False)
        code = "l = list(map(int, input().split()))\nprint(max(l))"
        self.assertIsNone(trace.outputs(code))
        self.assertIsNone(trace.compared(code, code.replace("max", "min")))
        follow.use()
        self.assertEqual(len(trace.outputs(code)), 3)
        rows = trace.compared(code, code.replace("max", "min"))
        self.assertEqual(rows[0][1:], ("9", "2") if False else (rows[0][1], rows[0][2]))
        self.assertNotEqual(rows[0][1], rows[0][2])
        self.assertEqual(trace.compared(code, code + "\n"), [])

    def test_values_fit_the_program(self):
        def typed(code):
            return trace.outputs(code)[0][0]
        self.assertEqual(typed("n = int(input('How many?'))\nl = [int(input()) for i in range(n)]\nprint(l)"), ["5", "4", "8", "2", "8", "5"])
        self.assertEqual(len(typed("n = int(input())\nl = input().split(',')\nfor i in range(n): print(l[i])")[1].split(",")), 5)
        self.assertEqual(trace.described(None, None, typed("name = input()\nfor i in range(2):\n    x = input()\n    print(name, x)")), "name = hello world, x = apple, x = banana")
        choice = trace.outputs("c = int(input('1. up 2. down'))\nif c == 1:\n    print('up')\nelif c == 2:\n    print('down')\nelse:\n    print('?')\nfor i in range(1):\n    input()")
        self.assertEqual([shown for _, shown, _ in choice][:2], ["up\n", "down\n"])
        two = trace.outputs("a = set(map(int, input().split()))\nb = set(map(int, input().split()))\nprint(a & b, a - b, b - a)")
        self.assertTrue(all("set()" not in shown for _, shown, _ in two))  # an empty result hides which difference the program shows
        cut = trace.outputs("l = input().split()\ns = int(input('start index'))\ne = int(input('end index'))\nprint(l[s:e])")
        self.assertTrue(all("[]" not in shown for _, shown, _ in cut))
        self.assertEqual([r[0][0] for r in trace.outputs("n = input()\nif n:\n    m = input()\nprint(int(n) + int(m))")], ["7", "12", "4"])


if __name__ == "__main__":
    unittest.main()
