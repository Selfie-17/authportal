"""Evaluate one portal job with V2. Started by analyser/portal_agent.py in the OCR environment.

Reads config.json and input.zip in the job folder and writes result.json there. Everything else stays in a
private folder that is deleted at the end. Student code is read as text and never executed.
"""
import argparse
from contextlib import redirect_stdout
import json
import logging
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time

from pipeline.batch_eval import Batch
from pipeline.batch_ocr import PAGE_TIMEOUT, _process
from pipeline.ingest import CODE, ingest, kit_folder, load_json, options, read
from pipeline.feedback import where
from pipeline.llm import Ollama, gpu_guard
from pipeline.ocr import Halt
from pipeline.page_worker import PageWorker
from pipeline.paddle_engine import PaddleEngine, guard as idle_guard, preflight

# The portal's export reader is shared with V1. It only unpacks and checks files.
sys.path.append(str(Path(__file__).resolve().parents[1] / "analyser"))
from portal_import import prepare_export  # noqa: E402
import timeline  # noqa: E402

KIT = kit_folder(options()["kit"])  # the version set in settings.json
PROMPTS = KIT / "prompts"
WARNING = "Automatic transcription is unreviewed. Check the original record and code before using these marks."
BUSY = "The GPU was busy or could not be checked, so V2 stopped before this student finished. Use Retry failed."
WAIT = 600  # seconds. V1's model stays loaded for about five minutes after its last job.
log = logging.getLogger("portal_run")


def wait_for_gpu(seconds=WAIT, pause=10):
    """Wait until nothing else uses the GPU. A model that somebody else loaded is never unloaded here."""
    deadline = time.monotonic() + seconds
    while True:
        try:
            return idle_guard(preflight())
        except Halt:
            if time.monotonic() >= deadline:
                raise
        time.sleep(pause)


class Pages(PageWorker):
    """Reports each page to the portal as it is read."""
    page = 0

    def recognize_until(self, image, deadline):
        self.page += 1
        log.info("stage=transcription page=%d", self.page)
        with timeline.current.during("ocr_page", page=self.page, result="unread") as page:
            text = super().recognize_until(image, deadline)
            page["result"] = "ok"
            return text


class Student:
    def __init__(self, work, row):
        self.work, self.sid, self.meta = work, row["student_id"], row["portal"]
        self.done, self.reasons = None, []

    def finish(self, status, message, **extra):
        self.done = dict(workId=self.work, studentId=self.sid, handinId=self.meta["handin_id"],
                         revision=self.meta["revision"], status=status, message=message[:2000],
                         **{"evaluation": None, **extra})


def typed(path):
    """A PDF with its own text, such as a printout. A photographed or scanned record has none."""
    done = subprocess.run(["/usr/bin/pdftotext", str(path), "-"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60)
    return done.returncode == 0 and len(done.stdout.split()) >= 50


def one_record(row, source):
    """With several PDFs, use the only handwritten one. Two handwritten PDFs are never guessed between."""
    pdfs = [f for f in row["files"] if f["filename"].lower().endswith(".pdf")]
    if row["status"] == "ready" or len(pdfs) < 2 or not all("path" in f for f in pdfs):
        return row, []
    scans = [f for f in pdfs if not typed(source / f["path"])]
    issues = [i for i in row["issues"] if not i.startswith("Expected one PDF") and i != "multiple_reports_ordered_by_file_id"]
    if len(scans) != 1 or issues:
        return row, []
    names = ", ".join(f["filename"] for f in pdfs if f is not scans[0])
    return dict(row, status="ready", files=[f for f in row["files"] if f not in pdfs or f is scans[0]]), \
        [f"More than one PDF was uploaded. Only the handwritten record was read. Check the typed PDF by hand: {names}."]


PACKED = {".zip", ".rar", ".7z", ".tar", ".gz", ".jar"}  # the program itself can be inside


def readable(file):
    return Path(file["filename"]).suffix.lower() in CODE | {".pdf"}


def without_extras(row):
    """A README or a picture next to the work must not stop the evaluation. It is left out, and faculty sees its name."""
    other = [f for f in row["files"] if not readable(f)]
    if not other or any(Path(f["filename"]).suffix.lower() in PACKED for f in other) or not any(f["filename"].lower().endswith(".pdf") for f in row["files"]):
        return row, []
    names = ", ".join(sorted(f["filename"] for f in other))
    return dict(row, files=[f for f in row["files"] if readable(f)]), [f"V2 cannot read this type of file, so it was left out. Check it by hand: {names}."]


def problem(row):
    """Why V2 cannot take this hand-in, or None. Nothing is left out without saying so."""
    other = sorted({Path(f["filename"]).suffix.lower() or "a name without an ending" for f in row["files"] if not readable(f)})
    if other:
        return f"V2 cannot read this file type: {', '.join(other)}."
    if row["status"] != "ready":
        return "; ".join(dict.fromkeys(row["issues"]))[:400] or "The hand-in is incomplete."
    return None


def place(row, source, target):
    """Copy one hand-in under its original file names."""
    target.mkdir(mode=0o700)
    used = set()
    for file in row["files"]:
        saved = Path(file["path"]).name
        name = saved.split("-", 1)[1]
        if name.casefold() in used:
            name = saved  # two uploads with one name keep the portal's file number
        used.add(name.casefold())
        shutil.copyfile(source / file["path"], target / name)


def for_page(student):
    """The three lists that the portal's page shows, made from the V2.1 student view. A V2 view already has them."""
    if "questions" in student:
        names = {q["question"]: f"Q{q['number']} {q['title']}" for q in student["questions"]}
        student.update(did_well=[f"{names[q['question']]}: {q['did']}" for q in student["questions"] if q["status"] == "Right"],
                       improve=[f"{names[m['question']]} ({where(m)}): {m['why']} You wrote: {m['wrote']} Correct answer: {m['correct']}"
                                for m in student["mistakes"]], next_steps=[student["viva_task"]])


class Week:
    """One lab week in the folder layout that the V2 pipeline expects."""

    def __init__(self, base, batch, folder, item):
        manifest = json.loads((folder / "manifest.json").read_text())
        self.base, self.name = base, f"Week-{manifest['week']}"
        self.students = [Student(batch["work_id"], row) for row in manifest["students"]]
        self.instructions = bool((folder / "instructions.txt").read_text().strip())
        self.accepted = {}
        target = base / "input" / self.name
        for part in (base, base / "input", target):
            part.mkdir(mode=0o700)
        ready = []
        for student, row in zip(self.students, manifest["students"]):
            if row["status"] != "not_submitted":
                row, extras = without_extras(row)
                row, student.reasons = one_record(row, folder)
                student.reasons = extras + student.reasons
            why = problem(row) if row["status"] != "not_submitted" else None
            if row["status"] == "not_submitted":
                student.finish("SKIPPED", "No submission.")
            elif why:
                student.finish("NEEDS_REVIEW", why)
            else:
                place(row, folder, target / student.sid)
                ready.append(student)
        if not ready:
            return
        why = None
        if (item.get("manual") or "").strip():
            why = "V2 reads the lab manual PDF, not pasted manual text."
        elif not (folder / "manual.pdf").is_file():
            why = "V2 needs exactly one lab manual PDF for this week."
        else:
            shutil.copyfile(folder / "manual.pdf", target / "manual.pdf")
            (target / "week.json").write_text(json.dumps(dict(lab_profile=item["profile"], experiment_ids=item["experimentIds"])))
            try:
                found = ingest(self.name, prompts=PROMPTS, base=base)
                self.batch = None
                self.out = base / "work" / KIT.name / self.name
            except (OSError, ValueError) as exc:
                why = f"V2 cannot use this week: {exc}." if type(exc) is ValueError else "The lab manual could not be read."
        for student in ready:
            if why:
                student.finish("NEEDS_REVIEW", why)
            elif found[student.sid] == "ingested":
                self.accepted[student.sid] = student
            else:
                record = load_json(read(self.out / student.sid / "ingest.json"))
                student.finish("NEEDS_REVIEW", f"V2 cannot read this submission: {record.get('reason', found[student.sid])}.")

    def transcribe(self, student, worker):
        worker.page = 0
        _process(self.name, PROMPTS, {student.sid: "ingested"}, worker, False, self.base, PAGE_TIMEOUT, True)

    def evaluate(self, student, client, guard):
        if self.batch is None:
            self.batch = Batch(self.name, PROMPTS, self.base, client, guard)
            # In a job with several weeks our own model is still loaded from the week before. That is not a busy GPU.
            self.batch.started = client.placed is not None
        self.batch.known[student.sid] = student.reasons
        self.batch.on_page = lambda page: log.info("stage=second_reading page=%d", page)
        self.batch.on_call = timeline.current.call
        self.batch.on_reading = lambda step, page, seconds, status, attempt: timeline.current.add(
            step, seconds, page=page, result=status, attempt=attempt)
        state = self.batch.one(student.sid)
        out = self.out / student.sid
        text = next((p for p in (out / "reading.json", out / "transcription.json") if p.is_file()), out / "transcription.json")
        extra = dict(transcript=load_json(read(text))) if text.is_file() else {}
        if state.get("reason"):
            student.finish("NEEDS_REVIEW", state["reason"], **extra)
            return
        saved = state["evaluation.json"]
        result = load_json(read(out / "evaluation.json"))
        notes = list(saved["notes"])
        if self.instructions:
            notes.append("V2 used the lab manual PDF only. The typed instructions of this week were not used.")
        # The teacher's page shows the evaluation, so the reasons for a check must be in it too.
        flags = result["faculty_view"]["attention_flags"]
        for_page(result["student_view"])
        reasons = saved["reasons"]
        flags[:0] = [WARNING, *reasons, *notes]
        message = "Needs review: " + " ".join(reasons) if reasons else WARNING
        student.finish("DRAFT", message, evaluation=result, **extra,
                       reportHtml=read(out / "faculty.html").decode(), studentHtml=read(out / "student.html").decode())


def settings(job):
    config = json.loads((job / "config.json").read_text())
    if config.get("evaluator") != "V2":
        raise ValueError("This job is not for V2")
    return {item["workId"]: item for item in config["assignments"]}


def run(job, engine=PaddleEngine, client=None, guard=gpu_guard, wait=wait_for_gpu):
    selected = settings(job)
    client = client or Ollama(options()["model"])
    times = timeline.current = timeline.Timeline(job)
    with tempfile.TemporaryDirectory(dir=job) as scratch, open(os.devnull, "w") as sink, redirect_stdout(sink):
        scratch = Path(scratch)
        with times.during("prepare"):
            batches = prepare_export(job / "input.zip", scratch / "inbox")
        if set(selected) != {b["work_id"] for b in batches}:
            raise ValueError("Assignment selection differs from the export")
        weeks = [Week(scratch / f"v2-{b['work_id']}", b, scratch / "inbox" / b["folder"], selected[b["work_id"]]) for b in batches]
        queue = [(week, student) for week in weeks for student in week.accepted.values()]
        try:
            if queue:
                with times.during("gpu_wait"):
                    wait()
                # All records first, then all evaluations, so the two models are never loaded together.
                worker = Pages(engine())
                try:
                    for week, student in queue:
                        with times.student(student.work, student.sid), times.during("ocr"):
                            week.transcribe(student, worker)
                finally:
                    worker.close(force=True)
                with times.during("gpu_wait"):
                    wait()
                for number, (week, student) in enumerate(queue, 1):
                    log.info("stage=submission current=%d total=%d", number, len(queue))
                    with times.student(student.work, student.sid), times.during("evaluation"):
                        week.evaluate(student, client, guard)
                    log.info("row=%d status=%s", number, student.done["status"])
                client.release()
        except Halt as exc:
            log.error("stage=gpu failure=%s", exc)  # fixed sentences, never student text
            for _, student in queue:
                if student.done is None:
                    student.finish("FAILED", BUSY)
        results = [student.done for week in weeks for student in week.students]
    pending = job / "result.tmp"
    pending.write_text(json.dumps(dict(evaluator="V2", evaluatorVersion=options()["kit"].removeprefix("v"), results=results), allow_nan=False))
    pending.replace(job / "result.json")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", type=Path)
    job = parser.parse_args().job.resolve()
    os.umask(0o077)
    # Leave through the normal way out, so the OCR process and its GPU memory go too.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    log.addHandler(logging.FileHandler(job / "diagnostics.log"))
    log.setLevel(logging.INFO)
    try:
        run(job)
    except Exception as exc:
        # Never a message or a traceback: they can hold student text.
        log.error("stage=worker failure=%s", type(exc).__name__)
        sys.exit("V2 could not process this job.")


if __name__ == "__main__":
    main()
