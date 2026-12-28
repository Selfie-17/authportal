"""Validate an evaluator output against the schema plus cross-field rules.

Usage: python validate_output.py output.json [schema.json] [--experiments "Exp 1,Exp 2,..."]
"""
import json
import sys
from pathlib import Path

import re

import jsonschema


def _sentences(text):
    return [s for s in re.split(r"(?<=[.!?])\s+", text.strip()) if s]


def ste_check(output):
    """ASD-STE100 length checks. Student view: errors. Faculty view: warnings."""
    errors, warnings = [], []
    sv = output["student_view"]

    def check(text, limit, where, bucket):
        for s in _sentences(text):
            n = len(s.split())
            if n > limit:
                bucket.append(f"STE {where}: {n} words (max {limit}): {s[:60]}...")

    for s in sv["next_steps"]:
        check(s, 20, "student next_steps", errors)
        if len(_sentences(s)) > 1:
            errors.append(f"STE student next_steps: one instruction per sentence: {s[:60]}")
    texts = [sv["overall_summary"], *sv["did_well"], *sv["improve"],
             *[c["why"] for c in sv["concepts_to_revise"]],
             sv["provisional_marks"]["notice"],
             *[e["comment"] for e in sv["provisional_marks"]["experiments"]]]
    for s in texts:
        check(s, 25, "student", errors)
    if len(_sentences(sv["overall_summary"])) > 6:
        errors.append("STE student overall_summary: more than 6 sentences")

    fv = output["faculty_view"]
    ftexts = [x["feedback"] for x in fv["experiments"]]
    for x in fv["experiments"]:
        ftexts += [x["implementation"]["note"], x["results"]["note"], x["observations"]["note"], x["understanding"]["note"]]
        ftexts += [d["rationale"] for d in x["marks"]["dimensions"]]
    ftexts += [e["finding"] for e in fv["evidence"]] + [i["description"] for i in fv["inconsistencies"]]
    for s in ftexts:
        check(s, 25, "faculty", warnings)
    return errors, warnings


def check(output, schema, manual_experiments=None):
    errors = [f"schema: {e.json_path}: {e.message}"
              for e in jsonschema.Draft202012Validator(schema).iter_errors(output)]
    if errors:
        return errors

    fv = output["faculty_view"]
    exps = fv["experiments"]
    ev_ids = {e["id"] for e in fv["evidence"]}
    questions = fv.get("question_reviews", [])
    if questions:
        numbers = [q["number"] for q in questions]
        # A partial review may leave questions out, but each one must be listed for manual review.
        left_out = numbers[-1] - len(numbers)
        if len(exps) != 1 or numbers[0] < 1 or numbers != sorted(set(numbers)) or left_out > len(fv["unmapped"]):
            errors.append("Invalid question sequence or experiment count")
        else:
            for q in questions:
                if abs(sum(q["scores"].values()) - q["total"]) > 1e-8:
                    errors.append("Question total disagrees with dimensions")
                if set(q["deductions"]) != {k for k,v in q["scores"].items() if v < 20}:
                    errors.append("Missing or extra question deduction")
                if not set(q["evidence_refs"]) <= ev_ids or (q["deductions"] and not q["evidence_refs"]):
                    errors.append("Question evidence missing")
            from statistics import mean
            for dim in exps[0]["marks"]["dimensions"]:
                if round(mean(q["scores"][dim["id"]] for q in questions), 1) != dim["score"]:
                    errors.append("Question average disagrees with dimension")
    inc_ids = {i["id"] for i in fv["inconsistencies"]}
    exp_ids = [x["experiment_id"] for x in exps]
    if len(exp_ids) != len(set(exp_ids)):
        errors.append("duplicate experiment_id")

    for x in exps:
        dims = x["marks"]["dimensions"]
        ids = [d["id"] for d in dims]
        if ids != ["D1", "D2", "D3", "D4", "D5"]:
            errors.append(f"{x['experiment_id']}: dimensions must be D1-D5 in order, got {ids}")
        total = sum(d["score"] for d in dims)
        if abs(total - x["marks"]["total"]) > 1e-9:
            errors.append(f"{x['experiment_id']}: total {x['marks']['total']} != sum of scores {total}")
        if x["completion"] == "not_found" and total != 0:
            errors.append(f"{x['experiment_id']}: not_found experiment must score 0")

    summ = output["marks_summary"]["experiments"]
    expect = [(x["experiment_id"], x["title"], x["completion"], x["marks"]["total"]) for x in exps]
    if [(e["experiment_id"], e["title"], e["completion"], e["total"]) for e in summ] != expect:
        errors.append("marks_summary does not match faculty_view.experiments")
    if exps:
        avg = sum(x["marks"]["total"] for x in exps) / len(exps)
        if abs(avg - output["marks_summary"]["average_total"]) > 0.051:
            errors.append(f"average_total should be {avg:.1f}")

    stu = output["student_view"]["provisional_marks"]["experiments"]
    expect = [(x["title"], {d["id"]: d["score"] for d in x["marks"]["dimensions"]}, x["marks"]["total"]) for x in exps]
    if [(e["title"], e["scores"], e["total"]) for e in stu] != expect:
        errors.append("student_view marks do not match faculty_view marks")

    refs = [r for x in exps for d in x["marks"]["dimensions"] for r in d["evidence_refs"]]
    refs += [r for x in exps for q in x["requirements"] for r in q["evidence_refs"]]
    for r in refs:
        if r not in ev_ids:
            errors.append(f"evidence ref {r} not found")
    for q in fv["viva_questions"]:
        for r in q["related_refs"]:
            if r not in ev_ids | inc_ids:
                errors.append(f"viva ref {r} not found")
    ste_errors, ste_warnings = ste_check(output)
    errors += ste_errors
    for w in ste_warnings:
        print("warning:", w)

    if manual_experiments is not None:
        missing = set(manual_experiments) - set(exp_ids)
        extra = set(exp_ids) - set(manual_experiments)
        if missing:
            errors.append(f"manual experiments missing from output: {sorted(missing)}")
        if extra:
            errors.append(f"experiments not in manual: {sorted(extra)}")
    return errors


if __name__ == "__main__":
    args = sys.argv[1:]
    manual = None
    if "--experiments" in args:
        i = args.index("--experiments")
        manual = [s.strip() for s in args[i + 1].split(",")]
        del args[i:i + 2]
    out = json.loads(Path(args[0]).read_text())
    schema_path = args[1] if len(args) > 1 else Path(__file__).with_name("output_schema.json")
    schema = json.loads(Path(schema_path).read_text())
    errs = check(out, schema, manual)
    print("\n".join(errs) if errs else "OK")
    sys.exit(1 if errs else 0)
