"""Render the two HTML reports. Python and Jinja2 write all HTML; the model writes none."""
from jinja2 import Environment, FileSystemLoader, StrictUndefined
from markupsafe import Markup

from .checks import tidy
from .ingest import BASE

BAND_DOT = dict(excellent="teal", good="teal", satisfactory="amber", weak="amber", very_weak="rose")
STATUS_DOT = dict(met="teal", partly_met="amber", not_met="rose", cannot_determine="steel")
COMPARE_DOT = {"same values": "teal", "check": "rose", "not compared": "steel"}
SEVERITY_DOT = dict(minor="steel", moderate="amber", major="rose")


def environment(folder=BASE / "templates"):
    env = Environment(loader=FileSystemLoader(folder), autoescape=True, undefined=StrictUndefined,
                      trim_blocks=True, lstrip_blocks=True)
    css = (folder / "design.css").read_text() + (folder / "extra.css").read_text()
    env.globals["css"] = Markup(css)  # our own file, never student text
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
        title="Faculty review", topic=topic([x["title"] for x in faculty["experiments"]]), meta=meta, facts=facts,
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
