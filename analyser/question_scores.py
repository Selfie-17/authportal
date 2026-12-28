"""Conservative provisional rubric. Model-only allegations never cost points."""
import ast
import math
import operator
import re
from statistics import mean

from question_review import issues
from report_checks import reconcile

DIMS = ("D1", "D2", "D3", "D4", "D5")
INACTIVE = {"string_literal", "comments_only", "syntax_error"}


def intended_tree(block):
    text = "\n".join(block["lines"].values()).strip()
    if block["state"] == "string_literal":
        text = re.sub(r"^(?:'{3}|\"{3})|(?:'{3}|\"{3})$", "", text)
    try:
        return ast.parse(text)
    except SyntaxError:
        return None


def input_count(tree):
    return sum(isinstance(node, ast.Call) and isinstance(node.func, ast.Name)
               and node.func.id == "input" for node in ast.walk(tree))


def viva(n, block, tree):
    prefix = f"Q{n}: "
    if not tree or not tree.body:
        return (prefix + "What must you verify before demonstrating this block?",
                "Check the original source, its syntax, and whether the statements are active.")
    nodes = list(ast.walk(tree))
    branch = next((node for node in nodes if isinstance(node, ast.If)), None)
    if branch:
        return (prefix + "Which condition selects the first branch? What happens if it is false?",
                f"The condition is {ast.unparse(branch.test)}. " +
                ("Control passes to the alternative branch." if branch.orelse else "The branch body is skipped."))
    if any(isinstance(node, ast.IfExp) for node in nodes):
        expr = next(node for node in nodes if isinstance(node, ast.IfExp))
        return (prefix + f"What happens if {ast.unparse(expr.test)} is false in the conditional expression?",
                f"Python evaluates only the alternative expression {ast.unparse(expr.orelse)}.")
    if any(isinstance(node, (ast.Div, ast.Mod)) for node in nodes):
        return (prefix + "What happens if the divisor is zero for ordinary Python numbers?",
                "Division and modulo raise ZeroDivisionError. Check the divisor before calculating.")
    if any(isinstance(node, ast.Slice) for node in nodes):
        return (prefix + "How does a slice differ from indexing at an out-of-range position?",
                "Slices clip to the sequence bounds. An invalid single index raises IndexError.")
    if any(isinstance(node, ast.Attribute) and node.attr == "split" for node in nodes):
        return (prefix + "What does str.split() do when no separator is given?",
                "It splits on runs of whitespace and omits leading and trailing empty fields.")
    if any(isinstance(node, ast.Compare) for node in nodes):
        expr = next(node for node in nodes if isinstance(node, ast.Compare))
        return (prefix + "Identify the comparison used in this block.", ast.unparse(expr))
    if any(isinstance(node, ast.BinOp) and isinstance(node.op, ast.Mult) for node in nodes):
        expr = next(node for node in nodes if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Mult))
        return (prefix + "Which expression performs multiplication?", ast.unparse(expr))
    if any(isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add) for node in nodes):
        return (prefix + "What does + do when both operands are strings?",
                "It concatenates them in order. It adds no separator.")
    conversions = sorted({node.func.id for node in nodes if isinstance(node, ast.Call)
                          and isinstance(node.func, ast.Name) and node.func.id in {"str", "int", "float", "bool"}})
    if conversions:
        return (prefix + "Which conversion functions appear in the intended code?", ", ".join(conversions))
    if block["state"] == "string_literal":
        return (prefix + "Why does the submitted block produce no output?",
                "Python treats this block as string data. Its statements do not execute.")
    return (prefix + "How many input() calls are written in this block?",
            f"The source contains {input_count(tree)} input() calls.")


def numeric_checks(tree, rows):
    """Check a narrow two-input arithmetic table without evaluating student expressions."""
    if not tree or input_count(tree) != 2:
        return []
    operators = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul,
                 ast.Div: operator.truediv, ast.Mod: operator.mod}
    names, ops = [], []
    for stmt in tree.body:
        if isinstance(stmt, ast.Assign) and input_count(stmt) == 1 and isinstance(stmt.targets[0], ast.Name):
            names.append(stmt.targets[0].id)
        if (isinstance(stmt, ast.Expr) and isinstance(stmt.value, ast.Call)
                and isinstance(stmt.value.func, ast.Name) and stmt.value.func.id == "print"):
            for expr in stmt.value.args:
                if (isinstance(expr, ast.BinOp) and type(expr.op) in operators
                        and isinstance(expr.left, ast.Name) and isinstance(expr.right, ast.Name)
                        and [expr.left.id, expr.right.id] == names):
                    ops.append(operators[type(expr.op)])
    if len(ops) < 2:
        return []
    notes = []
    for i, row in enumerate(rows, 1):
        if not re.fullmatch(r"[0-9., +\-]+", row):
            continue
        values = re.findall(r"[+-]?\d+(?:\.\d+)?", row)
        if len(values) != 2 + len(ops) or any(len(v) > 15 for v in values):
            continue
        a, b, *actual = map(float, values)
        if b and any(not math.isclose(op(a,b), v, abs_tol=0.001) for op,v in zip(ops,actual)):
            notes.append(f"Check arithmetic row {i} against the scan. The transcribed values disagree.")
    return notes


def source_differences(tree, text):
    if not tree:
        return []
    notes = []
    for node in ast.walk(tree):
        if (isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add)
                and isinstance(node.left, ast.Name) and isinstance(node.right, ast.Name)):
            pattern = (r"\b" + re.escape(node.left.id) + r"""\s*\+\s*["'] +["']\s*\+\s*"""
                       + re.escape(node.right.id) + r"\b")
            if re.search(pattern, text):
                notes.append("The handwritten concatenation inserts a space. The submitted expression joins directly.")
    return notes


def grade(item, plan):
    n, block = item["number"], item["code"]
    first, audit = item["proposal"], item["audit"]
    text = "\n".join(item["record"].values())
    rows = item["rows"]
    scores = dict.fromkeys(DIMS, 20)
    deductions, review, observations = {}, [], []
    state = block["state"] if block else "unmapped"
    tree = intended_tree(block) if block else None

    def deduct(dim, points, why):
        scores[dim] = 20 - points
        deductions[dim] = why

    if not block or state == "uncertain":
        review.append("Cannot establish source boundaries. Check the original before grading.")
    elif state in INACTIVE:
        if state == "string_literal":
            why = "Standalone string literal. The enclosed statements do not execute."
        elif state == "comments_only":
            why = "The block contains only comments."
        else:
            why = "A syntax error prevents this file from running."
        deduct("D2", 12, why)
    if block and state != "syntax_error" and tree is not None and not tree.body:
        # Do not also penalize non-execution of an empty answer.
        if len(block["lines"]) <= 1:
            scores["D2"] = 20
            deductions.pop("D2", None)
            deduct("D1", 20, "Only a question heading was found.")
    if state == "active" and tree:
        # Literal zero arithmetic can be checked without interpreting submitted code.
        for stmt in tree.body:
            expr = getattr(stmt, "value", None)
            if (isinstance(expr, ast.BinOp) and isinstance(expr.op, (ast.Div, ast.FloorDiv, ast.Mod))
                    and isinstance(expr.left, ast.Constant) and type(expr.left.value) in (int, float)
                    and isinstance(expr.right, ast.Constant) and expr.right.value == 0):
                deduct("D2", 12, "A top-level arithmetic expression uses a literal zero divisor.")
                break
    if first["logic"] != "meets" or audit["logic"] != "meets":
        review.append("Algorithm needs a manual check. No unproven logic penalty.")
    if item["uncertain"]:
        review.append("Record incomplete or uncertain. Check the original page.")
    expected = plan["tests"]
    if not item["uncertain"]:
        review.extend(numeric_checks(tree, rows))
        observations.extend(source_differences(tree, text))
        if expected and len(rows) < expected:
            if (rows and first["cases"] == audit["cases"] == "insufficient"
                    and tree and input_count(tree) and not re.search(r"(?i)no input required", text)):
                deduct("D3", round(20 * (expected - len(rows)) / expected, 1),
                       f"Only {len(rows)} of {expected} requested test rows located. Confirm the scan.")
            else:
                review.append("Verify sample table coverage on the scan.")
        if rows and len(set(rows)) < len(rows):
            review.append("Repeated test rows. Check whether distinct inputs apply.")
        # Compare input calls in the two implementations, never the layout of an output table.
        written = re.split(r"(?i)sample\s+input|test\s+case", text)[0]
        written = re.split(r"(?im)^\s*(?:program(?:\s*/\s*code)?|code)\s*[:\-]", written)
        if tree and len(written) > 1:
            recorded = len(re.findall(r"\binput\s*\(", written[-1]))
            actual = input_count(tree)
            if actual != recorded and (recorded or re.search(r"(?i)no input required", text)):
                observations.append(f"Input calls in source: {actual}. In written code: {recorded}.")
                if first["match"] == audit["match"] == "material":
                    deduct("D4", 10, observations[-1] + " Check the input procedure.")
                else:
                    review.append("Confirm whether the differing input procedures change the results.")
        # A material label alone cannot distinguish formatting from an incorrect result.
        if "D4" not in deductions and "material" in (first["match"], audit["match"]) and not observations:
            observations.append("Uncorroborated model mismatch excluded from scoring.")
        if "uncertain" in (first["match"], audit["match"]):
            review.append("Record and source alignment uncertain.")
        if first["layout"] == audit["layout"] == "incomplete":
            missing = [s for s in plan["sections"] if s in ("aim", "description") and s not in text.lower()]
            if missing:
                deduct("D5", 5 * len(missing), "Check missing headings: " + ", ".join(missing))
        if first["layout"] != audit["layout"] or "uncertain" in (first["layout"], audit["layout"]):
            review.append("Verify section headings.")
    if block:
        observations.extend(block["checks"])
    if state == "string_literal" and tree:
        numbers = list(map(int, block["lines"]))
        observations.extend(f"L{numbers[line-1]} (inactive): {note}"
                            for line, note in issues(tree))
    question, answer = viva(n, block or {"state":state}, tree)
    # Use an independently checked conceptual viva only when neither reader flags a conflict.
    if (not review and state == "active" and audit["viva_check"] == "supported"
            and first["viva"].endswith("?") and first["answer"]
            and first["match"] == audit["match"] == "consistent"):
        question, answer = f'Q{n}: {first["viva"]}', first["answer"]
    return dict(number=n, task=item["task"], pages=item["pages"], state=state,
                file=block["file"] if block else None, start=block["start"] if block else None,
                end=block["end"] if block else None, cases=rows, scores=scores, total=sum(scores.values()),
                deductions=deductions, review=review, observations=observations,
                confidence="low" if review else "medium" if observations or deductions else "high",
                logic="supported" if tree and tree.body and first["logic"] == audit["logic"] == "meets"
                and not (state == "active" and "D2" in deductions) else "review",
                viva=question, answer=answer,
                code_quote=first["code_quote"], record_quote=first["record_quote"],
                agreement={k:first[k] == audit[k] for k in ("logic","match","cases","layout")})


def build_report(args, plan, items, report, code):
    calibrated = getattr(args, "calibrated", False)
    if calibrated:
        from calibration import calibrate, check_plan
        check_plan(plan, items)
    rows = [grade(item, plan) for item in items]
    if calibrated:
        for row, item in zip(rows, items):
            calibrate(row, item, plan, intended_tree(item["code"]))
    eid = args.ids[0]
    evidence, requirements, vivas, inconsistencies = [], [], [], []
    locations = []
    for r in rows:
        n = r["number"]
        refs = []
        def cite(loc, fact):
            key = f"E{len(evidence)+1}"
            refs.append(key)
            locations.append(loc)
            evidence.append(dict(id=key, location=loc, finding=f"Q{n}: {fact}",
                                 basis="verified", experiment_id=eid, dimensions=list(DIMS)))
        if r["file"]:
            cite(dict(source="code_file", file=r["file"], line_start=r["start"], line_end=r["end"]),
                 "Source classification: " + r["state"].replace("_"," ") + ".")
        for page in r["pages"]:
            cite(dict(source="report", page=page), "Mapped observation page (automatic transcription).")
        r["evidence_refs"] = refs
        if "D4" in r["deductions"]:
            inconsistencies.append(dict(id=f"I{len(inconsistencies)+1}", type="report_vs_code",
                description=f'Q{n}: {r["deductions"]["D4"]}', severity="moderate",
                locations=locations[-len(refs):]))
        status = ("partly_met" if r["deductions"] else "cannot_determine" if r["review"] else "met")
        if calibrated and r["scores"]["D1"] == 0:
            status = "not_met"
        requirements.append(dict(requirement=f'Q{n}. {r["task"]}', status=status,
                                 mandatory=True, evidence_refs=refs))
        vivas.append(dict(question=r["viva"], checks=r["answer"], experiment_id=eid, related_refs=refs))
    if len(vivas) < 3:
        vivas.append(dict(question="How would you check a reported test result?",
                          checks="Repeat the test with the recorded input and compare the actual output.",
                          experiment_id=eid, related_refs=[]))
    count = len(rows)
    flagged = [str(r["number"]) for r in rows if r["review"]]
    inactive = [str(r["number"]) for r in rows if r["state"] in INACTIVE]
    confidence = "low" if flagged else "medium"
    dims = []
    for dim in DIMS:
        affected = [r for r in rows if dim in r["deductions"]]
        why = ("See deductions for Q" + ", Q".join(str(r["number"]) for r in affected) + "."
               if affected else "No corroborated deduction. Check any unresolved items before approval.")
        dims.append(dict(id=dim, max=20, score=round(mean(r["scores"][dim] for r in rows), 1),
                         confidence=confidence, rationale=why,
                         evidence_refs=[ref for r in (affected or rows) for ref in r["evidence_refs"]]))
    summary = (f"{count} questions reviewed. {len(inactive)} source blocks are inactive or blocked. "
               f"{len(flagged)} questions need evidence checks.")
    if any(r["state"] == "string_literal" for r in rows):
        summary += " Some answers are inside multiline strings and cannot run as submitted."
    note = dict(rating="cannot_determine", note="See the per-question review. No execution was verified.")
    exp = dict(experiment_id=eid, title="Python exercises", mapping_confidence=confidence,
               completion="partial" if any(r["deductions"] for r in rows) else
                          "cannot_determine" if flagged else "complete",
               requirements=requirements, code_locations=[l for l in locations if l["source"]=="code_file"],
               report_locations=[dict(source="report", page=p) for p in sorted({p for r in rows for p in r["pages"]})],
               implementation=note, understanding=note, observations=note,
               results=dict(source="reported_only" if any(r["cases"] for r in rows) else "none",
                            note="Sample rows reflect automatic transcription, not verified runs."),
               feedback=summary, marks=dict(dimensions=dims, max_total=100), course_outcomes=[])
    flags = []
    if inactive:
        flags.append("Inactive or blocked source: Q" + ", Q".join(inactive))
    if flagged:
        flags.append("Verify before approval: Q" + ", Q".join(flagged))
    faculty = dict(experiments=[exp], question_reviews=rows, unmapped=[], evidence=evidence,
                   inconsistencies=inconsistencies, recurring_issues=[], attention_flags=flags,
                   overall_strengths=[f"Written sections were located for {sum(bool(r['pages']) for r in rows)} questions.",
                                      f"The record contains {sum(len(r['cases']) for r in rows)} transcribed test rows."],
                   viva_questions=vivas[:5], concepts_understood=[], concepts_needing_practice=[],
                   limitations=["Each dimension averages equally weighted questions. Unresolved claims carry no automatic deduction.",
                                "Both readings use the same model. Confirm OCR and code behavior manually."])
    if calibrated:
        faculty["limitations"].insert(0, "V3 delivery rubric. A written but inactive solution receives 13 of 40 source points. The other 60 points are assessed separately.")
        if flagged:
            flags.insert(0, "Provisional upper estimate. Resolve pending evidence before assigning a grade.")
    steps = ["Compare each recorded test case with the corresponding program."]
    if inconsistencies:
        steps.insert(0, "Make the input steps in your written record match your submitted code.")
    if inactive:
        steps.insert(0, "Make the inactive blocks executable and demonstrate them individually.")
    student = dict(overall_summary=summary, did_well=faculty["overall_strengths"], improve=steps,
                   next_steps=steps, concepts_to_revise=[], provisional_marks={"experiments":[]})
    result = dict(schema_version="1.0", status="provisional", inputs_summary={},
                  faculty_view=faculty, student_view=student)
    errors = reconcile(result, report, {}, code, args.student, args.lab, args.ids)
    if errors:
        from analyser import validation_rule, diagnostics
        diagnostics.error("stage=scoring validation=%s", validation_rule(errors))
        raise ValueError("Question report validation failed")
    return result


def build_partial_report(args, plan, items, report, code, *, mapping_info=None, failures=None):
    """Assemble a schema-valid partial draft when some questions need manual review.

    Never fabricates marks for ungraded or failed questions. Averages strictly
    over questions that were cleanly reviewed, marks completion='cannot_determine'
    and confidence='low', and lists every unresolved question in unmapped and
    attention_flags.
    """
    reviewed_items = [item for item in items if item.get("status", "reviewed") == "reviewed"]
    pending_items = [item for item in items if item.get("status", "reviewed") != "reviewed"]
    if not reviewed_items:
        from calibration import NeedsModeration
        raise NeedsModeration("No questions could be graded; manual review required for all questions.")

    calibrated = getattr(args, "calibrated", False)
    rows = []
    if calibrated:
        from calibration import NeedsModeration, calibrate
        kept_reviewed = []
        for item in reviewed_items:
            row = grade(item, plan)
            block = item.get("code")
            try:
                if (not block or block["state"] in {"uncertain", "syntax_error"}
                        or not item.get("record") or item.get("uncertain")):
                    raise NeedsModeration(f'Q{item["number"]} requires manual source or scan mapping.')
                calibrate(row, item, plan, intended_tree(block))
                rows.append(row)
                kept_reviewed.append(item)
            except NeedsModeration as exc:
                # Never mix V2 and V3 scores in the same report: move failing item to manual review.
                item = dict(item, status="manual_review", failure_reason=str(exc), uncertain=True)
                pending_items.append(item)
        # An average over fewer questions says little about the work.
        if len(rows) < max(2, len(items) // 2):
            raise NeedsModeration(f"Only {len(rows)} of {len(items)} questions could be marked automatically. Review manually.")
        reviewed_items = kept_reviewed
        items = sorted(reviewed_items + pending_items, key=lambda x: x["number"])
    else:
        rows = [grade(item, plan) for item in reviewed_items]

    eid = args.ids[0]
    evidence, requirements, vivas, inconsistencies, unmapped_entries = [], [], [], [], []
    code_locations = []
    report_pages = set()
    rows_by_num = {r["number"]: r for r in rows}

    for item in items:
        n = item["number"]
        if n in rows_by_num:
            r = rows_by_num[n]
            refs = []
            def cite(loc, fact):
                key = f"E{len(evidence) + 1}"
                refs.append(key)
                if loc["source"] == "code_file":
                    code_locations.append(loc)
                elif loc["source"] == "report":
                    report_pages.add(loc["page"])
                evidence.append(dict(
                    id=key, location=loc, finding=f"Q{n}: {fact}",
                    basis="verified", experiment_id=eid, dimensions=list(DIMS),
                ))
            if r["file"]:
                cite(dict(source="code_file", file=r["file"], line_start=r["start"], line_end=r["end"]),
                     "Source classification: " + r["state"].replace("_", " ") + ".")
            for page in r["pages"]:
                cite(dict(source="report", page=page), "Mapped observation page (automatic transcription).")
            r["evidence_refs"] = refs
            if "D4" in r["deductions"]:
                inconsistencies.append(dict(
                    id=f"I{len(inconsistencies) + 1}", type="report_vs_code",
                    description=f'Q{n}: {r["deductions"]["D4"]}', severity="moderate",
                    locations=[e["location"] for e in evidence if e["id"] in refs],
                ))
            status = "partly_met" if r["deductions"] else "cannot_determine" if r["review"] else "met"
            if calibrated and r["scores"]["D1"] == 0:
                status = "not_met"
            requirements.append(dict(
                requirement=f'Q{n}. {r["task"]}', status=status, mandatory=True, evidence_refs=refs
            ))
            vivas.append(dict(question=r["viva"], checks=r["answer"], experiment_id=eid, related_refs=refs))
        else:
            reason = item.get("failure_reason") or f"Q{n} requires manual review."
            block = item.get("code")
            if block and block.get("file"):
                loc = dict(source="code_file", file=block["file"],
                           line_start=block["start"], line_end=block["end"])
            elif item.get("pages"):
                loc = dict(source="report", page=item["pages"][0])
            else:
                loc = dict(source="report", page=1)
            unmapped_entries.append(dict(location=loc, description=reason))
            requirements.append(dict(
                requirement=f'Q{n}. {item["task"]}', status="cannot_determine",
                mandatory=True, evidence_refs=[],
            ))

    if len(vivas) < 3:
        vivas.append(dict(
            question="How would you check a reported test result?",
            checks="Repeat the test with the recorded input and compare the actual output.",
            experiment_id=eid, related_refs=[],
        ))

    pending_nums = [str(item["number"]) for item in sorted(pending_items, key=lambda x: x["number"])]
    graded_nums = [str(r["number"]) for r in rows]
    inactive = [str(r["number"]) for r in rows if r["state"] in INACTIVE]
    flagged = [str(r["number"]) for r in rows if r["review"]]
    dims = []
    for dim in DIMS:
        affected = [r for r in rows if dim in r["deductions"]]
        why = (f"Graded {len(rows)} of {len(items)} questions. "
               + ("Deductions: Q" + ", Q".join(str(r["number"]) for r in affected) + "."
                  if affected else "No corroborated deduction on graded questions."))
        dims.append(dict(
            id=dim, max=20, score=round(mean(r["scores"][dim] for r in rows), 1),
            confidence="low", rationale=why,
            evidence_refs=[ref for r in (affected or rows) for ref in r["evidence_refs"]],
        ))

    summary = (
        f"Partial review: {len(rows)} of {len(items)} questions graded. "
        f"{len(pending_items)} questions need manual review. "
        f"{len(inactive)} graded blocks are inactive or blocked."
    )
    flags = []
    if pending_nums:
        flags.append(f"Partial grading: Q{', Q'.join(pending_nums)} require manual review before assigning a grade.")
    flags.append("Provisional average covers graded questions only (Q" + ", Q".join(graded_nums) + ").")
    if mapping_info and mapping_info.get("confidence") != "high":
        flags.append(f"Source mapping confidence: {mapping_info['confidence']}.")
    if inactive:
        flags.append("Inactive or blocked source: Q" + ", Q".join(inactive))
    if flagged:
        flags.append("Verify before approval: Q" + ", Q".join(flagged))

    note = dict(rating="cannot_determine", note="Partial question-level review. No execution was verified.")
    exp = dict(
        experiment_id=eid, title="Python exercises (partial review)", mapping_confidence="low",
        completion="cannot_determine", requirements=requirements,
        code_locations=code_locations,
        report_locations=[dict(source="report", page=p) for p in sorted(report_pages)],
        implementation=note, understanding=note, observations=note,
        results=dict(source="reported_only" if any(r["cases"] for r in rows) else "none",
                     note="Sample rows reflect automatic transcription, not verified runs."),
        feedback=summary, marks=dict(dimensions=dims, max_total=100), course_outcomes=[],
    )
    faculty = dict(
        experiments=[exp], question_reviews=rows, unmapped=unmapped_entries, evidence=evidence,
        inconsistencies=inconsistencies, recurring_issues=[], attention_flags=flags,
        overall_strengths=[
            f"Graded {len(rows)} of {len(items)} questions individually.",
            f"Preserved {sum(len(r['cases']) for r in rows)} transcribed test rows on graded questions.",
        ],
        viva_questions=vivas[:5], concepts_understood=[], concepts_needing_practice=[],
        limitations=[
            "Partial fallback draft. Ungraded questions are excluded from the average and listed under unmapped.",
            "Do not publish marks until every flagged question is reviewed manually.",
            "Both readings use the same model. Confirm OCR and code behavior manually.",
        ],
    )
    steps = ["Wait for faculty review of any ungraded questions.",
             "Compare each recorded test case with your submitted program."]
    if inactive:
        steps.insert(0, "Make inactive code blocks executable and test each one.")
    student = dict(
        overall_summary=summary,
        did_well=faculty["overall_strengths"],
        improve=steps, next_steps=steps,
        concepts_to_revise=[], provisional_marks={"experiments": []},
    )
    result = dict(
        schema_version="1.0", status="provisional", inputs_summary={},
        faculty_view=faculty, student_view=student,
    )
    errors = reconcile(result, report, {}, code, args.student, args.lab, args.ids)
    if errors:
        from analyser import validation_rule, diagnostics
        diagnostics.error("stage=partial_scoring validation=%s", validation_rule(errors))
        raise ValueError("Partial report validation failed")
    return result
