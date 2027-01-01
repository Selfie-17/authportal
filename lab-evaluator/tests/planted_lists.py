"""Invented programs about lists, tuples, sets, dictionaries and loops for the real model: (question, right program, the same with one mistake).

Run by hand on the computer with the model: python -m tests.planted_lists. Each program goes through the check of v0 0.3 (follow.py and python_check.py).
"""
import collections
import sys
import time

PROGRAMS = [
    ("Write a program to sort a list in ascending and descending order.", "l = list(map(int, input().split()))\nl.sort()\nprint('Ascending:', l)\nl.sort(reverse=True)\nprint('Descending:', l)", ("l.sort(reverse=True)", "l.sort(reverse=False)")),
    ("Write a program to remove duplicates from a list.", "l = list(map(int, input().split()))\nr = []\nfor x in l:\n    if x not in r:\n        r.append(x)\nprint(r)", ("if x not in r:", "if x in l:")),
    ("Write a program to find the common elements of two lists.", "a = list(map(int, input().split()))\nb = list(map(int, input().split()))\nc = [x for x in a if x in b]\nprint('Common:', c)", ("if x in b]", "if x not in b]")),
    ("Write a program to find the largest and smallest number in a list.", "n = int(input('How many: '))\nl = []\nfor i in range(n):\n    l.append(int(input()))\nprint('Largest', max(l))\nprint('Smallest', min(l))", ("print('Smallest', min(l))", "print('Smallest', max(l))")),
    ("Write a program to find the second largest number in a list.", "l = list(map(int, input().split()))\nl = sorted(set(l))\nprint(l[-2])", ("print(l[-2])", "print(l[2])")),
    ("Write a program to perform union, intersection and difference of two sets.", "a = set(map(int, input().split()))\nb = set(map(int, input().split()))\nprint('Union', a | b)\nprint('Intersection', a & b)\nprint('Difference', a - b)", ("print('Intersection', a & b)", "print('Intersection', a | b)")),
    ("Write a program to perform union, intersection and difference of two sets.", "a = {1, 2, 3}\nb = {3, 4}\nprint('Union', a.union(b))\nprint('Intersection', a.intersection(b))\nprint('Difference', a.difference(b))", ("print('Union', a.union(b))", "print('Union', a.intersection(b))")),
    ("Write a program to count the frequency of each element in a list using a dictionary.", "l = input().split()\nd = {}\nfor x in l:\n    d[x] = d.get(x, 0) + 1\nfor k in d:\n    print(k, d[k])", ("d[x] = d.get(x, 0) + 1", "d[x] = 1")),
    ("Write a program to find the student with the highest marks using a dictionary.", "n = int(input())\nd = {}\nfor i in range(n):\n    name = input('name')\n    m = int(input('marks'))\n    d[name] = m\nbest = max(d, key=d.get)\nprint(best, d[best])", ("best = max(d, key=d.get)", "best = max(d)")),
    ("Write a program to find the factorial of a number.", "n = int(input())\nf = 1\nfor i in range(1, n + 1):\n    f *= i\nprint(f)", ("for i in range(1, n + 1):", "for i in range(1, n):")),
    ("Write a program to display the Fibonacci series up to n terms.", "n = int(input())\na, b = 0, 1\nfor i in range(n):\n    print(a, end=' ')\n    a, b = b, a + b", ("    a, b = b, a + b", "    a, b = b, a + a")),
    ("Write a program to find the sum of all even numbers in a list.", "l = list(map(int, input().split()))\ns = 0\nfor x in l:\n    if x % 2 == 0:\n        s += x\nprint('Sum', s)", ("if x % 2 == 0:", "if x % 2 == 1:")),
    ("Write a program to concatenate and repeat tuples.", "a = tuple(input().split())\nb = tuple(input().split())\nprint(a + b)\nprint(a * 2)", ("print(a + b)", "print(a + a)")),
    ("Write a program to count the vowels in a string.", "s = input()\nc = 0\nfor x in s.lower():\n    if x in 'aeiou':\n        c += 1\nprint('Vowels:', c)", ("        c += 1", "        c = 1")),
    ("Write a program to check whether a number is positive, negative or zero.", "n = int(input())\nif n > 0:\n    print('Positive')\nelif n < 0:\n    print('Negative')\nelse:\n    print('Zero')", ("elif n < 0:", "elif n <= 0:")),
]


def main():
    from pipeline import follow, one_look, python_check
    from pipeline.feedback import goals_for
    from pipeline.llm import gpu_guard
    from tests.test_v02 import SCHEMAS, prompts
    import portal_run_v0
    from pipeline.ingest import options
    follow.use()
    client, texts, result, calls = portal_run_v0.OneWindow(options()["model"]), prompts("data_science_python_lab"), collections.Counter(), []
    log, start = (lambda stage: lambda entry: calls.append(stage)), time.monotonic()
    for number, (question, right, (line, wrong)) in enumerate(PROGRAMS, 1):
        asked = dict(id=f"Q{number}", number=str(number), text=question, about="", experiment_id="Week 2")
        goal = one_look.sure_goal(goals_for(client, texts, SCHEMAS, [], [asked], {}, log, gpu_guard)[asked["id"]], question)
        for kind, code in (("right", right), ("planted", right.replace(line, wrong))):
            try:
                found, doubt = python_check.check_program(client, texts, SCHEMAS, asked, goal, code, False, (), log, gpu_guard)
            except python_check.Unfollowed:
                found, doubt = [], "not followed"
            shown = [m for m in found if m.get("real")]
            good = not shown if kind == "right" else bool(shown)
            result[kind, "good" if good else "bad"] += 1
            if not good:
                print(number, kind, doubt, [(m["wrote"], m["correct"], m["why"], m.get("real")) for m in found])
    client.release()
    print(dict(result), "calls", dict(collections.Counter(calls)), round(time.monotonic() - start), "s")


if __name__ == "__main__":
    sys.exit(main())
