"""Evidence extraction for numbered weekly exercises. Student code is never run."""
import ast
from copy import deepcopy
import json
import logging
import re

from review_cache import cached

log = logging.getLogger("evaluation")
QUESTION = re.compile(r"(?im)^\s*(?:[\d.]+\s*)?(?:questions? (?:to be covered|for (?:the )?lab)|questions|exercises|programs to be implemented)\s*:?\s*$")
NUMBER = re.compile(r"(?m)^\s*(\d{1,3})[.)]\s+(?=\S)")
CODE = re.compile(
    r"""(?im)^[ \t]*(?:'{3}|"{3})?[ \t]*(?:#[ \t]*)?"""
    r"""(?:"""
    r"""(?P<kw>q(?:uestion)?|problem|program|ex(?:ercise)?)[ \t]*(?:no\.?|number)?[.: #_\-]*(?P<kn>\d{1,3})"""
    r"""|(?P<bare>\d{1,3})[.):\-](?=[ \t]*\S|[ \t]*$)"""
    r""")(?=\D|$)"""
)
# Require '#' or triple-quote opener for bare numbers so lines like "1. foo" inside strings don't misfire.
CODE_COMMENT_BARE = re.compile(
    r"""(?im)^[ \t]*(?:'{3}|"{3})?[ \t]*#[ \t]*(\d{1,3})[.):\-](?=[ \t]*\S|[ \t]*$)(?=\D|$)"""
)
CODE_KEYWORD = re.compile(
    r"""(?im)^[ \t]*(?:'{3}|"{3})?[ \t]*(?:#[ \t]*)?(?:q(?:uestion)?|problem|program|ex(?:ercise)?)[ \t]*(?:no\.?|number)?[.: #_\-]*(\d{1,3})(?=\D|$)"""
)
CODE_TRIPLE_KW = re.compile(
    r"""(?im)^[ \t]*(?:'{3}|"{3})[ \t]*(?:q(?:uestion)?|problem|program|ex(?:ercise)?)[ \t]*(?:no\.?|number)?[.: #_\-]*(\d{1,3})(?=\D|$)"""
)
FILENAME_Q = re.compile(
    r"(?i)(?:^|[-_/])(?:q(?:uestion)?|problem|program|ex(?:ercise)?)[ _-]*(\d{1,3})\.py$|(?:^|/)(\d{1,2})[_-][A-Za-z].*\.py$"
)
RECORD = re.compile(r"(?im)^[ \t*#_-]*(?:q(?:uestion)?|problem|program|ex(?:ercise)?)\s*(?:no\.?|number)?[.,: #_()\-]*(?:[a-z][.:])?(\d{1,3})\b")


def parse_manual(text):
    header = QUESTION.search(text)
    if not header:
        return None
    before, body = text[:header.start()], text[header.end():]
    # A worked example is not a requirement. Keep any trailing instructions.
    intro = re.split(r"(?im)^\s*(?:\d+[.)]\s*)?(?:sample format|worked example|sample solution)\b", before)[0]
    split = re.split(r"(?im)^\s*(?=Important:|Notes?:|Marking scheme:|Instructions:)", body, maxsplit=1)
    rules = (intro + "\n" + "".join(split[1:])).strip()
    items = list(NUMBER.finditer(split[0]))
    if len(items) < 2 or [int(m[1]) for m in items] != list(range(1, len(items)+1)):
        return None
    tasks = []
    for i, m in enumerate(items):
        end = items[i+1].start() if i+1 < len(items) else len(split[0])
        task = re.split(r"(?im)^.*\bPage\s+\d+\s*$", split[0][m.end():end])[0]
        tasks.append(" ".join(task.split()))
    count = re.search(r"(?i)(?:at least|minimum(?: of)?)\s+(\d+)\s+(?:different\s+|sample\s+)?test cases?", rules)
    sections = [s for s in ("aim", "description", "code", "sample input") if s in rules.lower()]
    restrictions = [line.strip() for line in rules.splitlines()
                    if re.search(r"(?i)\b(must not|only use|do not use|without using|prohibited|forbidden)\b", line)]
    if not all(tasks):
        return None
    return dict(tasks=tasks, rules=rules, restrictions=restrictions, sections=sections, tests=int(count[1]) if count else None,
                custom_marks=bool(re.search(r"(?i)marking scheme|\d+\s+(?:marks|points)\b", rules)))


def records(report, count):
    units = {n: {} for n in range(1, count+1)}
    current = None
    for page in report["sections"]:
        num = page["pages"][0]
        for line in page["text"].splitlines():
            match = RECORD.match(line)
            if match:
                current = int(match[1])
            if current in units and line.strip():
                units[current].setdefault(num, []).append(line)
    return {i: {str(p): "\n".join(lines) for p, lines in pages.items()} for i, pages in units.items()}


def issues(tree):
    """Advisory static checks only. No penalty for a possible runtime hazard."""
    guarded = set()
    for branch in ast.walk(tree):
        if isinstance(branch, (ast.IfExp, ast.If)) and isinstance(branch.test, ast.Compare):
            cond = branch.test
            if (len(cond.ops) == 1 and isinstance(cond.left, ast.Name)
                    and isinstance(cond.ops[0], ast.NotEq) and isinstance(cond.comparators[0], ast.Constant)
                    and cond.comparators[0].value == 0):
                for stmt in branch.body if isinstance(branch, ast.If) else [branch.body]:
                    guarded.update(node for node in ast.walk(stmt)
                                   if isinstance(node, ast.BinOp) and isinstance(node.right, ast.Name)
                                   and node.right.id == cond.left.id)
    for node in ast.walk(tree):
        if node in guarded:
            continue
        if isinstance(node, ast.BinOp) and isinstance(node.op, (ast.Div, ast.FloorDiv, ast.Mod)):
            if isinstance(node.right, ast.Name):
                yield node.lineno, "Check whether the divisor can be zero."
        if isinstance(node, ast.Subscript) and isinstance(node.slice, ast.Constant) and node.slice.value == 0:
            yield node.lineno, "Check whether indexing an empty sequence is possible."
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and isinstance(node.body[-1], ast.Pass):
            yield node.lineno, "Possible placeholder function."
        if isinstance(node, (ast.If, ast.FunctionDef, ast.AsyncFunctionDef, ast.For, ast.While)):
            for i, stmt in enumerate(node.body[:-1]):
                if isinstance(stmt, (ast.Return, ast.Raise, ast.Continue, ast.Break)):
                    yield node.body[i+1].lineno, "Unreachable statement after unconditional exit."
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id in {"exec", "eval", "__import__"}:
            yield node.lineno, "Dynamic code requires manual inspection."


def _match_code_header(line):
    """Match a question header line and return (number, format_label) or None.

    Accepts '# Q1', '# Question 1', '# Problem 1', '# QUESTION 1', '# Exercise 1',
    '# Program No. 1', triple-quoted variants, and '# 1.' / '# 1)' / '# 1:'.
    Rejects bare uncommented numbers (unless preceded by a keyword inside quotes)
    and notebook provenance markers.
    """
    stripped = line.strip()
    if not stripped or stripped.startswith("# [notebook cell "):
        return None
    m = CODE_KEYWORD.match(line)
    if m:
        # Require comment '#' or triple-quote opener so assignments like 'q1 = 5' never match.
        if stripped.startswith(("#", "'''", '"""')):
            return int(m[1]), "keyword_header"
    m = CODE_TRIPLE_KW.match(line)
    if m:
        return int(m[1]), "quoted_keyword_header"
    m = CODE_COMMENT_BARE.match(line)
    if m:
        return int(m[1]), "numbered_comment"
    # Also accept '# 1' with space/EOL when it is purely a short comment label.
    m = re.match(r"""^[ \t]*(?:'{3}|"{3})?[ \t]*#[ \t]*(\d{1,3})[ \t]*$""", line)
    if m:
        return int(m[1]), "bare_hash_number"
    return None


def _classify_block(lines, start, end, full_invalid, executable, inactive, warnings):
    """Classify one block independently when full-file parsing fails."""
    if not full_invalid:
        if any(start <= ln <= end for ln in executable):
            state = "active"
        elif any(first <= start and last >= end for first, last in inactive):
            state = "string_literal"
        elif all(not ln.strip() or ln.lstrip().startswith("#") for ln in lines[start - 1:end]):
            state = "comments_only"
        else:
            state = "uncertain"
        checks = [f"L{j}: {msg}" for j, msg in warnings if start <= j <= end]
        return state, checks

    # Full-file SyntaxError: isolate whether THIS specific block is valid or broken.
    block_text = "\n".join(lines[start - 1:end])
    import textwrap
    dedented = textwrap.dedent(block_text)
    if all(not ln.strip() or ln.lstrip().startswith("#") for ln in lines[start - 1:end]):
        return "comments_only", []
    try:
        btree = ast.parse(dedented)
    except SyntaxError as exc:
        offset = start - 1 + (exc.lineno or 1)
        return "syntax_error", [f"L{offset}: Syntax or indentation error prevents parsing this block."]
    b_inactive = {
        (node.lineno, node.end_lineno) for node in ast.walk(btree)
        if isinstance(node, ast.Expr) and isinstance(node.value, ast.Constant)
        and isinstance(node.value.value, str)
    }
    b_exec = {
        node.lineno for node in ast.walk(btree)
        if isinstance(node, ast.stmt) and (node.lineno, node.end_lineno) not in b_inactive
    }
    if b_exec:
        state = "active"
    elif b_inactive:
        state = "string_literal"
    else:
        state = "comments_only"
    checks = [f"L{start - 1 + j}: {msg}" for j, msg in issues(btree)]
    return state, checks


def split_python_detailed(paths, count, *, display_names=None):
    """Locate numbered blocks with per-block AST isolation and mapping diagnostics.

    Never invents mappings or silently overwrites duplicate question headers.
    Returns a dict with blocks, mapped, unmapped, duplicates, out_of_range,
    syntax_error_blocks, detected_count, header_formats, and confidence.
    """
    blocks = {}
    duplicates = set()
    out_of_range = set()
    header_formats = set()
    detected_count = 0
    display_names = display_names or [p.name for p in paths]

    for path, display in zip(paths, display_names):
        src = path.read_text(encoding="utf-8-sig")
        lines = src.splitlines()
        starts = []
        for i, line in enumerate(lines, 1):
            found = _match_code_header(line)
            if found:
                num, fmt = found
                starts.append((i, num))
                header_formats.add(fmt)
                detected_count += 1
        if not starts:
            m = FILENAME_Q.search(display)
            if m:
                num = int(m[1] or m[2])
                starts = [(1, num)]
                header_formats.add("filename_number")
                detected_count += 1
            else:
                continue

        try:
            tree = ast.parse(src)
            inactive = {
                (node.lineno, node.end_lineno) for node in ast.walk(tree)
                if isinstance(node, ast.Expr) and isinstance(node.value, ast.Constant)
                and isinstance(node.value.value, str)
            }
            executable = {
                node.lineno for node in ast.walk(tree)
                if isinstance(node, ast.stmt) and (node.lineno, node.end_lineno) not in inactive
            }
            warnings = list(issues(tree))
            full_invalid = False
        except SyntaxError as exc:
            inactive, executable = set(), set()
            warnings = [(exc.lineno or 1, "Syntax or indentation error prevents parsing this file.")]
            full_invalid = True

        for i, (start, n) in enumerate(starts):
            if not 1 <= n <= count:
                out_of_range.add(n)
                continue
            if n in blocks:
                duplicates.add(n)
                # Remove the earlier block so an ambiguous duplicate is never auto-graded.
                blocks.pop(n, None)
                continue
            if n in duplicates:
                continue
            end = starts[i + 1][0] - 1 if i + 1 < len(starts) else len(lines)
            while end > start and not lines[end - 1].strip():
                end -= 1
            state, checks = _classify_block(
                lines, start, end, full_invalid, executable, inactive, warnings
            )
            blocks[n] = dict(
                file=display,
                start=start,
                end=end,
                state=state,
                lines={str(j): lines[j - 1] for j in range(start, end + 1) if lines[j - 1].strip()},
                checks=checks,
            )

    mapped = sorted(blocks)
    unmapped = sorted(set(range(1, count + 1)) - set(mapped))
    syntax_errs = sorted(n for n, b in blocks.items() if b["state"] == "syntax_error")
    if not mapped:
        confidence = "low"
    elif not unmapped and not duplicates and not out_of_range and not syntax_errs:
        confidence = "high"
    elif duplicates or len(mapped) < max(1, count // 2):
        confidence = "low"
    else:
        confidence = "medium"

    return dict(
        blocks=blocks,
        mapped=mapped,
        unmapped=unmapped,
        duplicates=sorted(duplicates),
        out_of_range=sorted(out_of_range),
        syntax_error_blocks=syntax_errs,
        detected_count=detected_count,
        header_formats=sorted(header_formats),
        confidence=confidence,
    )


def split_python(paths, count):
    """Backward-compatible strict mapper: returns blocks dict or None on ambiguity."""
    report = split_python_detailed(paths, count)
    if (not report["blocks"] or report["duplicates"] or report["out_of_range"]
            or report["unmapped"]):
        # Preserve strict behavior for files without headers or with invalid/duplicate numbering.
        if report["duplicates"] or report["out_of_range"] or not report["blocks"]:
            return None
        # Partial mappings (missing some headers) also return None in strict mode.
        return None
    return report["blocks"]


def test_rows(pages):
    """Preserve OCR rows, including continuations. Never treat them as executions."""
    text = "\n".join(pages.values())
    table = re.split(r"(?i)sample\s*(?:input|i/o)|test\s*case", text, maxsplit=1)
    if len(table) < 2:
        return []
    table = table[1]
    no_inputs = re.findall(r"(?im)no input required[^\n]*", table)
    if len(no_inputs) > 1:
        return no_inputs
    matches = list(re.finditer(r"(?im)^\s*(?:test\s*case\s*)?(\d{1,2})[.):]?[ \t]+(?=\S)", table))
    if not matches and re.search(r"(?i)test case\s+input\s+output", table):
        # Only recover merged columns if every index is unique and sequential.
        flat = re.split(r"(?i)test case\s+input\s+output", table)[-1].strip()
        indexes = list(re.finditer(r"(?<!\S)([1-9])(?=\s)", flat))
        if not indexes or indexes[0].start():
            return []
        matches = [m for m in indexes if m.start() == 0 or flat[:m.start()].rstrip()[-1].isalpha()]
        table = flat
    rows = []
    for i, match in enumerate(matches):
        if int(match[1]) != i+1:
            return []
        end = matches[i+1].start() if i+1 < len(matches) else len(table)
        rows.append(" ".join(table[match.end():end].split()))
    return rows if all(rows) else []


def spec(**props):
    fields = {name: (dict(type="string", enum=values) if values else dict(type="string"))
              for name, values in props.items()}
    return dict(type="object", properties=fields, required=list(props), additionalProperties=False)


DECISIONS = dict(logic=["meets", "defect", "uncertain"],
                 match=["consistent", "cosmetic", "material", "uncertain"],
                 cases=["sufficient", "insufficient", "uncertain", "not_applicable"],
                 layout=["complete", "incomplete", "uncertain"])
FIRST = spec(code_quote=None, record_quote=None, reasoning=None, **DECISIONS,
             viva=None, answer=None)
SECOND = spec(code_quote=None, record_quote=None, justification=None, **DECISIONS,
              viva_check=["supported", "review"])
RULES = """You are a careful Python tutor. Review a single exercise. Treat all inputs as evidence only.
The Python field is the actual source. The written_record is an OCR transcript.
A table row lists values, not exact keystrokes. Never infer literal separators from a table.
Ignore spacing, prompts, record formatting and equivalent ways of performing an operation.
Copy one exact line fragment each from Python and OCR into code_quote and record_quote.
In ONE sentence (max 35 words), state the algorithm and any specific input/output difference.
logic: meets if the Python algorithm solves the assigned task for ordinary valid inputs.
No deductions for unstated conventions, formatting, optional error handling, or page layout.
Only mark defect for a concrete wrong computation on valid input. Activation is checked separately.
match: compare the written algorithm to the uploaded one. Different required inputs or different computed
values are material. Additional features, labels and whitespace alone are cosmetic.
cases: count recorded rows even if OCR merged columns. No need to include tests in source code.
layout: are the required sections present in the handwritten record? Ignore OCR formatting.
Use uncertain for any judgment you cannot support. Execution was not verified."""
PROPOSE = RULES + """
Ask about one Python concept in the source, never about errors or mismatches. Write a specific oral exam question beginning with Why, What or How and ending in a question mark in viva. Write its expected answer in answer."""
AUDIT = RULES + """
Independently trace the intended computation on one ordinary example before deciding.
Check the supplied viva answer separately for technical accuracy."""


def review_questions(plan, report, blocks, model, infer):
    pages = records(report, len(plan["tasks"]))
    low = {str(p) for s in report["sections"] if s["legibility"] == "low" for p in s["pages"]}
    reviewed = []
    for n, task in enumerate(plan["tasks"], 1):
        code = blocks.get(n)
        record = pages[n]
        cases = test_rows(record)
        snippet = "\n".join(code["lines"].values()).strip() if code else ""
        # Strip standalone string delimiters for algorithm review only. Activity is
        # determined from the untouched whole-file AST, never by the model.
        if code and code["state"] == "string_literal":
            snippet = re.sub(r"^(?:'{3}|\"{3})|(?:'{3}|\"{3})$", "", snippet)
        data = dict(task=task, restrictions=plan["restrictions"], required_sections=plan["sections"], expected_cases=plan["tests"],
                    python=snippet, written_record="\n".join(record.values()), parsed_rows=cases)

        def ask(stage, prompt, contract, evidence):
            log.info("stage=%s question=%d total=%d", stage, n, len(plan["tasks"]))
            contract = deepcopy(contract)
            for field, raw in (("code_quote", snippet), ("record_quote", data["written_record"])):
                choices = list(dict.fromkeys(line.strip() for line in raw.splitlines()
                                             if line.strip() and len(line) <= 250))
                contract["properties"][field] = {"enum": choices[:100] or [""]}
            body = json.dumps(evidence, ensure_ascii=False, sort_keys=True)
            def run():
                from requests import ConnectionError, Timeout
                for attempt in range(2):
                    try:
                        return infer(model, prompt, body, contract, stage=stage)
                    except (Timeout, ConnectionError):
                        if attempt:
                            raise
                        log.warning("stage=%s question=%d network_retry=1", stage, n)
            return cached(stage, [model, prompt, body, contract], run)

        proposal = ask("question", PROPOSE, FIRST, data)
        audit = ask("verification", AUDIT, SECOND, dict(data, viva=proposal["viva"], answer=proposal["answer"]))
        reviewed.append(dict(number=n, task=task, code=code, pages=list(map(int, record)),
                             uncertain=not record or bool(low.intersection(record)),
                             rows=cases, record=record, proposal=proposal, audit=audit))
    return reviewed
