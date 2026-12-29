"""The questions of the week's manual. Python lists them, so that no question can be left out of a report."""
import re

NUMBER = re.compile(r"^\s*(?:(?:q|question|program|task)\s*(?:no)?\.?\s*)?(\d{1,2})\s*[.):]\s+(\S.*)$", re.I)
PART = re.compile(r"^\s*(?:[a-z]\)|\([a-z]+\)|[-•*])\s", re.I)
FOOTER = re.compile(r"\bPage\s+\d+(?:\s+of\s+\d+)?\s*$", re.I)
# Questions tell the student to do something. Numbered headings such as "2. Aim" and rules such as "3. Neatness:" do not.
TASK = set("write implement create develop design read accept input enter find print display show demonstrate perform calculate "
           "compute construct build define use apply explain compare check test count reverse sort search draw plot load train "
           "generate convert swap determine given add remove insert delete traverse evaluate list make take store simulate solve "
           "merge modify extend verify program illustrate".split())
SHARE = .6


def chains(items):
    """Every way to count 1, 2, 3, ... down the page. Other numbers in between are skipped."""
    for start, item in enumerate(items):
        if item[1] != 1:
            continue
        chain = [item]
        for other in items[start + 1:]:
            if other[1] == 1:
                break
            if other[1] == chain[-1][1] + 1:
                chain.append(other)
        yield chain


def is_task(text):
    return re.split(r"\W+", re.sub(r"^\W*(?:a|an|the)\s+", "", text.lower()).strip(), maxsplit=1)[0] in TASK


def text_from(rows, index, first):
    """The question's own lines: up to the next question, or to an empty line that is not followed by a sub-part."""
    parts = [first]
    for i in range(index + 1, len(rows)):
        if NUMBER.match(rows[i]) or FOOTER.search(rows[i]):
            break
        if rows[i].strip():
            if not rows[i - 1].strip() and not PART.match(rows[i]):
                break
            parts.append(rows[i])
    return " ".join(" ".join(parts).split())


def questions(pages, experiments):
    """Return a list of dict(id, number, experiment_id, text). Without numbered questions, each experiment is one."""
    rows = "\n".join(pages).splitlines()
    items = [(i, int(m[1]), m[2]) for i, row in enumerate(rows) if (m := NUMBER.match(row))]
    lists = [c for c in chains(items) if len(c) > 1 and sum(is_task(t) for _, _, t in c) >= SHARE * len(c)]
    whole = [dict(id=e, number=str(n), experiment_id=e, text="") for n, e in enumerate(experiments, 1)]
    if not lists:
        return whole
    if len(experiments) == 1 or len(lists) == 1:
        best = max(lists, key=len)
        if len(experiments) > 1:
            return whole  # one list for several experiments: which question belongs to which one is not known
        return [dict(id=f"Q{n}", number=str(n), experiment_id=experiments[0], text=text_from(rows, i, t)) for i, n, t in best]
    if len(lists) != len(experiments):
        return whole
    return [dict(id=f"{e} Q{n}", number=f"{k}.{n}", experiment_id=e, text=text_from(rows, i, t))
            for k, (e, chain) in enumerate(zip(experiments, lists), 1) for i, n, t in chain]
