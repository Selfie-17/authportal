"""Evaluate one student of a portal job with V3. Started by analyser/portal_agent.py.

V3 reads the record with the Gemini API in the portal, before this program starts. So config.json holds the text of every
page, and input.zip holds the manual and the code files but not the record PDF. This program marks like V2.2: the same
prompts, checks and reports, with the local model. It has no way to look at a page: there is no PDF, no OCR engine is
started, and TextOnly refuses every picture.
"""
import argparse
from contextlib import redirect_stdout
import json
import logging
import os
from pathlib import Path
import re
import signal
import sys
import tempfile
import time

import portal_run
from portal_run import BUSY, Week, log, timeline
from pipeline.batch_eval import Batch, dump
from pipeline.feedback import changed_words, small_change
from pipeline.ingest import digest, kit_folder, load_json, options, read, replace
from pipeline.llm import Ollama, gpu_guard
from pipeline.ocr import Halt, transcript

VERSION = "3"
KIT = "v2.2"  # V3 marks with the prompts of V2.2, unchanged
UNCLEAR = "[?]"
STATES = {"ok", "empty", "unread"}


class TextOnly(Ollama):
    """The local model without eyes. A picture is a fault of the program, never a second way to read a page."""

    def request(self, path, body=None):
        if any(m.get("images") for m in (body or {}).get("messages", ())):
            raise RuntimeError("This evaluator never sends a picture to the local model")
        return super().request(path, body)


class OneReading:
    """What a single reading can prove. A small sign can be misread, so faculty decides about it. Nothing is ever corrected."""

    def __init__(self, pages):
        self.pages = pages

    def of(self, m, pages):
        """True: the student wrote it like this. None: it can be a reading error."""
        rows = [r for p in dict.fromkeys([m["page"], *pages]) for r in self.pages.get(p, "").splitlines()]
        near = [r for r in rows if re.sub(r"\s", "", m["wrote"]) in re.sub(r"\s", "", r)]
        if UNCLEAR in m["wrote"] or any(UNCLEAR in r for r in near) or m.get("ocr_doubt") or small_change(m["wrote"], m["correct"]):
            return None
        return True

    def word(self, m, pages):
        """The same misspelt word at a second place is the student's own. Once can be a reading error."""
        text = "\n".join(self.pages.values()).lower()
        words = [w for old, _ in changed_words(m["wrote"], m["correct"]) for w in old.lower().split() if len(w) > 2]
        return True if words and all(len(re.findall(rf"(?<!\w){re.escape(w)}(?!\w)", text)) > 1 for w in words) else None


class ReadOnce(Batch):
    """V2.2 without its second and third reading."""

    def read_again(self, sid, record, out, ocr):
        return ocr, load_json(read(out / "transcription.json")), OneReading({p["page"]: p["text"] for p in ocr["pages"]}), []


def blank_pdf(pages):
    """Empty pages in place of the record. The V2.2 pipeline counts the pages of a PDF, and here there is nothing else to see."""
    parts = [b"<</Type/Catalog/Pages 2 0 R>>", b"<</Type/Pages/Count %d/Kids[%s]>>" % (pages, b" ".join(b"%d 0 R" % (3 + i) for i in range(pages)))]
    parts += [b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 10 10]>>"] * pages
    data, offsets = b"%PDF-1.4\n", []
    for number, part in enumerate(parts, 1):
        offsets.append(len(data))
        data += b"%d 0 obj%sendobj\n" % (number, part)
    table = b"".join(b"%010d 00000 n \n" % o for o in offsets)
    return data + b"xref\n0 %d\n0000000000 65535 f \n%strailer<</Size %d/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF\n" % (len(parts) + 1, table, len(parts) + 1, len(data))


def checked(extraction):
    """The pages from the portal, or ValueError. A gap would look like missing work."""
    pages = extraction["pages"]
    if not pages or [p["page"] for p in pages] != list(range(1, len(pages) + 1)) or any(
            p["status"] not in STATES or not isinstance(p["text"], str) or (p["status"] == "ok") != bool(p["text"].strip()) for p in pages):
        raise ValueError("The text of the record is not complete")
    return pages


def settings(job):
    config = json.loads((job / "config.json").read_text())
    if config.get("evaluator") != "V3":
        raise ValueError("This job is not for V3")
    item, = config["assignments"]
    return item, config["extraction"]


def add_record(folder, pages):
    """The record was read elsewhere, so the package has no PDF. Put the empty pages there and take back the complaint about it."""
    path = folder / "manifest.json"
    manifest = json.loads(path.read_text())
    for row in manifest["students"]:
        if any(f["filename"].lower().endswith(".pdf") for f in row["files"]):
            raise ValueError("The package of V3 must not hold the record PDF")
        if row["status"] == "not_submitted":
            continue
        data = blank_pdf(len(pages))
        file = f"{row['student_id']}/0-record.pdf"
        (folder / file).write_bytes(data)
        row["files"].append(dict(file_id=0, filename="record.pdf", size=len(data), sha256=digest(data), path=file))
        row["issues"] = [i for i in row["issues"] if not i.startswith("Expected one PDF, found 0")]
        row["status"] = "needs_review" if row["issues"] else "ready"
    path.write_text(json.dumps(manifest, ensure_ascii=False))


def named(text):
    """The shared sentences of V2 say who used the files. Here that is V3."""
    return re.sub(r"\bV2 (?=(?:used|cannot|has|reads|needs|stopped)\b)", "V3 ", text).replace("Evaluator V2.2", "Evaluator V3")


def rename(done):
    done["message"] = named(done["message"])
    for page in ("reportHtml", "studentHtml"):
        if done.get(page):
            done[page] = named(done[page])
    if done["evaluation"]:
        view = done["evaluation"]["faculty_view"]
        view["attention_flags"] = [named(f) for f in view["attention_flags"]]


class ReadWeek(Week):
    def add_text(self, student, extraction, pages):
        """The text in the form of the OCR result of V2.2."""
        out = self.out / student.sid
        pdf, = [f for f in load_json(read(out / "ingest.json"))["files"] if f["path"].lower().endswith(".pdf")]
        ocr = dict(pdf_sha256=pdf["sha256"], page_count=len(pages), engine=dict(provider="Gemini API", model=extraction["model"]),
                   pages=[dict(page=p["page"], status=p["status"], text=p["text"]) for p in pages])
        reading = transcript(ocr)
        reading["limitations"][0] = f"Read once by {extraction['model']}. {UNCLEAR} marks what could not be read. Compare doubtful places with the original page."
        replace(out / "ocr.json", dump(ocr))
        replace(out / "transcription.json", dump(reading))
        unclear = [str(p["page"]) for p in pages if p.get("unclear")]
        if extraction.get("note"):
            student.reasons.append(extraction["note"])
        if unclear:
            student.reasons.append(f"Some writing on record page(s) {', '.join(unclear)} was not clear to the reader. Compare these pages with the original.")

    def evaluate(self, student, client, guard):
        if self.batch is None:
            self.batch = ReadOnce(self.name, portal_run.PROMPTS, self.base, client, guard)
            self.batch.started = client.placed is not None
        finished = []
        before = timeline.current.call

        def call(stage, entry):
            before(stage, entry)
            if stage != "code_reader":  # an answer of a later stage: the code has been read
                log.info("stage=%s", "scoring" if stage == "evaluator" else "question_checks")
            finished[:] = [time.monotonic()] if stage == "evaluator" else []
        timeline.current.call = call
        log.info("stage=code_analysis")
        try:
            super().evaluate(student, client, guard)
        finally:
            timeline.current.call = before
        if finished:  # from the last answer to the finished pages: checks, adding up the marks, building the reports
            timeline.current.add("report", time.monotonic() - finished[0])


def run(job, client=None, guard=gpu_guard, wait=portal_run.wait_for_gpu):
    item, extraction = settings(job)
    pages = checked(extraction)
    client = client or TextOnly(options()["model"])
    times = timeline.current = timeline.Timeline(job)
    with tempfile.TemporaryDirectory(dir=job) as scratch, open(os.devnull, "w") as sink, redirect_stdout(sink):
        scratch = Path(scratch)
        with times.during("prepare"):
            batch, = portal_run.prepare_export(job / "input.zip", scratch / "inbox")
            if batch["work_id"] != item["workId"]:
                raise ValueError("Assignment selection differs from the export")
            add_record(scratch / "inbox" / batch["folder"], pages)
            week = ReadWeek(scratch / "v3", batch, scratch / "inbox" / batch["folder"], item)
        student, = week.students
        if student.sid in week.accepted:
            week.add_text(student, extraction, pages)
            try:
                with times.during("gpu_wait"):
                    wait()
                with times.student(student.work, student.sid), times.during("evaluation"):
                    week.evaluate(student, client, guard)
                client.release()
            except Halt as exc:
                log.error("stage=gpu failure=%s", exc)  # fixed sentences, never student text
                student.finish("FAILED", BUSY.replace(" Use Retry failed.", ""))
        rename(student.done)
        log.info("row=1 status=%s", student.done["status"])
    pending = job / "result.tmp"
    pending.write_text(json.dumps(dict(evaluator="V3", evaluatorVersion=VERSION, results=[student.done]), allow_nan=False))
    pending.replace(job / "result.json")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", type=Path)
    job = parser.parse_args().job.resolve()
    os.umask(0o077)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    log.addHandler(logging.FileHandler(job / "diagnostics.log"))
    log.setLevel(logging.INFO)
    # V3 always marks with V2.2, whatever settings.json says about V2.
    portal_run.KIT = kit_folder(KIT)
    portal_run.PROMPTS = portal_run.KIT / "prompts"
    try:
        run(job)
    except Exception as exc:
        # Never a message or a traceback: they can hold student text.
        log.error("stage=worker failure=%s", type(exc).__name__)
        sys.exit("V3 could not process this job.")


if __name__ == "__main__":
    main()
