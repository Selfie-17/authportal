"""Moderation rules for explicitly executable, numbered Python assignments.

The first two dimensions form a single 40-point delivery rubric. The other
60 points remain independent of whether the submitted file is active.
"""
import ast
import re


class NeedsModeration(ValueError):
    """Evidence is too incomplete for a numeric recommendation."""


def supports_v3(plan):
    return bool(plan and not plan["custom_marks"] and re.search(
            r"\b(?:executable (?:python )?code|execute each program)\b",
            " ".join(plan["rules"].lower().split())))


def check_plan(plan, items):
    if not supports_v3(plan):
        raise NeedsModeration("This rubric needs a manual requiring executable code without custom weights.")
    if [item["number"] for item in items] != list(range(1, len(plan["tasks"]) + 1)):
        raise NeedsModeration("Question mapping is incomplete.")
    for item in items:
        block = item["code"]
        if (not block or block["state"] in {"uncertain", "syntax_error"}
                or not item["record"] or item["uncertain"]):
            # A file-wide parse failure can otherwise debit every exercise.
            raise NeedsModeration(f'Q{item["number"]} requires manual source or scan mapping.')


def calibrate(row, item, plan, tree):
    """Replace source credit as a unit, never stack a second inactivity tariff."""
    scores = row["scores"]
    reasons = row["deductions"]
    state = row["state"]
    if state in ("comments_only", "string_literal"):
        empty = len(item["code"]["lines"]) <= 1 and tree is not None and not tree.body
        if empty:
            scores.update(D1=0, D2=0)
            reasons["D1"] = "A heading alone does not address the assigned task."
            reasons["D2"] = "No implementation is present."
        else:
            # Same rule for all questions, regardless of the number of commented
            # lines, length of the file or number of tests recorded in the PDF.
            scores.update(D1=5, D2=8)
            reasons["D1"] = "Written attempt earns 5. The required active Python program is absent."
            reasons["D2"] = "Inactive source retains 8 for the intended approach. No functioning implementation was demonstrated."
            if not tree or not tree.body or row["logic"] != "supported":
                row["review"].append("Verify partial credit for the intended algorithm before approval.")
    elif state == "active":
        if not tree or not tree.body:
            raise NeedsModeration(f'Q{row["number"]} cannot be parsed independently.')
        if all(isinstance(stmt, ast.Pass) or
               (isinstance(stmt, ast.Expr) and isinstance(stmt.value, ast.Constant))
               for stmt in tree.body):
            scores.update(D1=0, D2=0)
            reasons["D1"] = "Placeholder only. The task has not been attempted in code."
            reasons["D2"] = "No implementation is present."
            row["logic"] = "review"
    if plan["tests"] and not row["cases"]:
        # Cannot distinguish a missing table from an OCR failure.
        raise NeedsModeration(f'Q{row["number"]} needs its sample table checked.')
    if row["review"]:
        row["confidence"] = "low"
    elif reasons and row["confidence"] == "high":
        row["confidence"] = "medium"
    row["total"] = round(sum(scores.values()), 2)
    return row
