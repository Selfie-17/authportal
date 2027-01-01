"""Phases 3 to 5 for a batch: read code, evaluate, render, and list for approval."""
from datetime import date
import json
import os
import re
import time

from .approval import sync
from .checks import kit_check
from .compare import compare
from .code_reader import manual_pages, read_code
from .evaluator import checked_transcription, evaluate, lab_name, unread_reason
from .placing import fits
from .feedback import check_questions, manual_match, split, table_lines, viva_task
from .ingest import BASE, V21, V22, digest, directory, identifier, load_json, options, read, replace
from .llm import CONTEXTS, OPTIONS, Ollama, Review, gpu_guard
from .ocr import Halt, fingerprint
from .second_reading import Evidence, combined, far_apart, read_halves, read_record
from .reports import environment, faculty_report, paged_student_report, student_report
from .questions import questions
from .submission import load

# Raise this when a change to the pipeline must redo finished evaluations.
VERSION = 3
CHECKS = 2  # the same for the question checks of V2.1 and V2.2 only
OUTPUTS = ("code_analysis.json", "question_checks.json", "evaluation.json", "faculty.html", "student.html")


def dump(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def optional(path):
    return load_json(read(path)) if os.path.lexists(path) else None


class Run:
    """One student on the way through the steps: the files of the result, and what the steps before have found."""

    def __init__(self, batch, sid):
        self.batch, self.sid = batch, sid
        self.out = directory(batch.out / identifier(sid))
        self.record = load_json(read(self.out / "ingest.json"))
        self.state = {} if batch.force else optional(self.out / "state.json") or {}
        self.evidence, self.apart, self.found, self.evaluation = None, [], None, None

    def save(self):
        replace(self.out / "state.json", dump(self.state))

    def store(self, name, value, key, **extra):
        data = value if isinstance(value, bytes) else dump(value)
        replace(self.out / name, data)
        self.state[name] = dict(key=key, sha256=digest(data), **extra)
        self.save()

    def reuse(self, name, key):
        saved = self.state.get(name)
        if saved and saved["key"] == key and os.path.lexists(self.out / name):
            data = read(self.out / name)
            if digest(data) == saved["sha256"]:
                return load_json(data)
        # A stale result must not be approved or read by mistake.
        for later in OUTPUTS[OUTPUTS.index(name):]:
            (self.out / later).unlink(missing_ok=True)
            self.state.pop(later, None)
        return None

    def log(self, stage):
        def add(entry):
            with os.fdopen(os.open(self.out / "llm_log.jsonl", os.O_WRONLY | os.O_CREAT | os.O_APPEND | os.O_NOFOLLOW, 0o600), "a") as f:
                f.write(json.dumps(dict(stage=stage, model=self.batch.client.model, **entry)) + "\n")
            self.batch.on_call(stage, entry)
        return add


class Batch:
    def __init__(self, week, prompts, base=BASE, client=None, guard=gpu_guard, force=False, today=None, settings=None):
        self.week, self.base, self.force = identifier(week), base, force
        self.kit = prompts.parent
        self.prompts = prompts
        self.input = directory(directory(base / "input") / self.week)
        self.out = directory(base / "work")
        for part in (identifier(self.kit.resolve().name), self.week):
            self.out = directory(self.out / part)
        self.client = client or Ollama((settings or options())["model"])
        self.raw_guard, self.started = guard, False
        self.known = {}  # student -> reasons for a check that were found before this batch
        self.contexts = {}  # student -> course knowledge for the evaluator (context.py), only in v0
        self.tester = self.sure = self.fix = self.mend = None  # v0 has its own program test and repairs first answers with code
        self.reader, self.placing, self.short, self.viva = read_code, None, None, None  # v0 0.3: code reads the files, finds the work and writes most of the report
        self.today = today or date.today().isoformat()
        self.schemas = {n: load_json(read(self.kit / f"{n}.json")) for n in
                        ("code_reader_schema", "report_transcription_schema", "output_schema")}
        # V2.1 checks every question first and has its own student report. V2 has neither file.
        self.detailed = os.path.lexists(self.kit / "question_goal_schema.json")
        if self.detailed:
            self.schemas.update({f"{n}_schema": load_json(read(self.kit / f"{n}_schema.json")) for n in V21})
            self.goals = {}  # the goal of each question, the same for all students
        # V2.2 reads every page a second time and lets Python work out what a program displays.
        self.proving = os.path.lexists(self.kit / "output_test_schema.json")
        self.stages = V21 + V22 * self.proving
        if self.proving:
            self.schemas.update({f"{n}_schema": load_json(read(self.kit / f"{n}_schema.json")) for n in V22})
        self.on_page = lambda page: None  # the portal shows this
        # For the time report of the portal. They get numbers and the private log entry, and must not raise.
        self.on_call = lambda stage, entry: None
        self.on_reading = lambda step, page, seconds, status, attempt: None
        self.kit_check = kit_check(self.kit / "validate_output.py")
        self.manual = read(self.input / "manual.pdf")
        self.pages = manual_pages(self.manual)
        self.env = environment()

    def guard(self, client):
        self.raw_guard(client, first=not self.started)
        self.started = True

    def load(self, sid, record):
        return load(self.input / sid, record)

    def one(self, sid):
        """Evaluate one student. Return the state that describes the result."""
        run = Run(self, sid)
        state = run.state
        try:
            state.pop("reason", None)
            self.go(run)
            state["status"] = "needs_review" if state["evaluation.json"]["reasons"] else "evaluated"
        except Halt:
            state["status"], state["reason"] = "pending", "The run stopped before this student finished."
            run.save()
            raise
        except Review as exc:
            state["status"], state["reason"] = "needs_review", str(exc)
        except Exception as exc:  # whatever is wrong with one student must not stop the others
            state["status"], state["reason"] = "needs_review", f"This submission could not be processed ({type(exc).__name__})."
        run.save()
        return state

    def go(self, run):
        """The steps of one student in their order. v0 0.4 goes through the same steps with LangGraph (flow.py)."""
        for step in (self.open, self.check, self.mark, self.write):
            step(run)

    def open(self, run):
        """Read the files and the text of the record. Nothing is asked here when code reads the files (v0 0.3)."""
        sid, out, record = run.sid, run.out, run.record
        if (record["status"], record["week"], record["student_id"]) != ("ingested", self.week, sid):
            raise Review(record.get("reason", "The submission was not accepted."))
        if record["manual"]["sha256"] != digest(self.manual):
            raise Review("The manual changed during this run. Run it again.")
        run.code_files = [f for f in record["files"] if not f["path"].lower().endswith(".pdf")]
        run.common = [VERSION, self.client.model, OPTIONS, CONTEXTS, record["kit_hashes"], record["manual"]["sha256"],
                      record["lab_profile"], record["experiment_ids"]]
        run.submission = self.load(sid, record)
        key = fingerprint(["code", run.common, run.code_files])
        run.analysis = run.reuse("code_analysis.json", key)
        if run.analysis is None:
            prompt = read(self.prompts / record["lab_profile"] / "code_reader.md").decode()
            run.analysis = self.reader(self.client, prompt, self.schemas["code_reader_schema"], self.pages, record,
                                       run.submission, run.log("code_reader"), self.guard, self.detailed, self.fix)
            run.store("code_analysis.json", run.analysis, key)
        ocr, transcription = optional(out / "ocr.json"), optional(out / "transcription.json")
        if ocr is None or transcription is None:
            run.reuse("evaluation.json", None)
            raise Review("The record has no finished OCR result. Run OCR first.")
        if self.proving:
            ocr, transcription, run.evidence, run.apart = self.read_again(sid, record, out, ocr)
        run.ocr, run.transcription = ocr, transcription
        run.blank = checked_transcription(ocr, transcription, record, self.schemas["report_transcription_schema"])
        run.reading_sha = digest(dump(transcription)) if self.proving else digest(read(out / "transcription.json"))
        run.asked = questions(self.pages, record["experiment_ids"]) if self.detailed else None

    def check(self, run):
        """V2.1 and later: every question of the manual is looked for and tested."""
        if not self.detailed:
            return
        record, submission, transcription, log = run.record, run.submission, run.transcription, run.log
        key = fingerprint(["questions", CHECKS, run.common, run.code_files, run.reading_sha])
        run.found = run.reuse("question_checks.json", key)
        if run.found is None:
            folder = self.prompts / record["lab_profile"]
            prompts = {n: read(folder / f"{n}.md").decode() for n in self.stages}
            match = manual_match(self.client, prompts["manual_match"], self.schemas["manual_match_schema"], self.pages, submission,
                                 transcription, log("manual_match"), self.guard) if self.proving else None
            found = check_questions(self.client, prompts, self.schemas, self.pages, run.asked, record, submission, transcription,
                                    log, self.guard, self.goals.setdefault((record["lab_profile"], *record["experiment_ids"]), {}),
                                    **(dict(evidence=run.evidence, match=match) if self.proving else {}), tester=self.tester, sure=self.sure, placing=self.placing)
            rows, mistakes = split(found, run.asked, submission, transcription)
            found["viva_task"] = self.viva and self.viva(rows, mistakes, submission, found) or viva_task(self.client, prompts["viva_task"], self.schemas["viva_task_schema"],
                                           rows, mistakes, log("viva_task"), self.guard)
            if self.viva and not fits(found["viva_task"], submission, mistakes):
                found["viva_task"] = "Run one of your programs with a value that you did not test. Is the result what you expected?"
            run.found = found
            run.store("question_checks.json", found, key)

    def mark(self, run):
        """The marks with their reasons, and the complete evaluation around them."""
        sid, record, submission, transcription = run.sid, run.record, run.submission, run.transcription
        checked, checked_sha, found = None, None, run.found
        if self.detailed:
            checked = (*split(found, run.asked, submission, transcription), found["viva_task"], bool(run.asked[0]["text"]), found["unclear"])
            if self.proving:
                notes = [f"The two readings of page(s) {', '.join(map(str, run.apart))} differ a lot. Compare these pages with the text."] if run.apart else []
                checked += (notes + found.get("notes", []), found["match"])
            checked_sha = run.state["question_checks.json"]["sha256"]
        key = fingerprint(["evaluation", run.common, *([checked_sha] if self.detailed else []), run.state["code_analysis.json"]["sha256"], run.reading_sha,
                           run.blank, unread_reason(run.ocr), self.known.get(sid, []), record["code_uploaded"], record["requested_profile"],
                           *([self.contexts[sid].key] if sid in self.contexts else [])])
        profile_text = read(self.kit / "lab_profiles" / f"{record['lab_profile']}.md").decode()
        # A substitute profile's course name and code would be wrong on the report.
        run.lab = "Basic Python Lab" if record["requested_profile"] == "basic_python" else lab_name(profile_text)
        run.evaluation = run.reuse("evaluation.json", key)
        if run.evaluation is None:
            prompt = read(self.prompts / record["lab_profile"] / "evaluator.md").decode()
            run.evaluation, reasons, notes = evaluate(
                self.client, prompt, self.schemas["output_schema"], self.kit_check, self.pages, record, submission,
                run.analysis, transcription, run.blank, run.lab, self.others(sid), run.log("evaluator"), self.guard, profile_text, checked,
                self.contexts.get(sid), self.mend, self.short)
            reasons = self.known.get(sid, []) + unread_reason(run.ocr) + reasons
            run.store("evaluation.json", run.evaluation, key, reasons=reasons, notes=notes, date=self.today)

    def write(self, run, **more):
        """Both pages. more: what only v0 0.4 shows on the student's page."""
        saved = run.state["evaluation.json"]
        meta = dict(student_id=run.sid, lab=run.lab, week=self.week, date=saved["date"], version=self.kit.name.replace("v", "V", 1))
        run.store("faculty.html", faculty_report(run.evaluation, meta, saved["reasons"], saved["notes"], self.env,
                                                 compare(run.submission, run.transcription, same_values=not self.detailed)).encode(), saved["key"])
        write = paged_student_report if self.detailed else student_report
        run.store("student.html", write(run.evaluation["student_view"], meta, self.env, **more).encode(), saved["key"])

    def read_again(self, sid, record, out, ocr):
        """(OCR result and transcription with the second reading, evidence, pages where the readings differ a lot). reading.json is what the portal gets."""
        pdf, = [f for f in record["files"] if f["path"].lower().endswith(".pdf")]
        data = read(self.input / sid / pdf["path"])
        if digest(data) != pdf["sha256"] or ocr["pdf_sha256"] != pdf["sha256"]:
            raise Review("The OCR result belongs to a different report. Run OCR again.")
        first = {p["page"]: table_lines(p["text"]) if p["status"] == "ok" else "" for p in ocr["pages"]}
        second = read_record(data, out, self.client, self.guard, first, progress=self.on_page,
                             finished=lambda *done: self.on_reading("second_reading", *done))
        best, transcription = combined(ocr, second)
        # The first reading stays next to the text that is used, so faculty can compare them.
        shown = dict(transcription, sections=[dict(s, first_reading=first[s["pages"][0]]) for s in transcription["sections"]])
        replace(out / "reading.json", dump(shown))

        def third(page):
            start = time.monotonic()
            text = read_halves(data, page, self.client, self.guard)
            self.on_reading("third_reading", page, time.monotonic() - start, "ok" if text else "unread", 1)
            return text
        evidence = Evidence(first, third)
        return best, transcription, evidence, far_apart(ocr, second)

    def others(self, sid):
        """Ids that would identify another student. Very short names would match normal words."""
        return {p.name for p in self.input.iterdir() if p.name != sid and len(p.name) >= 4 and re.search(r"\d", p.name)}

    def approvals(self):
        rows = []
        for folder in self.out.iterdir():
            if not folder.is_dir() or not os.path.lexists(folder / "ingest.json"):
                continue
            state = optional(folder / "state.json") or {}
            record = load_json(read(folder / "ingest.json"))
            total = sha = ""
            reasons = [state["reason"]] if state.get("reason") else []
            files = [folder / n for n in ("faculty.html", "student.html")]
            current = state.get("status") in ("evaluated", "needs_review") and not reasons \
                and record["status"] == "ingested" and all(os.path.lexists(f) for f in files)
            if current:
                evaluation = load_json(read(folder / "evaluation.json"))
                total = evaluation["marks_summary"]["average_total"]
                # Hash what faculty actually read, so an edited file also resets approval.
                sha = digest(b"\0".join(read(f) for f in files))
                reasons = state["evaluation.json"]["reasons"]
            elif not reasons:
                reasons = [record.get("reason", "Not evaluated yet.")]
            rows.append(dict(student_id=folder.name, status=state.get("status", "needs_review") if record["status"] == "ingested"
                             else "needs_review", average_total=total, check_needed=" ".join(reasons), report_sha256=sha))
        return sync(self.out / "review.csv", rows)

    def run(self, results):
        """One failed student never stops the batch. A busy GPU does, and a rerun continues."""
        halted = None
        for sid, status in results.items():
            if status not in ("ingested", "skipped", "complete"):
                continue
            if halted:
                results[sid] = "pending"
                continue
            try:
                results[sid] = self.one(sid)["status"]
            except Halt as exc:
                halted, results[sid] = exc, "pending"
            except Exception:
                results[sid] = "write_failed"
        if not halted:  # after a stop, V1 may already be using Ollama, so leave it alone
            self.client.release()
        refused = self.approvals()
        if halted:
            raise halted
        return refused
