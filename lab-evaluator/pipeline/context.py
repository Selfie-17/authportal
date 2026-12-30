"""The course knowledge that v0 puts beside a submission, and what the evaluator did with it."""
import re

from .ocr import fingerprint

MARK = re.compile(r"\s*\[\s*((?:[KG]\d{1,3})(?:\s*[,;]\s*[KG]\d{1,3})*)\s*\]")
RULES = (
    "<context_rules>\n"
    "The next blocks are background from the college. The student did not write them.\n"
    "- Judge only the student's own work: <submission> and <report_transcription>. Give marks only by the rubric and the manual.\n"
    "- Never say that something from the background stands in the submission. It is never an entry in faculty_view.evidence.\n"
    "- Something that is missing from the background, or a relationship that is marked INFERRED, is no mistake of the student.\n"
    "- A concept that is only named in the submission does not prove that the student understood it.\n"
    "- <earlier_feedback> is about older work. It must not raise or lower any mark.\n"
    "- When a rationale relies on a background item, add its id in square brackets, for example [K2]. Use no other ids there.\n"
    "- If the background and the manual disagree, follow the manual.\n"
    "</context_rules>\n\n")
OUR_TAGS = re.compile(r"</?\s*(?:assignment|reference_material|academic_relationships|earlier_feedback|context_rules|lab_manual|submission|"
                      r"report_transcription|student|output_schema|question_checks|code_analysis)\b", re.I)


def plain(text):
    """Text from a file cannot open or close one of the blocks."""
    return OUR_TAGS.sub(lambda m: m[0].replace("<", "("), text)


class Context:
    def __init__(self, assignment, found, shown):
        """found: the portal's answer. shown: texts that the evaluator reads anyway, so that they are named but not repeated."""
        self.assignment, self.items, self.earlier = assignment, found.get("items") or [], found.get("earlier") or []
        self.repeated = {i["ref"] for i in self.items if i["kind"] == "KNOWLEDGE" and i["text"].strip() in shown}
        self.key = fingerprint([assignment, self.items, self.earlier])
        self.answer, self.uses, self.unknown, self.left_out = None, {}, 0, False

    def text(self, other_task=False):
        """The blocks for the evaluator. other_task: the manual is about another task, so its background would mislead."""
        self.left_out = bool(other_task)
        if other_task:
            return ""
        rows = [RULES, "<assignment>\n" + plain(self.assignment) + "\n</assignment>\n\n"]
        known = [f"[{i['ref']}] {i['label']}" + (" (you have this text already)" if i["ref"] in self.repeated else "\n" + plain(i["text"]))
                 for i in self.items if i["kind"] == "KNOWLEDGE"]
        if known:
            rows.append("<reference_material>\n" + "\n\n".join(known) + "\n</reference_material>\n\n")
        paths = [f"[{i['ref']}] {i['status']} (confidence {i['score']:.2f}): {plain(i['text'])}" for i in self.items if i["kind"] == "RELATION"]
        if paths:
            rows.append("<academic_relationships>\n" + "\n".join(paths) + "\n</academic_relationships>\n\n")
        before = [f"- Week {e['week']}: {plain(e['feedback'])}" + (f" To practise: {', '.join(map(plain, e['practice']))}." if e["practice"] else "")
                  for e in self.earlier]
        if before:
            rows.append("<earlier_feedback>\n" + "\n".join(before) + "\n</earlier_feedback>\n\n")
        return "".join(rows)

    def take(self, answer):
        """Move the ids of background items out of the answer, so that no report shows them, and keep where each one was used."""
        if answer is not self.answer:
            self.answer, self.uses, self.unknown = answer, {}, 0
        known = {i["ref"] for i in self.items}

        def clean(text, place):
            for match in MARK.finditer(text):
                for ref in re.findall(r"[KG]\d+", match[1]):
                    if ref in known:
                        if place not in self.uses.setdefault(ref, []):
                            self.uses[ref].append(place)
                    else:
                        self.unknown += 1  # an invented id is not a source
            return MARK.sub("", text)

        def walk(value, place):
            if isinstance(value, dict):
                here = value.get("experiment_id") if isinstance(value.get("experiment_id"), str) else value.get("id") if value.get("id") in ("D1", "D2", "D3", "D4", "D5") else None
                place = " ".join(p for p in (place, here) if p)
                for name, item in value.items():
                    value[name] = clean(item, place or "summary") if isinstance(item, str) else walk(item, place)
            elif isinstance(value, list):
                value[:] = [clean(item, place or "summary") if isinstance(item, str) else walk(item, place) for item in value]
            return value
        walk(answer, "")

    def used(self):
        return dict(leftOut=self.left_out, repeated=sorted(self.repeated), uses=self.uses, unknownIds=self.unknown)


def where(location):
    """One evidence place in words: the page, or the file with its lines or cell."""
    kind = location.get("source")
    if kind == "report":
        return f"Record page {location.get('page')}"
    if kind == "notebook_cell":
        return f"Notebook cell {location.get('cell_index')}"
    lines = [location.get("line_start"), location.get("line_end")]
    text = f"{location.get('file') or 'Code'}"
    return text if lines[0] is None else f"{text}, line {lines[0]}" if lines[1] in (None, lines[0]) else f"{text}, lines {lines[0]} to {lines[1]}"


def evidence(evaluation):
    """Which mark rests on which place in the submission. The checks have already proved that every place exists."""
    view = evaluation["faculty_view"]
    places = {e["id"]: e for e in view["evidence"]}
    return [dict(experiment=x["experiment_id"], dimension=d["id"], name=d["name"], evidence=[
        dict(id=r, place=where(places[r]["location"]), finding=places[r]["finding"][:400]) for r in d["evidence_refs"] if r in places])
        for x in view["experiments"] for d in x["marks"]["dimensions"]]
