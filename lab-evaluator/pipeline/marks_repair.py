"""What Python repairs in the first answer about the marks (v0), so that the whole report is not written a second time.

The model may cite only evidence items (E1, E2, ...). In 22 of 49 reports it cited an issue of the code reader (C2), an inconsistency (I1)
or a page of the record (R3), and wrote the complete report again: 79 seconds for each one, with the same marks. The kit tells the model
how to correct this: add an evidence item for the place and cite that. Python does exactly that. No score and no sentence changes.
A mark that then still has no evidence costs one short question for the place, not a second report.
"""
import copy
import re

import jsonschema

from .checks import location_errors
from .ingest import BASE, load_json, read
from .llm import Review, ask

PLACE = ("source", "page", "cell_index", "file")
PAGE_ONLY = "The evaluator named this page as a source and did not write what it saw there. Look at the page."


def place_of(location):
    return tuple(location.get(k) for k in PLACE)


def of_issue(issue, evidence):
    """An issue of the code reader as an evidence item. Its place was checked against the uploaded files before."""
    named, spot = issue["location"]["file_or_cell"], {k: v for k, v in issue["location"].items() if k.startswith("line_")}
    cell = re.fullmatch(r"(?:(.+) )?cell (\d+)", named)
    if cell:
        file = cell[1] or next((e["location"]["file"] for e in evidence if e["location"]["source"] == "notebook_cell" and "file" in e["location"]), None)
        location = dict(source="notebook_cell", cell_index=int(cell[2]), **({"file": file} if file else {}), **spot)
    else:
        location = dict(source="code_file", file=named, **spot)
    return dict(location=location, finding=issue["description"], basis=issue["basis"],
                **({"inferred_from": issue["inferred_from"]} if issue.get("inferred_from") else {}))


def mend(answer, code_analysis, transcription):
    """Give every reference to an issue, an inconsistency or a page an evidence item. What has none is left to drop_references."""
    try:
        faculty = answer["faculty_view"]
        evidence, experiments = faculty["evidence"], faculty["experiments"]
        known = {e["id"] for e in evidence}
        issues = {i["issue_id"]: i for i in code_analysis["issues"]}
        differences = {i["id"]: i for i in faculty["inconsistencies"]}
        pages = {s["section_id"]: s["pages"] for s in transcription["sections"]}
        number, meant = max([int(i[1:]) for i in known if re.fullmatch(r"E\d+", i)], default=0), {}

        def evidence_for(ref):
            nonlocal number
            if ref in meant:
                return meant[ref]
            if ref in pages:
                here = [e["id"] for e in evidence if e["location"]["source"] == "report" and e["location"].get("page") in pages[ref]][:3]
                if here:
                    meant[ref] = here
                    return here
                new = dict(location=dict(source="report", page=pages[ref][0], report_section_id=ref), finding=PAGE_ONLY, basis="inferred", inferred_from=ref)
            elif ref in issues:
                new = of_issue(issues[ref], evidence)
            elif ref in differences:
                new = dict(location=dict(differences[ref]["locations"][0]), finding=differences[ref]["description"], basis="verified")
            else:
                meant[ref] = []
                return []
            same = [e["id"] for e in evidence if place_of(e["location"]) == place_of(new["location"])
                    and e["location"].get("line_start") == new["location"].get("line_start")]
            if not same:
                number += 1
                evidence.append(dict(new, id=f"E{number}", experiment_id=experiments[0]["experiment_id"] if len(experiments) == 1 else None, dimensions=[]))
                same = [f"E{number}"]
            meant[ref] = same
            return same

        def corrected(refs):
            return list(dict.fromkeys(e for r in refs for e in ([r] if r in known else evidence_for(r) or [r])))
        for x in experiments:
            for part in (*x["requirements"], *x["marks"]["dimensions"]):
                before = list(part["evidence_refs"])
                part["evidence_refs"] = corrected(before)
                if "score" in part:
                    for e in evidence:
                        if e["id"] in part["evidence_refs"] and e["id"] not in known and part["id"] not in e["dimensions"]:
                            e["dimensions"].append(part["id"])
        for name in ("concepts_understood", "concepts_needing_practice"):
            for concept in faculty[name]:
                concept["evidence_refs"] = corrected(concept["evidence_refs"])
        for q in faculty["viva_questions"]:
            q["related_refs"] = list(dict.fromkeys(e for r in q["related_refs"] for e in ([r] if r in known or r in differences else evidence_for(r) or [r])))
    except (KeyError, TypeError, AttributeError, ValueError, IndexError):
        pass  # a malformed answer is left to the schema


WHOLE_LINE, NOTHING, LIMITS = "(delete this line)", "(nothing written)", dict(wrote=300, correct=300, why=260)


def short(text, most):
    """The text, cut after a whole sentence, line or word when the form has no room for all of it."""
    if len(text) <= most:
        return text
    part = text[:most - 2]
    return part[:max(part.rfind(end) for end in (". ", "\n", " ")) if " " in part or "\n" in part else len(part)].rstrip() + " …"


def fitted(answer):
    """The parts that Python writes, made to fit the form. The model cannot correct them, so they may never cost a report.

    A line that is only one bracket too many has an empty correction. The form asks for at least one character there, and a complete and
    correct report was thrown away after three equal answers.
    """
    def row(m):
        m = dict(m, **{k: short(m[k], most) for k, most in LIMITS.items()})
        return dict(m, wrote=m["wrote"] if m["wrote"].strip() else NOTHING, correct=m["correct"] if m["correct"].strip() else WHOLE_LINE,
                    why=m["why"] if m["why"].strip() else "Compare this line with the correct one.")
    try:
        for view in (answer["faculty_view"], answer["student_view"]):
            view["mistakes"] = [row(m) for m in view["mistakes"]]
        view.update(overall_summary=short(view["overall_summary"], 560), viva_task=short(view["viva_task"], 400))
    except (KeyError, TypeError, AttributeError):
        pass  # a malformed answer is left to the schema


def bare(answer):
    """The marks without any evidence, as (experiment, dimension). A mark of 0 for work that is not there needs none."""
    return [(x, d) for x in answer["faculty_view"]["experiments"] for d in x["marks"]["dimensions"]
            if not d["evidence_refs"] and (d["score"] or x["completion"] != "not_found")]


def complete(client, system, request, answer, submission, transcription, check, log, guard):
    """Ask for the places of these marks. The scores are fixed before, and a wrong place is left out. Nothing here can hold back a report."""
    open_ = bare(answer)
    if not open_:
        return
    # The long first part is the same request as before, so Ollama has read it already.
    listed = "\n".join(f"- {d['id']} ({d['name']}), {d['score']} of 20, experiment {x['experiment_id']}: {d['rationale']}" for x, d in open_)
    schema = load_json(read(BASE / "v0/evidence_schema.json"))
    request += ("\nThe marks are decided and stay as they are. These marks have no evidence yet:\n" + listed + "\n"
                "Name for each of them one or two places in the submission or in the record that the reason is about, and what can be seen there "
                "(\"finding\", one sentence). For the record give \"source\": \"report\" and the page number. For a file give \"source\": \"code_file\", the "
                "file name and the line. For a notebook give \"source\": \"notebook_cell\" and cell_index. Do not write the report again. Return only this JSON "
                "object: {\"evidence\": [...]}.\n")

    def location(e):
        keys = dict(report=("page",), code_file=("file", "line_start"), notebook_cell=("cell_index", "file"))[e["source"]]
        return dict(source=e["source"], **{k: e[k] for k in keys if k in e})

    def places(found):
        errors = [f"schema: {e.json_path}: {e.message[:200]}" for e in jsonschema.Draft202012Validator(schema).iter_errors(found)]
        return errors
    try:
        found = ask(client, system, request, schema, places, log, guard, None, 1024, retries=0)["evidence"]
    except Review:
        return  # the trace says that the evidence is incomplete, and faculty sees it
    before = copy.deepcopy(answer["faculty_view"])
    evidence = answer["faculty_view"]["evidence"]
    number = max([int(e["id"][1:]) for e in evidence], default=0)
    for e in found:
        place, mine = location(e), [(x, d) for x, d in open_ if d["id"] == e["dimension"]]
        needed = dict(report="page", code_file="file", notebook_cell="cell_index")[e["source"]]
        if not mine or needed not in place:
            continue
        if location_errors("", place, submission, transcription):
            place.pop("line_start", None)
            if location_errors("", place, submission, transcription):
                continue
        number += 1
        evidence.append(dict(id=f"E{number}", location=place, finding=e["finding"], basis="verified", experiment_id=mine[0][0]["experiment_id"], dimensions=[e["dimension"]]))
        for _, d in mine:
            d["evidence_refs"].append(f"E{number}")
    if check(answer):
        answer["faculty_view"] = before


def fix(answer, submission):
    """The first answer of the code reader: a reason that it forgot, and line numbers that the file does not have. True when something changed."""
    changed = False
    try:
        size = dict(submission.files)
        for name, cells in submission.cells.items():
            size.update({f"cell {i}" if len(submission.cells) == 1 else f"{name} cell {i}": n for i, n in cells.items()})
        for issue in answer["issues"]:
            if issue.get("basis") == "inferred" and "inferred_from" not in issue:
                issue["inferred_from"], changed = "The code reader gave no source.", True
            place, last = issue["location"], size.get(issue["location"]["file_or_cell"])
            first, end = place.get("line_start"), place.get("line_end")
            if last and (max(first or 1, end or 1) > last or first and end and first > end):
                place.pop("line_start", None)  # the file is right, the lines are not. Without lines the issue points to the whole file
                place.pop("line_end", None)
                changed = True
    except (KeyError, TypeError, AttributeError):
        pass
    return changed
