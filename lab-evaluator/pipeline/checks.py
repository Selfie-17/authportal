"""Python owns every number and checks every citation. The kit's rules stay as they are."""
from contextlib import redirect_stdout
import importlib.util
import io
import re

from .code_reader import span_errors

DIMENSIONS = {
    "D1": "Experiment completion and adherence to objectives",
    "D2": "Implementation and logical correctness",
    "D3": "Results and observation quality",
    "D4": "Conceptual understanding and code-report consistency",
    "D5": "Organization, documentation and demonstration readiness"}
OCR_UNVERIFIED = "OCR unverified - faculty check needed"
# Words that belong to faculty review and must never reach a student.
FACULTY_WORDS = re.compile(r"plagiar|copied from|integrity concern|attention flag|faculty note|ai[- ]generated|"
                           r"suspicious|\bcells?\s+\d+|\blines?\s+\d+|\b(?:[EI]\d+|D[1-5])\b", re.I)


def band(score):
    return next(name for low, name in ((17, "excellent"), (13, "good"), (9, "satisfactory"), (5, "weak"), (0, "very_weak"))
                if score >= low)


def tidy(value):
    value = round(value, 2)
    return int(value) if value == int(value) else value


def finish(answer, facts):
    """Write totals, bands, averages, copies of marks and known facts. Malformed parts are left to the schema."""
    if not isinstance(answer, dict):
        return
    answer.update(schema_version="1.0", status="provisional", inputs_summary=dict(facts["inputs"]),
                  student=dict(id=facts["student_id"], name=None, lab=facts["lab"], batch=None))
    try:
        experiments = answer["faculty_view"]["experiments"]
        for x in experiments:
            for d in x["marks"]["dimensions"]:
                d.update(max=20, band=band(d["score"]), name=DIMENSIONS[d["id"]])
            x["marks"].update(total=tidy(sum(d["score"] for d in x["marks"]["dimensions"])), max_total=100)
        totals = [x["marks"]["total"] for x in experiments]
        answer["marks_summary"] = dict(
            experiments=[dict(experiment_id=x["experiment_id"], title=x["title"], completion=x["completion"],
                              total=x["marks"]["total"], max_total=100) for x in experiments],
            average_total=tidy(round(sum(totals) / len(totals), 1)))
        copies = answer["student_view"]["provisional_marks"]["experiments"]
        if len(copies) == len(experiments):
            for mine, x in zip(copies, experiments):
                mine.update(title=x["title"], total=x["marks"]["total"], max_total=100,
                            scores={d["id"]: d["score"] for d in x["marks"]["dimensions"]})
    except (KeyError, TypeError, ZeroDivisionError, StopIteration, AttributeError):
        pass


def kit_check(path):
    """Load the kit's own validator. It prints student text, so its output is discarded."""
    spec = importlib.util.spec_from_file_location("kit_validate_output", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)

    def check(answer, schema, experiments):
        # Older jsonschema releases cannot resolve "#/$defs" under the kit's relative $id.
        # The file and the schema sent to the model stay unchanged.
        schema = {k: v for k, v in schema.items() if k != "$id"}
        with redirect_stdout(io.StringIO()):
            return module.check(answer, schema, experiments)
    return check


def location_errors(where, place, submission, transcription):
    source = place["source"]
    if source == "code_file":
        if place["file"] not in submission.files:
            return [f"{where}: file {place['file']} does not exist."]
        return span_errors(where, place.get("line_start"), place.get("line_end"), submission.files[place["file"]])
    if source == "notebook_cell":
        names = [place["file"]] if "file" in place else list(submission.cells)
        if len(names) != 1:
            return [f"{where}: name the notebook in \"file\". Every notebook_cell location needs it here, also in code_locations. "
                    f"Use one of: {', '.join(submission.cells)}."]
        cells = submission.cells.get(names[0], {})
        if place["cell_index"] not in cells:
            return [f"{where}: notebook cell {place['cell_index']} does not exist."]
        return span_errors(where, place.get("line_start"), place.get("line_end"), cells[place["cell_index"]])
    if source == "report":
        if place["page"] > transcription["page_count"]:
            return [f"{where}: report page {place['page']} does not exist."]
        sections = {s["section_id"]: s["pages"] for s in transcription["sections"]}
        named = place.get("report_section_id")
        if named is not None and place["page"] not in sections.get(named, []):
            return [f"{where}: section {named} is not on report page {place['page']}."]
    return []


def wrong_cells(answer, submission):
    """Catch a cell number that exists but is not the cell described, such as an execution count."""
    fix = "cell_index is the number in the cell id (\"cell 3\" is 3). It is not the execution count and does not start at 0."
    only = next(iter(submission.cells), None)
    faculty, found = answer["faculty_view"], []

    def cell(place):
        return submission.sources.get((place.get("file", only), place.get("cell_index")))
    for x in faculty["experiments"]:
        for place in x["code_locations"]:
            if place["source"] == "notebook_cell" and (cell(place) or ("code",))[0] != "code":
                found.append(f"{x['experiment_id']}: code_locations names cell {place['cell_index']}, which is not a code cell. {fix}")
    # Only names that cannot be ordinary words: is_prime, or average written as average(...).
    defined = {n for _, text in submission.sources.values() for n in re.findall(r"^[ \t]*(?:def|class)[ \t]+(\w+)", text, re.M)}
    for e in faculty["evidence"]:
        if e["location"]["source"] != "notebook_cell" or not cell(e["location"]):
            continue
        named = {n for n in defined if re.search(rf"\b{re.escape(n)}" + (r"\b" if "_" in n else r"\("), e["finding"])}
        text = cell(e["location"])[1]
        if named and not any(re.search(rf"\b{re.escape(n)}\b", text) for n in named):
            found.append(f"{e['id']}: cell {e['location']['cell_index']} does not contain {', '.join(sorted(named))}. {fix}")
    return found


def reference_help(answer, found):
    """The kit says only "not found". Say which ids are allowed, so a retry can succeed."""
    bad = sorted({m[1] for e in found if (m := re.search(r"evidence ref (\S+) not found", e))})
    if not bad:
        return []
    ids = ", ".join(e["id"] for e in answer["faculty_view"]["evidence"]) or "none yet"
    return [f"Every evidence_refs list may contain only ids of items in faculty_view.evidence (now: {ids}). "
            f"Remove {', '.join(bad)} from every evidence_refs list. Ids such as R1 (record section), I1 (inconsistency) or C1 "
            "(code reader issue) are not evidence ids. To rely on one, add an evidence item with a new E id and its location, "
            "then cite that E id."]


def drop_references(answer):
    """Remove references to things that are not evidence. Return the removed ids. Marks and text stay as they are."""
    try:
        faculty = answer["faculty_view"]
        evidence = {e["id"] for e in faculty["evidence"]}
        others = {i["id"] for i in faculty["inconsistencies"]}
    except (KeyError, TypeError):
        return []
    removed = set()

    def visit(value):
        for key, item in value.items() if isinstance(value, dict) else ():
            allowed = dict(evidence_refs=evidence, related_refs=evidence | others).get(key)
            if allowed is not None and isinstance(item, list):
                removed.update(str(r) for r in item if r not in allowed)
                value[key] = [r for r in item if r in allowed]
            else:
                visit(item)
        for item in value if isinstance(value, list) else ():
            visit(item)
    visit(faculty)
    return sorted(removed)


def evidence_of_inconsistencies(answer):
    """In the lists of concepts, an inconsistency id (I1) becomes the evidence ids of the same page, cell or file. Marks never change."""
    try:
        faculty = answer["faculty_view"]

        def place(p):
            return tuple(p.get(k) for k in ("source", "page", "report_section_id", "cell_index", "file"))
        at = {}
        for e in faculty["evidence"]:
            at.setdefault(place(e["location"]), []).append(e["id"])
        meant = {i["id"]: [e for p in i["locations"] for e in at.get(place(p), [])] for i in faculty["inconsistencies"]}
        for name in ("concepts_understood", "concepts_needing_practice"):
            for concept in faculty[name]:
                concept["evidence_refs"] = list(dict.fromkeys(e for r in concept["evidence_refs"] for e in meant.get(r, [r])))
    except (KeyError, TypeError, AttributeError):
        pass  # a malformed answer is left to the schema


def sections_of_pages(answer, transcription):
    """Each location in the record names a page and a section. Faculty looks at the page, so the section follows from it.

    The model often writes the question number as the section (question 5 on page 3: R5). Three such answers left a student without a report.
    """
    first = {}
    for s in transcription["sections"]:
        for page in s["pages"]:
            first.setdefault(page, []).append(s["section_id"])

    def visit(value):
        if isinstance(value, dict):
            named, here = value.get("report_section_id"), first.get(value["page"]) if type(value.get("page")) is int else None
            if value.get("source") == "report" and named is not None and here and named not in here:
                value["report_section_id"] = here[0]
        for item in value.values() if isinstance(value, dict) else value if isinstance(value, list) else ():
            visit(item)
    if isinstance(answer, dict):
        visit(answer.get("faculty_view"))


def source_of_results(answer, submission):
    """Whether the upload has saved outputs is a fact. Without any, the results can only stand in the record."""
    try:
        for x in answer["faculty_view"]["experiments"]:
            if x["results"]["source"] == "saved_output" and not submission.has_output:
                x["results"].update(source="reported_only", note="The upload has no saved output. Compare the results in the record.")
    except (KeyError, TypeError, AttributeError):
        pass  # a malformed answer is left to the schema


def citation_errors(answer, submission, transcription):
    """Reject files, cells, lines and pages that do not exist, and claims nothing can support."""
    faculty, found = answer["faculty_view"], []
    places = [(e["id"], e["location"]) for e in faculty["evidence"]]
    places += [(i["id"], p) for i in faculty["inconsistencies"] for p in i["locations"]]
    places += [("unmapped", u["location"]) for u in faculty["unmapped"]]
    for x in faculty["experiments"]:
        name = x["experiment_id"]
        places += [(name, p) for p in x["code_locations"] + x["report_locations"]]
        if any(p["source"] not in ("code_file", "notebook_cell") for p in x["code_locations"]):
            found.append(f"{name}: code_locations may only point to uploaded code.")
        if x["results"]["source"] == "verified_execution":
            found.append(f"{name}: no code was executed, so results cannot be verified_execution.")
        if x["results"]["source"] == "saved_output" and not submission.has_output:
            found.append(f"{name}: the upload has no saved output.")
    for where, place in places:
        found += location_errors(where, place, submission, transcription)
    known = {e["id"] for e in faculty["evidence"]}
    for part in ("concepts_understood", "concepts_needing_practice"):
        found += [f"{part}: evidence ref {r} not found" for c in faculty[part] for r in c["evidence_refs"] if r not in known]
    return found


def strings(value):
    if isinstance(value, str):
        yield value
    elif isinstance(value, (dict, list)):
        for item in value.values() if isinstance(value, dict) else value:
            yield from strings(item)


def student_errors(view, names, other_ids):
    """The student view must not carry file names, code positions, faculty notes or other students."""
    text = "\n".join(strings(view))
    found = []
    match = FACULTY_WORDS.search(text)
    if match:
        found.append(f"student_view: remove \"{match[0]}\". Do not use code positions or faculty-only terms.")
    if any(re.search(rf"(?<!\w){re.escape(n)}(?!\w)", text) for n in names):
        found.append("student_view: remove the file name.")
    if any(re.search(rf"(?<!\w){re.escape(n)}(?!\w)", text) for n in other_ids):
        found.append("student_view: remove the other student's id.")
    return found


def blocking_reasons(answer, record, submission, transcription, code_pages, flagged_text, blank_pages):
    """Reasons a person must check before approval. They never change a mark."""
    reasons = []
    experiments = answer["faculty_view"]["experiments"]
    unverified = [x["experiment_id"] for x in experiments if not x["code_locations"]
                  and (x["completion"] != "not_found" or code_pages)]
    if not record["code_uploaded"]:
        reasons.append(f"{OCR_UNVERIFIED}: no code file was uploaded, so any code exists only in handwriting.")
    elif unverified:
        reasons.append(f"{OCR_UNVERIFIED}: no uploaded code is linked to {', '.join(unverified)}.")
    bare = [f"{x['experiment_id']} {d['id']}" for x in experiments if x["completion"] != "not_found"
            for d in x["marks"]["dimensions"] if not d["evidence_refs"]]
    if bare:
        reasons.append(f"No evidence is cited for these scores: {', '.join(bare)}.")
    if blank_pages:
        reasons.append(f"OCR found no text on record page(s) {', '.join(map(str, blank_pages))}. Check the original pages.")
    if flagged_text:
        reasons.append("The submission contains text that may be addressed to the evaluator.")
    return reasons
