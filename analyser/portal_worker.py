"""Private, non-publishing evaluation of one administrator's v2 export."""
import argparse
from contextlib import redirect_stdout
import json
import os
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace

from requests import RequestException

from analyser import KIT, evaluate, scan, schema
from kit.validate_output import check
from portal_import import prepare_export
from reader import MODEL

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


def assess(row, item, folder, manual):
    if row["status"] == "not_submitted":
        return "SKIPPED", "No submission.", None
    if row["status"] != "ready":
        return "SKIPPED", "Check incomplete or unsupported files. One PDF and source code are required.", None
    if manual is None:
        return "SKIPPED", "Supply manual text. No unambiguous text-based lab manual was available.", None
    try:
        # Bound disk use to one student's rendered pages at a time.
        with tempfile.TemporaryDirectory(dir=folder) as scratch:
            out = Path(scratch)
            report = scan([folder / row["pdf"]], out)
            if (not report["sections"] or len(report["sections"]) != report["page_count"]
                    or any(not s["text"].strip() or s["legibility"] == "low"
                           or "[illegible]" in s["text"].lower() or "[?" in s["text"]
                           for s in report["sections"])):
                return "SKIPPED", "Record contains unreadable or uncertain text. Review the original.", None
            evaluate(SimpleNamespace(
                manual=manual, transcript=out / "transcript.json",
                code=[folder / path for path in row["code"]], out=out, student=row["student_id"],
                lab=item["profile"], ids=item["experimentIds"], weekly=True, model=MODEL))
            result = json.loads((out / "evaluation.json").read_text())
            result["faculty_view"]["attention_flags"].insert(0, WARNING)
            if (check(result, schema("output"), item["experimentIds"])
                    or result["student"]["id"] != row["student_id"]
                    or result["inputs_summary"]["lab_profile"] != item["profile"]
                    or result["inputs_summary"]["execution_verified"]):
                raise ValueError("Invalid report")
            return "DRAFT", WARNING, result
    except RequestException:
        return "FAILED", "Local model unavailable. Check Ollama and qwen3.5:9b.", None
    except Exception:
        # Never return model text, paths, or tracebacks in job messages.
        return "FAILED", "Could not read the submission or validate its evaluation. Review manually.", None


def run(job):
    selected = settings(job)
    results = []
    with tempfile.TemporaryDirectory(dir=job) as scratch, open(os.devnull, "w") as sink, redirect_stdout(sink):
        inbox = Path(scratch) / "inbox"
        batches = prepare_export(job / "input.zip", inbox)
        if set(selected) != {b["work_id"] for b in batches}:
            raise ValueError("Assignment selection differs from the export")
        for batch in batches:
            work = batch["work_id"]
            item = selected[work]
            folder = inbox / batch["folder"]
            manual = manual_for(folder, item, batch)
            for row in json.loads((folder / "manifest.json").read_text())["students"]:
                status, message, draft = assess(row, item, folder, manual)
                meta = row["portal"]
                results.append(dict(workId=work, studentId=row["student_id"], handinId=meta["handin_id"],
                                    revision=meta["revision"], status=status, message=message, evaluation=draft))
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
    try:
        run(parser.parse_args().job.resolve())
    except Exception:
        sys.exit("Unable to process the selected export. Check the configuration, dependencies and input ZIP.")
