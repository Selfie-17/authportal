"""Private, non-publishing evaluation of one administrator's v2 export."""
import argparse
from contextlib import redirect_stdout
import json
import logging
import os
from pathlib import Path
import sys
import tempfile
import traceback
from types import SimpleNamespace

from requests import RequestException

from analyser import (EvaluationError, KIT, NO_HEADERS, diagnostics, evaluate, incomplete_mapping, partial_reports, scan,
                      schema)
from calibration import NeedsModeration, supports_v3
from kit.validate_output import check
from portal_import import prepare_export
from question_review import parse_manual, split_python_detailed
from reader import MODEL
from reports import publish
from review_cache import cached, directory, expire
from source_normalize import normalize_sources
import timeline
from transcript_store import TranscriptStore, default_root, readable

PROFILES = {d.name for d in (KIT / "prompts").iterdir() if d.is_dir()}
WARNING = "Automatic transcription is unreviewed. Check the original record and code before using these marks."


def settings(job):
    selected = {}
    for item in json.loads((job / "config.json").read_text())["assignments"]:
        work = item["workId"]
        ids = item["experimentIds"]
        if (type(work) is not int or work <= 0 or work in selected
                or item["profile"] not in PROFILES
                or not isinstance(ids, list) or not ids
                or not all(isinstance(i, str) and i.strip() for i in ids)
                or len(set(ids)) != len(ids)):
            raise ValueError("Invalid assignment settings")
        selected[work] = item
    return selected


def manual_for(folder, item, batch):
    text = (item.get("manual") or "").strip()
    if not text:
        candidate = folder / "manual-candidate.txt"
        if not candidate.is_file() or "Manual needs manual text extraction" in batch["notes"]:
            return None
        text = candidate.read_text().strip()
        # An image-only page in a PDF may otherwise silently disappear.
        if not text or any(not page.strip() for page in text.split("\f")):
            return None
        text += "\n\n" + (folder / "instructions.txt").read_text()
    manual = folder / "assigned-manual.txt"
    manual.write_text(text)
    return manual


def preflight_v3_mapping(row, item, folder, manual):
    """Reject unmappable or malformed V3 Python submissions before expensive OCR.

    Returns (status, message) to skip immediately, or None to continue to OCR
    and evaluation. Preserves partial mappings whenever enough questions are
    uniquely mapped for bounded fallback grading.
    """
    if len(item["experimentIds"]) != 1:
        return None
    manual_text = manual.read_text(encoding="utf-8").strip()
    plan = cached("manual", ["numbered-2", manual_text], lambda: parse_manual(manual_text))
    if not plan or plan["custom_marks"] or not supports_v3(plan):
        return None
    code_paths = [folder / path for path in row["code"]]
    with tempfile.TemporaryDirectory(dir=folder) as preflight_dir:
        norm = normalize_sources(code_paths, preflight_dir)
        if norm.issues:
            diagnostics.info(
                "eval_summary formats=%s extracted_files=%d mapping_confidence=low "
                "grading_mode=v3_preflight reason=malformed_or_unsafe_source final_status=SKIPPED",
                ",".join(norm.raw_formats), len(norm.units),
            )
            return "SKIPPED", norm.issues[0]
        if not norm.is_python_only:
            reason = "no_python_source" if not norm.units else "mixed_languages"
            diagnostics.info(
                "eval_summary formats=%s extracted_files=%d mapping_confidence=low "
                "grading_mode=v3_preflight reason=%s final_status=SKIPPED",
                ",".join(norm.raw_formats), len(norm.units), reason,
            )
            return "SKIPPED", ("This week needs Python code, but no Python file was submitted." if not norm.units
                               else "This week needs Python code only, but other source files were submitted too. Review manually.")
        if not norm.units:
            return None
        mapping = split_python_detailed(
            norm.paths, len(plan["tasks"]),
            display_names=[u.virtual_name for u in norm.units],
        )
        diagnostics.info(
            "stage=preflight formats=%s extracted_files=%d detected=%d mapped=%d "
            "unmapped=%d duplicates=%d syntax_errors=%d confidence=%s",
            ",".join(norm.raw_formats), len(norm.units), mapping["detected_count"],
            len(mapping["mapped"]), len(mapping["unmapped"]),
            len(mapping["duplicates"]), len(mapping["syntax_error_blocks"]),
            mapping["confidence"],
        )
        if not mapping["blocks"]:
            diagnostics.info(
                "eval_summary formats=%s extracted_files=%d detected_questions=%d "
                "mapped_questions=0 unmapped_questions=%d mapping_confidence=low "
                "grading_mode=v3_preflight reason=no_question_headers final_status=SKIPPED",
                ",".join(norm.raw_formats), len(norm.units),
                mapping["detected_count"], len(plan["tasks"]),
            )
            return "SKIPPED", NO_HEADERS
        if len(mapping["mapped"]) < max(2, len(plan["tasks"]) // 2):
            diagnostics.info(
                "eval_summary formats=%s extracted_files=%d detected_questions=%d "
                "mapped_questions=%d unmapped_questions=%d mapping_confidence=%s "
                "grading_mode=v3_preflight reason=insufficient_mapping final_status=SKIPPED",
                ",".join(norm.raw_formats), len(norm.units), mapping["detected_count"],
                len(mapping["mapped"]), len(mapping["unmapped"]), mapping["confidence"],
            )
            return (
                "SKIPPED",
                f"Only {len(mapping['mapped'])} of {len(plan['tasks'])} questions mapped cleanly. "
                "Check the numbered Python source mapping before grading.",
            )
        reason = None if partial_reports() else incomplete_mapping(mapping, len(plan["tasks"]))
        if reason:
            diagnostics.info(
                "eval_summary formats=%s extracted_files=%d mapped_questions=%d mapping_confidence=%s "
                "grading_mode=v3_preflight reason=partial_reports_off final_status=SKIPPED",
                ",".join(norm.raw_formats), len(norm.units), len(mapping["mapped"]), mapping["confidence"],
            )
            return "SKIPPED", reason
    return None


def crash_place(exc):
    """The last line of our own code in a traceback. Never its message, which can hold student text."""
    here = Path(__file__).resolve().parent
    for frame in reversed(traceback.extract_tb(exc.__traceback__)):
        path = Path(frame.filename)
        if path.parent == here:
            return f"{path.name}:{frame.lineno}"
    return "unknown"


def assess(row, item, folder, manual, store=None, extras=None):
    """Return (status, message, draft). extras receives the OCR text and the report page when they exist."""
    extras = {} if extras is None else extras
    if row["status"] == "not_submitted":
        return "SKIPPED", "No submission.", None
    if row["status"] != "ready":
        reasons = "; ".join(dict.fromkeys(row.get("issues") or ()))[:250]
        return "SKIPPED", ("Check incomplete or unsupported files. One PDF and source code are required."
                           + (f" {reasons}." if reasons else "")), None
    if manual is None:
        return "SKIPPED", "Supply manual text. No unambiguous text-based lab manual was available.", None
    stage = "preflight"
    try:
        skip = preflight_v3_mapping(row, item, folder, manual)
        if skip is not None:
            diagnostics.info("stage=moderation rubric=V3 preflight=skip")
            return skip[0], skip[1], None
        stage = "transcription"
        # Bound disk use to one student's rendered pages at a time.
        with tempfile.TemporaryDirectory(dir=folder) as scratch:
            out = Path(scratch)
            pdf = folder / row["pdf"]
            key = store.key(row, pdf) if store else None
            with timeline.current.during("ocr") as reading:
                report = store.load(key) if store else None
                if report is None:
                    report = scan([pdf], out)
                    if store:
                        store.save(key, report)
                else:
                    reading["result"] = "reused"
                    (out / "transcript.json").write_text(json.dumps(report), encoding="utf-8")
            extras["transcript"] = report
            diagnostics.info("stage=transcription pages=%d", report["page_count"])
            if not readable(report):
                return "SKIPPED", "Record contains unreadable or uncertain text. Review the original.", None
            stage = "evaluation"
            with timeline.current.during("evaluation"):
                evaluate(SimpleNamespace(
                    manual=manual, transcript=out / "transcript.json",
                    code=[folder / path for path in row["code"]], out=out, student=row["student_id"],
                    lab=item["profile"], ids=item["experimentIds"], weekly=True, auto_calibrate=True, model=MODEL))
            stage = "final validation"
            result = json.loads((out / "evaluation.json").read_text())
            flags = result["faculty_view"]["attention_flags"]
            if row.get("notes"):
                flags.insert(0, "Not evaluated, notes only: " + ", ".join(row["notes"][:10]) + ".")
            flags.insert(0, WARNING)
            if (check(result, schema("output"), item["experimentIds"])
                    or result["student"]["id"] != row["student_id"]
                    or result["inputs_summary"]["lab_profile"] != item["profile"]
                    or result["inputs_summary"]["execution_verified"]):
                raise ValueError("Invalid report")
            source = out / "report_code.txt"
            if source.is_file():
                # Written again so that the page shows the same warnings as the draft.
                publish(out, result, report, source.read_text(encoding="utf-8"))
                extras["reportHtml"] = (out / "faculty.html").read_text(encoding="utf-8")
            return "DRAFT", WARNING, result
    except NeedsModeration as exc:
        diagnostics.info("stage=moderation rubric=V3")
        return "SKIPPED", str(exc), None
    except EvaluationError as exc:
        diagnostics.error("stage=%s failure=%s", stage, exc)
        return "FAILED", str(exc), None
    except RequestException as exc:
        diagnostics.error("stage=%s failure=%s http=%s", stage, type(exc).__name__,
                          getattr(exc.response, "status_code", None))
        return "FAILED", "Local model unavailable. Check Ollama and qwen3.5:9b.", None
    except Exception as exc:
        diagnostics.error("stage=%s failure=%s at=%s", stage, type(exc).__name__, crash_place(exc))
        # Never return model text, paths, or tracebacks in job messages.
        return "FAILED", f"Failed during {stage}. Review manually.", None


def run(job, store=None):
    expire(directory())
    selected = settings(job)
    results = []
    times = timeline.current = timeline.Timeline(job)
    with tempfile.TemporaryDirectory(dir=job) as scratch, open(os.devnull, "w") as sink, redirect_stdout(sink):
        inbox = Path(scratch) / "inbox"
        with times.during("prepare"):
            batches = prepare_export(job / "input.zip", inbox)
        if set(selected) != {b["work_id"] for b in batches}:
            raise ValueError("Assignment selection differs from the export")
        for batch in batches:
            work = batch["work_id"]
            item = selected[work]
            folder = inbox / batch["folder"]
            manual = manual_for(folder, item, batch)
            for row in json.loads((folder / "manifest.json").read_text())["students"]:
                extras = {}
                with times.student(work, row["student_id"]):
                    status, message, draft = assess(row, item, folder, manual, store, extras)
                diagnostics.info("row=%d status=%s", len(results) + 1, status)
                meta = row["portal"]
                results.append(dict(workId=work, studentId=row["student_id"], handinId=meta["handin_id"],
                                    revision=meta["revision"], status=status, message=message, evaluation=draft, **extras))
                save_results(job, results)
        if not results:
            save_results(job, [])


def save_results(job, results):
    pending = job / "result.tmp"
    pending.write_text(json.dumps({"results": results}, allow_nan=False))
    pending.replace(job / "result.json")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", type=Path)
    os.umask(0o077)
    job = parser.parse_args().job.resolve()
    # Keep arbitrary library output, Poppler stderr and validation values private.
    diagnostics.addHandler(logging.FileHandler(job / "diagnostics.log"))
    diagnostics.setLevel(logging.INFO)
    try:
        run(job, TranscriptStore(default_root(), schema("report_transcription")))
    except Exception as exc:
        diagnostics.error("stage=worker failure=%s", type(exc).__name__)
        sys.exit("Unable to process the selected export. Check the configuration, dependencies and input ZIP.")
