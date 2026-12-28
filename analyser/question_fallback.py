"""Bounded question-level fallback grading.

When a whole-submission prompt would exceed model context or fail validation,
each mapped question is evaluated independently with only its own manual task,
source block, report pages, and sample rows. Partial successes are preserved;
failed or unmapped questions stay flagged for manual review.
"""
from copy import deepcopy
import json
import logging

from question_review import AUDIT, FIRST, PROPOSE, RULES, SECOND, records, test_rows
from review_cache import cached

log = logging.getLogger("evaluation")
MAX_FALLBACK_BLOCK_CHARS = 8000
MAX_FALLBACK_RECORD_CHARS = 8000
MAX_FALLBACK_ROW_CHARS = 250


def _clip(text, limit):
    if len(text) <= limit:
        return text, False
    return text[:limit] + "\n...[truncated for bounded prompt]", True


def _choices(raw):
    return list(dict.fromkeys(
        line.strip() for line in raw.splitlines() if line.strip() and len(line) <= 250
    ))[:100] or [""]


def review_questions_resilient(plan, report, blocks, model, infer, *,
                               unmapped=None, ambiguous=None):
    """Run question-by-question review without discarding successful questions.

    Returns (items, failures) where every item in items has either valid
    proposal/audit decisions or explicit status='manual_review' with reason.
    Never invents code or report mappings for missing/ambiguous questions.
    """
    pages = records(report, len(plan["tasks"]))
    low = {str(p) for s in report["sections"] if s["legibility"] == "low" for p in s["pages"]}
    unmapped = set(unmapped or ())
    ambiguous = set(ambiguous or ())
    items = []
    failures = []

    for n, task in enumerate(plan["tasks"], 1):
        code = blocks.get(n)
        record = pages.get(n, {})
        cases = test_rows(record)
        base = dict(
            number=n,
            task=task,
            code=code,
            pages=sorted(map(int, record)) if record else [],
            uncertain=not record or bool(low.intersection(record)) or n in ambiguous,
            rows=cases,
            record=record,
            status="reviewed",
            failure_reason=None,
        )

        if n in ambiguous:
            reason = f"Q{n} has ambiguous or duplicate source headers. Manual review required."
            base.update(status="manual_review", failure_reason=reason, uncertain=True)
            failures.append(dict(question=n, reason="ambiguous_mapping"))
            items.append(base)
            continue

        if not code or n in unmapped:
            reason = f"Q{n} is missing a reliable source code mapping. Manual review required."
            base.update(status="manual_review", failure_reason=reason, uncertain=True)
            failures.append(dict(question=n, reason="unmapped_source"))
            items.append(base)
            continue

        if not record:
            reason = f"Q{n} is missing mapped handwritten report pages. Manual review required."
            base.update(status="manual_review", failure_reason=reason, uncertain=True)
            failures.append(dict(question=n, reason="unmapped_report"))
            items.append(base)
            continue

        snippet = "\n".join(code["lines"].values()).strip()
        written_raw = "\n".join(record.values())
        snippet_clipped, code_cut = _clip(snippet, MAX_FALLBACK_BLOCK_CHARS)
        written_clipped, rec_cut = _clip(written_raw, MAX_FALLBACK_RECORD_CHARS)
        if code_cut or rec_cut:
            base["uncertain"] = True

        data = dict(
            task=task,
            restrictions=plan["restrictions"],
            required_sections=plan["sections"],
            expected_cases=plan["tests"],
            python=snippet_clipped,
            written_record=written_clipped,
            parsed_rows=[row[:MAX_FALLBACK_ROW_CHARS] for row in cases[:20]],
        )

        def ask(stage, prompt, spec, evidence):
            log.info("stage=%s question=%d total=%d mode=fallback", stage, n, len(plan["tasks"]))
            contract = deepcopy(spec)
            for field, raw in (("code_quote", snippet_clipped), ("record_quote", written_clipped)):
                contract["properties"][field] = {"enum": _choices(raw)}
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

        try:
            proposal = ask("question", PROPOSE, FIRST, data)
            audit = ask("verification", AUDIT, SECOND,
                        dict(data, viva=proposal["viva"], answer=proposal["answer"]))
            base.update(proposal=proposal, audit=audit)
        except Exception as exc:
            kind = type(exc).__name__
            log.warning("stage=fallback question=%d failed=%s", n, kind)
            reason = f"Q{n} could not be automatically verified ({kind}). Manual review required."
            base.update(status="manual_review", failure_reason=reason, uncertain=True)
            failures.append(dict(question=n, reason=kind))
        items.append(base)

    return items, failures
