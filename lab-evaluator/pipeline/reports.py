"""Render the two HTML reports. Python and Jinja2 write all HTML; the model writes none."""
import math
import re

from jinja2 import Environment, FileSystemLoader, StrictUndefined
from markupsafe import Markup, escape

from .checks import tidy
from .feedback import FACULTY, FIX, NOT_DONE, RIGHT, SPELLING, changed_words, quoted, squeezed, where
from .ingest import BASE

BAND_DOT = dict(excellent="teal", good="teal", satisfactory="amber", weak="amber", very_weak="rose")
STATUS_DOT = dict(met="teal", partly_met="amber", not_met="rose", cannot_determine="steel")
COMPARE_DOT = {"same values": "teal", "check": "rose", "not compared": "steel", "other test values": "steel"}
SEVERITY_DOT = dict(minor="steel", moderate="amber", major="rose")


def environment(folder=BASE / "templates"):
    env = Environment(loader=FileSystemLoader(folder), autoescape=True, undefined=StrictUndefined,
                      trim_blocks=True, lstrip_blocks=True)
    css = (folder / "design.css").read_text() + (folder / "extra.css").read_text()
    env.globals["css"] = Markup(css)  # our own file, never student text
    env.globals["pages_css"] = Markup((folder / "student_pages.css").read_text())
    return env


def cite(place):
    source = place["source"]
    if source == "code_file":
        text = place["file"]
    elif source == "notebook_cell":
        text = f"{place['file']} " if "file" in place else ""
        text += f"cell {place['cell_index']}"
    elif source == "report":
        text = f"record page {place['page']}"
    else:
        text = source.replace("_", " ") + (f", {place['section']}" if "section" in place else "")
    first, last = place.get("line_start"), place.get("line_end")
    if first or last:
        first, last = first or last, last or first
        text += f" line {first}" if first == last else f" lines {first}-{last}"
    return text


def topic(titles):
    return titles[0] if len(titles) == 1 else f"{len(titles)} experiments"


def total_fact(totals):
    if len(totals) == 1:
        return totals[0], "Total out of 100"
    return tidy(round(sum(totals) / len(totals), 1)), f"Average of {len(totals)} totals"


def faculty_report(evaluation, meta, reasons, notes, env=None, comparison=None):
    faculty = evaluation["faculty_view"]
    inputs = evaluation["inputs_summary"]
    needs = [r for x in faculty["experiments"] for r in x["requirements"]]
    facts = [total_fact([x["marks"]["total"] for x in faculty["experiments"]]),
             (f"{sum(r['status'] == 'met' for r in needs)} / {len(needs)}", "Requirements met"),
             (inputs["units_received"], dict(notebook="Notebook cells received", mixed="Files and cells received").get(
                 inputs["submission_type"], "Files received")),
             (inputs["report_pages"], "Record pages")]
    return (env or environment()).get_template("faculty.html").render(
        version=meta.get("version") or ("V2.1" if "mistakes" in faculty else "V2"), place=exact_place, title="Faculty review", topic=topic([x["title"] for x in faculty["experiments"]]), meta=meta, facts=facts,
        faculty=faculty, experiments=faculty["experiments"], evidence={e["id"]: e for e in faculty["evidence"]},
        reasons=reasons, notes=notes, comparison=comparison, compare_dot=COMPARE_DOT, cite=cite, band_dot=BAND_DOT, status_dot=STATUS_DOT, severity_dot=SEVERITY_DOT,
        practice=[c["concept"] for c in faculty["concepts_needing_practice"]] + faculty["recurring_issues"])


def student_report(student_view, meta, env=None):
    """Receives only student_view plus the student's id, lab, week and date."""
    marks = student_view["provisional_marks"]["experiments"]
    facts = [total_fact([x["total"] for x in marks]), (len(marks), "Experiments marked"),
             (len(student_view["experiments_to_finish"]), "Experiments to finish"),
             (len(student_view["concepts_to_revise"]), "Concepts to revise")]
    return (env or environment()).get_template("student.html").render(
        title="Your lab feedback", topic=topic([x["title"] for x in marks]), facts=facts, student=student_view,
        meta={k: meta[k] for k in ("student_id", "lab", "week", "date")},
        score_dot=lambda s: "teal" if s >= 13 else "amber" if s >= 5 else "rose")


# ---- V2.1 student report: A4 pages ----
# Python fills the pages, so that the page numbers are right on screen and on paper. The heights are generous estimates in CSS
# pixels. If one is still too small, the page grows. Nothing is cut.
PAGE = 955  # room under the heading of an A4 page
STATUS_CLASS = {RIGHT: "right", FIX: "fix", SPELLING: "spelling", NOT_DONE: "fix", FACULTY: "faculty"}
CODE = re.compile(r"`([^`]+)`")


def exact_place(m):
    if m["place"] == "record":
        return f"record page {m['page']}"
    return f"{m['file']} cell {m['cell_index']}" if m["place"] == "notebook" else m["file"]


def coded(text):
    """`code` between backticks becomes a code box. Everything else is escaped."""
    parts, last = [], 0
    for m in CODE.finditer(text):
        parts += [escape(text[last:m.start()]), Markup("<code>{}</code>").format(m[1])]
        last = m.end()
    return Markup("").join([*parts, escape(text[last:])])


def rows_of(text, width):
    return sum(max(1, math.ceil(len(row) / width)) for row in text.splitlines() or [""])


def question_height(q, compact=False):
    line, space, wide, title = (18, 10, 60, 25) if compact else (21, 21, 50, 21)
    return space + line * max(rows_of(q["did"].replace("`", ""), wide), rows_of(q["title"], title), rows_of(q["status"], 11))


def card_height(card):
    if card["spelling"]:
        return 46 + 23 * sum(rows_of(f"Write {b}, not {a}. " + c["title"], 80) for c in card["spelling"] for a, b in c["words"])
    return 92 + 21 * rows_of(card["why"], 88) + 21 * max(rows_of(card["wrote"], 40), rows_of(card["correct"], 40))


def cards(view):
    """One card for each mistake, in the order of the questions. Spelling comes last, in one card for each place."""
    number, shown, spelling = {q["question"]: q["number"] for q in view["questions"]}, [], []
    for m in view["mistakes"]:
        card = dict(label=f"Q{number[m['question']]}", title=m["title"], places=[where(m)], output=m["kind"] == "output", spelling=None,
                    why=m["why"], wrote="\n".join(quoted(m["wrote"])), correct="\n".join(quoted(m["correct"])))
        if m["kind"] == "spelling":
            words = [(a, b) for a, b in changed_words(m["wrote"], m["correct"]) if a and b] or [(m["wrote"], m["correct"])]
            spelling.append(dict(card, words=words))
            continue
        # The same line in the record and in the notebook is one mistake at two places.
        same = next((c for c in shown if c["label"] == card["label"] and squeezed(c["wrote"]) == squeezed(card["wrote"])
                     and squeezed(c["correct"]) == squeezed(card["correct"])), None)
        if same:
            same["places"] += [p for p in card["places"] if p not in same["places"]]
        else:
            shown.append(card)
    if spelling:
        labels, places = (list(dict.fromkeys(x)) for x in ([c["label"] for c in spelling], [p for c in spelling for p in c["places"]]))
        label = " and ".join([", ".join(labels[:-1]), labels[-1]] if len(labels) > 1 else labels)
        shown.append(dict(label=label, title="Spelling", places=places, spelling=spelling))
    return shown


def filled(items, height, first=0):
    """Split items over pages. The first page starts with `first` pixels in use."""
    pages, used = [[]], first
    for item in items:
        if used + height(item) > PAGE and (pages[-1] or used > first or first):
            pages.append([])
            used = 0
        pages[-1].append(item)
        used += height(item)
    return pages, used


def paged_student_report(view, meta, env=None, hints=()):
    """Page 1: what the student did and the marks. Then the mistakes, on as many pages as they need. hints (v0 0.4): what to practise."""
    after = 47 + 57 * len(view["marks"]) + 38 + 21 * rows_of("Try this before your viva. " + view["viva_task"].replace("`", ""), 92)
    after += (38 + 21 + 21 * sum(rows_of(h, 88) for h in hints)) if hints else 0
    for compact in (False, True):  # a long week gets smaller rows, so that the marks stay on page 1
        did, used = filled(view["questions"], lambda q: question_height(q, compact), 60)
        if used + after > PAGE:
            did.append([])  # the marks go to a page of their own
        if len(did) == 1:
            break
    checks = [f"Q{q['number']}" for q in view["questions"] if q["status"] == FACULTY]
    wrong, used = filled(cards(view), card_height)
    pages = [dict(kind="did", items=p, marks=i == len(did) - 1, more=i > 0) for i, p in enumerate(did)]
    pages += [dict(kind="wrong", items=p, last=i == len(wrong) - 1, more=i > 0) for i, p in enumerate(wrong)]
    week = re.sub(r"[-_]+", " ", meta["week"]).strip()
    return (env or environment()).get_template("student_pages.html").render(
        pages=pages, compact=compact, view=view, hints=hints, coded=coded, checks=checks, status_class=STATUS_CLASS, first=view["overall_summary"],
        week=re.sub(r"^W(?:eek)?\s*0*(\d+)$", r"Week \1", week, flags=re.I), subject=re.sub(r"\s*\([^)]*\)\s*$", "", meta["lab"]),
        student_id=meta["student_id"])
