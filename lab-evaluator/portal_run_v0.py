"""Evaluate one portal job with v0, the context-aware evaluator. Started by analyser/portal_agent.py in the OCR environment.

    record PDF -> PaddleOCR-VL -> text of every page (stored in the portal and used again)
    code files -> read as text, never executed, never sent to OCR
    text + code + week -> semantic search (pgvector) and context graph in the portal -> one context
    text + code + manual + rubric + context -> Qwen -> checks of every quoted place -> the reports of V2.2

The marks scheme, the prompts, the checks and the report pages are those of V2.2, unchanged. Qwen only gets text: there is no
second reading of the pages with a picture, and TextOnly refuses every picture.
"""
import argparse
from contextlib import redirect_stdout
import json
import logging
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import tempfile
import time

import portal_run  # it also makes the modules of analyser importable
from portal_run import BUSY, PAGE_TIMEOUT, Pages, Week, log, timeline
import review_cache
from portal_run_v3 import OneReading, ReadOnce, TextOnly
from pipeline import course_notes, flow, follow, marks_repair, one_look, second_look, short_report
from pipeline.ahead import Ahead, with_halves
from pipeline.batch_eval import OUTPUTS
from pipeline.code_reader import known_code, manual_pages
from pipeline.context import RULES, Context, evidence
from pipeline.crop_render import SOURCE
from pipeline.feedback import changed_words, split, table_lines
from pipeline.hints import hints
from pipeline.ingest import BASE, digest, kit_folder, load_json, options, read, save
from pipeline.knowledge import chunks, embed, facts, find, vocabulary
from pipeline.llm import ALL_ON_GPU, Review, gpu_guard
from pipeline.ocr import Halt, fingerprint, reading_settings, reusable
from pipeline.paddle_engine import PaddleEngine
from pipeline.placing import Placing, own_task
from pipeline.page_tables import as_text
from pipeline.portal_link import Link, NoAnswer
from pipeline.questions import questions
from pipeline.submission import load
from pipeline.web_facts import leave_out_what_nobody_typed

VERSION = options()["v0"]  # 0.4, or 0.3, 0.2 or 0.1 to go back: one line in settings.json, for the next evaluation
if VERSION == "0.4" and not flow.ready():
    VERSION = "0.3"  # the packages of 0.4 are not installed here. The evaluation works without them, and the portal shows the version that was used
KIT = "v2.2"  # v0 marks with the prompts of V2.2, unchanged
SUBSTITUTE = "basic_python"  # its profile stands in for another subject, so its outcomes and texts are not used
QUERY = 1500  # characters of the record that are used as a question to the search
STATES = {"ok": "OK", "empty": "EMPTY"}
PAGE_LIMIT = 60  # seconds for one page when the model is loaded. 461 pages took 8 seconds, and the slowest 21


class OnePaddleReading(ReadOnce):
    """V2.2 with the text of PaddleOCR only. A small sign can be misread, so doubtful places go to faculty."""

    def read_again(self, sid, record, out, ocr):
        again = super().read_again(sid, record, out, ocr)
        return again[0], again[1], OneReading({p["page"]: table_lines(p["text"]) for p in ocr["pages"]}), []


class TypedWords(OneReading):
    """The engine misreads the same word in the same way again and again. Of 74 misspelt words that it read twice, a second reading confirmed 5,
    and 44 students had typed the word correctly. So a misspelt word of the record is the student's own only when it is typed like that too."""

    def __init__(self, pages, typed):
        super().__init__(pages)
        self.typed = set(re.findall(r"\w+", typed.lower()))

    def word(self, m, pages):
        words = [w for old, _ in changed_words(m["wrote"], m["correct"]) for w in old.lower().split() if len(w) > 2]
        return True if words and self.typed.issuperset(words) else None


class QuickReading(OnePaddleReading):
    """v0 0.2: the same stages, prompts and marks scheme, without work that gave nothing.

    One test and one joint second look for each program (one_look.py), the report is written once (marks_repair.py), and a library
    or a picture in the text of a file is not read."""

    def __init__(self, *args, **more):
        super().__init__(*args, **more)
        self.tester, self.sure, self.fix, self.mend = one_look.tester, one_look.sure_goal, marks_repair.fix, marks_repair

    def load(self, sid, record):
        self.typed = leave_out_what_nobody_typed(super().load(sid, record))
        return self.typed

    def read_again(self, sid, record, out, ocr):
        """The model reads tables as text. The files of the reading, and with them what the portal stores and shows, stay as they are."""
        ocr, reading, _, apart = super().read_again(sid, record, out, ocr)
        ocr = dict(ocr, pages=[dict(p, text=as_text(p["text"])) if p["status"] == "ok" else p for p in ocr["pages"]])
        reading = dict(reading, sections=[dict(s, text=as_text(s["text"])) for s in reading["sections"]])
        typed = "\n".join([*self.typed.texts.values(), *(source for _, source in self.typed.sources.values())])
        return ocr, reading, TypedWords({p["page"]: p["text"] if p["status"] == "ok" else "" for p in ocr["pages"]}, typed), apart


class ShortReading(QuickReading):
    """v0 0.3: Python follows nearly every Python program itself, finds numbered files itself and writes most of the report.

    The model still judges: whether a result is what the question wants, whether a web page does its task, and the marks with their reasons.
    """

    def __init__(self, *args, **more):
        super().__init__(*args, **more)
        follow.use()
        one_look.quick()
        self.reader, self.placing, self.short, self.tester = known_code, Placing(), short_report, self.one_test
        self.viva = own_task

    def load(self, sid, record):
        self.sid = sid
        return super().load(sid, record)

    def one_test(self, client, prompts, schemas, question, goal, place, q, sources, python, log, guard):
        """A program that Python cannot follow. The uploaded copy is tested: its text is exact, and a letter in the record can be misread.

        A doubt that nobody could prove is told to faculty. It no longer turns a right program into "Check with faculty" on the student's page."""
        if place == "record" and sources.submission.units:
            return [], [], False
        mistakes, held, doubt = one_look.tester(client, prompts, schemas, question, goal, place, q, sources, python, log, guard)
        if doubt:
            self.known.setdefault(self.sid, []).append(f"{question['id']}: the test of this program was not certain, and no mistake was proven. Run the program once.")
        return mistakes, held, False


class Marks:
    """The marks of 0.3 (short_report.py), and a small agent for a mark that was lowered for something that is not the student's fault."""

    def __init__(self, batch):
        self.batch = batch

    def write(self, client, prompt, *args):
        def second(request, short, doubts, mark, submission):
            return second_look.judge(client, prompt, request, short, doubts, mark, second_look.tools_for(submission, self.batch.notes),
                                     self.batch.now.log("mark_look"), self.batch.guard)
        return short_report.write(client, prompt, *args, second=second)


class StepReading(ShortReading):
    """v0 0.4: the steps of 0.3 in a LangGraph that can continue after a stop, a second look at single marks, and hints on the student's page."""
    results = OUTPUTS

    def __init__(self, *args, **more):
        super().__init__(*args, **more)
        self.short, self.notes, self.concepts, self.keep, self.now = Marks(self), {}, [], None, None

    def go(self, run):
        self.now = run
        flow.student(self, run, self.keep)

    def resumed(self, step):
        log.info("stage=resumed step=%s", step)

    def advise(self, run):
        """Hints for the student. They come after the marks, so they cannot change one."""
        rows, mistakes = split(run.found, run.asked, run.submission, run.transcription)
        files, context = {q["number"]: u["files"] for q, u in zip(run.asked, run.found["upload"])}, self.contexts.get(run.sid)
        found = [] if run.found["match"]["match"] == "different" else hints(rows, mistakes, run.submission, files, self.concepts, self.notes, context.earlier if context else [])
        run.state["hints"] = found
        if found:
            note = f"The student's page has hints to practise. They do not count for the marks. They come from: {'; '.join(h['source'] for h in found)}."
            notes = run.state["evaluation.json"]["notes"]
            notes[:] = [n for n in notes if n != note] + [note]

    def write(self, run):
        super().write(run, hints=[h["text"] for h in run.state["hints"]])


READINGS = {"0.1": OnePaddleReading, "0.2": QuickReading, "0.3": ShortReading, "0.4": StepReading}


class QuickPages(Pages):
    """A page on which the model gets stuck is read in two halves, and the next page is prepared meanwhile."""

    def __init__(self, engine):
        super().__init__(engine)
        self.ahead = Ahead(lambda: self.worker is not None)

    def recognize_until(self, image, deadline):
        if isinstance(image, tuple):  # both halves or nothing: a page with only one half would look complete
            return "\n".join(self.recognize_until(part, deadline) for part in image)
        return super().recognize_until(image, deadline if self.worker is None else min(deadline, time.monotonic() + PAGE_LIMIT))


class OneWindow(TextOnly):
    """The model is loaded once. V2.2 starts with a small context and loads the model again when a request needs more."""
    first = 65536

    def place(self, num_ctx):
        placed = super().place(num_ctx)
        if self.first < num_ctx <= ALL_ON_GPU:
            self.first = num_ctx  # the next requests stay in this context
        return placed


class Finished:
    """Each finished submission, on this computer only, until the job has delivered its results.

    A job that stops half-way starts again later. Without this it evaluated everybody again. The folder is private, analyser/portal_agent.py
    empties it after a day, and a forced re-run gets an empty folder of its own."""

    def __init__(self):
        self.used = []
        try:
            self.root = review_cache.directory()
        except OSError:  # a folder that others can read is not used. The evaluation goes on without it
            self.root = None
            log.info("stage=finished_not_kept")
        code = [f.read_bytes() for f in sorted([*(BASE / "pipeline").glob("*.py"), *(BASE / "v0").iterdir(), Path(__file__).resolve()])]
        self.code = digest(b"\0".join(code))

    def path(self, week, student, model):
        out = week.out / student.sid
        texts = [digest(read(out / n)) for n in ("ingest.json", "transcription.json") if (out / n).is_file()]
        context = week.traces[student.sid].context
        return self.root / ("review-v0-" + fingerprint([VERSION, self.code, model, week.work, student.sid, student.meta["handin_id"], student.meta["revision"],
                                                        student.reasons, week.profile, week.assignment, texts, context.key if context else None]))

    def take(self, week, student, model):
        if not self.root:
            return False
        path = self.path(week, student, model)
        self.used.append(path)
        try:
            student.done = json.loads(read(path))
            return True
        except (OSError, ValueError):
            return False

    def steps(self):
        """Where v0 0.4 keeps the steps of the submission that take() did not find. A stop in the middle leaves this file, and "Retry failed" continues with it."""
        return self.root and self.used[-1].with_suffix(".steps")

    def keep(self, student):
        if self.root and student.done["status"] != "FAILED":
            pending = self.used[-1].with_suffix(".tmp")
            pending.write_text(json.dumps(student.done, allow_nan=False))
            pending.replace(self.used[-1])

    def clear(self):
        for path in self.used:
            path.unlink(missing_ok=True)


class Trace:
    """What happened to one submission, step by step. Fixed words and numbers only."""

    def __init__(self):
        self.steps = []

    def add(self, step, state, start=None, **numbers):
        self.steps.append(dict(step=step, state=state, **({} if start is None else dict(seconds=round(time.monotonic() - start, 1))), **numbers))


def named(text):
    """The shared sentences of V2 say who used the files. Here that is v0."""
    return re.sub(r"\bV2 (?=(?:used|cannot|has|reads|needs|stopped)\b)", "v0 ", text).replace("Evaluator V2.2", "Evaluator v0")


def rename(done):
    done["message"] = named(done["message"])
    for page in ("reportHtml", "studentHtml"):
        if done.get(page):
            done[page] = named(done[page])
    if done["evaluation"]:
        view = done["evaluation"]["faculty_view"]
        view["attention_flags"] = [named(f) for f in view["attention_flags"]]


def language(name):
    return dict(c="C", h="C", java="Java", py="Python", js="JavaScript", mjs="JavaScript", jsx="JavaScript", ts="TypeScript", tsx="TypeScript", html="HTML",
                htm="HTML", css="CSS", php="PHP", json="JSON", ipynb="Jupyter notebook").get(Path(name).suffix[1:].lower(), "Text")


class ContextWeek(Week):
    """One lab week with its course knowledge."""

    def __init__(self, base, batch, folder, item):
        super().__init__(base, batch, folder, item)
        manifest = load_json(read(folder / "manifest.json"))
        self.work, self.profile, portal = batch["work_id"], item["profile"], manifest["portal"]
        typed = (folder / "instructions.txt").read_text().strip()
        self.instructions = False  # v0 does use the typed instructions, so the note of V2 about them would be wrong
        self.title = f"Week {manifest['week']}" + (f": {portal['week_title']}" if portal.get("week_title") else "")
        self.assignment = "\n".join(p for p in (
            f"Subject: {portal.get('course_name') or ''}. Semester {manifest['semester']}, {portal.get('academic_session') or ''}.", self.title,
            f"Experiments: {', '.join(item['experimentIds'])}", f"Instructions of the teacher:\n{typed}" if typed else "") if p)
        self.typed = typed
        found = sorted((folder / "materials").iterdir()) if (folder / "materials").is_dir() else []
        self.materials = [(f.name.split("-", 1)[1], f.read_text(encoding="utf-8", errors="replace")) for f in found]
        self.concepts, self.topics, self.shown, self.model, self.traces = vocabulary(self.profile), [], set(), None, {}
        self.experiments, self.notes, self.steps = item["experimentIds"], {}, None
        self.pages = []
        if self.accepted:
            try:
                self.pages = manual_pages(read(folder / "manual.pdf"))
            except (OSError, ValueError, subprocess.SubprocessError):  # a scanned manual: nobody can be judged against it
                for student in self.accepted.values():
                    student.finish("NEEDS_REVIEW", "v0 cannot use this week: the lab manual has no readable text.")
                self.accepted = {}

    # ---- approved material ----

    def prepare(self, link, client):
        """Give the portal what is taught in this week. Returns nothing: a failure is recorded by the portal's own answer later."""
        real = self.profile != SUBSTITUTE
        name = self.profile if real else "data_science_python_lab"
        text = read(portal_run.KIT / "lab_profiles" / f"{name}.md").decode()
        rubric = read(portal_run.KIT / "stage3_synthesizer.md").decode()
        strong = find(self.concepts, [("Title and instructions of the week", self.title + "\n" + self.typed)], .8)
        weak = find(self.concepts, [*((f"Lab manual, page {n}", p) for n, p in enumerate(self.pages, 1)), *self.materials], .6)
        best = {}
        for concept in (*strong, *weak):
            before = best.setdefault(concept["name"], concept)
            if before is not concept:
                before["place"] = f"{before['place']}, {concept['place']}"[:300]
        self.topics = list(best.values())
        parts = chunks(self.pages, self.typed, self.materials, text if real else None, rubric, name)
        self.shown = {c["content"].strip() for c in parts if c["shown"]}
        sent = [{k: v for k, v in c.items() if k != "shown"} for c in parts]
        answer = link.ask("prepare", dict(workId=self.work, profile=self.profile, concepts=self.topics, chunks=sent, facts=facts(
            text, self.concepts, f"Course profile {name} ({portal_run.KIT.name})", outcomes=real)))
        if answer["vector"] != "OK":
            return
        self.model = answer["model"]
        missing = [sent[i] for i in answer["missing"]]
        for start in range(0, len(missing), 48):
            part = missing[start:start + 48]
            vectors = embed(client, self.model, [f"{c['label']}\n{c['content']}" for c in part])
            link.ask("vectors", dict(workId=self.work, chunks=[dict(c, vector=v) for c, v in zip(part, vectors)]))
        log.info("stage=knowledge parts=%d new=%d", len(sent), len(missing))
        if VERSION == "0.4" and self.materials:  # once for the whole week, before the first student
            try:
                self.notes = course_notes.by_question(course_notes.retriever(client, self.model, link, self.work), questions(self.pages, self.experiments))
            except (NoAnswer, Halt, Review, ValueError, KeyError, TypeError) as exc:  # only the hints need it
                log.info("stage=notes_failed reason=%s", type(exc).__name__)

    # ---- the text of the record ----

    def transcribe(self, student, worker):
        if not isinstance(worker, QuickPages):
            return super().transcribe(student, worker)
        worker.page = 0
        portal_run._process(self.name, portal_run.PROMPTS, {student.sid: "ingested"}, worker, False, self.base, PAGE_TIMEOUT, True,
                            renderer=worker.ahead, views=with_halves)

    def record_pdf(self, student):
        entry, = [f for f in load_json(read(self.out / student.sid / "ingest.json"))["files"] if f["path"].lower().endswith(".pdf")]
        return entry

    def fetch(self, student, link, settings):
        """Put the stored pages of exactly this file where the OCR looks for its own earlier result. It checks them again itself."""
        pdf, out = self.record_pdf(student), self.out / student.sid
        try:
            stored = link.ask("find-record", dict(workId=self.work, studentId=student.sid, contentSha=pdf["sha256"], configSha=fingerprint(settings)))["pages"]
        except NoAnswer:
            return 0
        if len(stored) != pdf["pages"]:
            return 0
        key = fingerprint([pdf["sha256"], settings])
        save(out / "ocr.json", dict(key=key, pdf_sha256=pdf["sha256"], settings=settings, page_count=pdf["pages"],
                                    pages=[dict(json.loads(p["meta"]), text=p["text"]) for p in stored]), True)
        return len(reusable(out / "ocr.json", key, pdf["pages"]))

    def keep(self, student, link, settings):
        """Store the text in the portal. The evaluation goes on without it when that fails."""
        out = self.out / student.sid
        if not (out / "ocr.json").is_file():
            return "FAILED"
        ocr = load_json(read(out / "ocr.json"))
        pages = [dict(page=p["page"], state=STATES.get(p["status"], "UNREAD"), text=p["text"], meta=json.dumps({k: v for k, v in p.items() if k != "text"}))
                 for p in ocr["pages"]]
        try:
            link.ask("save-record", dict(workId=self.work, studentId=student.sid, contentSha=ocr["pdf_sha256"], configSha=fingerprint(settings),
                                         settings=json.dumps(settings, sort_keys=True), model=str(settings["engine"].get("model", "PaddleOCR-VL"))[:100], pages=pages))
        except NoAnswer:
            log.info("stage=record_not_stored")
        return "UNREAD" if all(p["state"] == "UNREAD" for p in pages) else "PARTIAL" if any(p["state"] == "UNREAD" for p in pages) else "OK"

    # ---- the context of one submission ----

    def look_up(self, student, link, client):
        trace, out = self.traces[student.sid], self.out / student.sid
        if not (out / "transcription.json").is_file():
            return  # the evaluation says that there is no text
        record = load_json(read(out / "ingest.json"))
        submission = load(self.base / "input" / self.name / student.sid, record)
        trace.code = [dict(name=n, language=language(n), lines=c) for n, c in submission.files.items()] \
            + [dict(name=n, language="Jupyter notebook", cells=len(c)) for n, c in submission.cells.items()]
        trace.add("ExtractSourceCode", "OK" if trace.code else "EMPTY", files=len(trace.code))
        pages = [(f"record page {s['pages'][0]}", s["text"]) for s in load_json(read(out / "transcription.json"))["sections"] if s["text"] != "[illegible]"]
        code = [*submission.texts.items(), *((f"{n} cell {i}", text) for (n, i), (_, text) in submission.sources.items())]
        concepts = find(self.concepts, [*code, *pages], .6)
        written = "\n".join(t for _, t in pages).strip()[:QUERY]
        questions = [q for q in (f"{self.title}. {', '.join(c['name'] for c in self.topics)}", written) if q.strip(" .")]
        start, vectors = time.monotonic(), []
        if self.model:
            try:
                vectors = embed(client, self.model, questions)
            except (Halt, Review, ValueError):
                log.info("stage=embedding_failed")
        trace.add("PrepareEvaluationQuery", "OK" if vectors else "NO_VECTORS", start, questions=len(questions), concepts=len(concepts))
        start = time.monotonic()
        try:
            found = link.ask("context", dict(workId=self.work, studentId=student.sid, profile=self.profile, concepts=concepts, vectors=vectors))
        except NoAnswer:
            trace.add("RetrieveContext", "FAILED", start)
            raise
        items = found["items"]
        trace.add("RetrieveVectorContext", found["vectorState"], found=sum(i["kind"] == "KNOWLEDGE" for i in items))
        trace.add("RetrieveGraphContext", found["graphState"], found=sum(i["kind"] == "RELATION" for i in items))
        trace.add("FuseEvaluationContext", "OK" if items else "EMPTY", start, found=len(items), earlier=len(found["earlier"]))
        trace.context = Context(self.assignment, found, self.shown)

    def evaluate(self, student, client, guard):
        trace, out = self.traces[student.sid], self.out / student.sid
        if self.batch is None:
            self.batch = READINGS[VERSION](self.name, portal_run.PROMPTS, self.base, client, guard)
            self.batch.started = client.placed is not None
            self.batch.notes, self.batch.concepts = self.notes, self.concepts
        self.batch.keep = self.steps
        if trace.context:
            self.batch.contexts[student.sid] = trace.context
        start = time.monotonic()
        super().evaluate(student, client, guard)
        if self.steps:
            flow.forget(self.steps)  # this student is finished
        result, advice = student.done["evaluation"], []
        if result and VERSION == "0.4":
            advice = load_json(read(out / "state.json"))["hints"]
            result["student_view"]["next_steps"] += [h["text"] for h in advice]
        trace.add("QwenEvaluation", "OK" if result else "NEEDS_REVIEW", start)
        places = evidence(result) if result else []
        if result:
            trace.add("ValidateEvaluationOutput", "OK")
            trace.add("EvidenceVerification", "OK" if all(d["evidence"] for d in places) else "INCOMPLETE",
                      found=len({e["id"] for d in places for e in d["evidence"]}))
            trace.add("GenerateEvaluationReport", "OK")
        student.done["context"] = dict(
            version=VERSION, model=client.model, ocr=trace.ocr, code=trace.code, steps=trace.steps, evidence=places,
            use=trace.context.used() if trace.context else None, **(dict(hints=advice) if advice else {}),
            configVersion=f"v0 {VERSION}, kit {portal_run.KIT.name}, " + fingerprint(
                [RULES, self.concepts, load_json(read(out / "ingest.json"))["kit_hashes"], options()["model"]])[:10])


def settings_of(job):
    config = json.loads((job / "config.json").read_text())
    if config.get("evaluator") != "V0":
        raise ValueError("This job is not for v0")
    return {item["workId"]: item for item in config["assignments"]}


def read_records(queue, engine, link, wait, times):
    """Every page of every record as text. OCR starts only for pages that the portal does not have."""
    worker = Pages(engine()) if VERSION == "0.1" else QuickPages(engine())
    settings = reading_settings(worker, source=SOURCE)
    try:
        known = {}
        for week, student in queue:
            week.traces[student.sid] = trace = Trace()
            trace.context, trace.code, trace.ocr = None, [], dict(state="UNKNOWN", reused=False, pages=week.record_pdf(student)["pages"], reusedPages=0)
            trace.add("LoadSubmission", "OK")
            trace.add("ValidateInputs", "OK")
            known[week, student] = week.fetch(student, link, settings)
        if any(known[w, s] < w.record_pdf(s)["pages"] for w, s in queue):
            with times.during("gpu_wait"):
                wait()
        for week, student in queue:
            trace, count = week.traces[student.sid], week.record_pdf(student)["pages"]
            start, reused = time.monotonic(), known[week, student]
            with times.student(student.work, student.sid), times.during("ocr") as part:
                week.transcribe(student, worker)
                if reused == count:
                    part["result"] = "reused"
            state = "OK" if reused == count else week.keep(student, link, settings)
            trace.ocr.update(state=state, reused=reused == count, reusedPages=reused, engine=str(settings["engine"].get("model", "PaddleOCR-VL")))
            trace.add("LoadOrReuseOCR", "REUSED" if reused == count else state, start, pages=count)
    finally:
        worker.close(force=True)
        if VERSION != "0.1":
            worker.ahead.close()


def run(job, engine=PaddleEngine, client=None, guard=gpu_guard, wait=portal_run.wait_for_gpu, link=None):
    selected = settings_of(job)
    client, link = client or (TextOnly if VERSION == "0.1" else OneWindow)(options()["model"]), link or Link(job)
    times = timeline.current = timeline.Timeline(job)
    finished = Finished()
    weeks, queue = [], []

    def store_course_text():
        with times.during("knowledge"):
            for week in weeks:
                if week.accepted:
                    try:
                        week.prepare(link, client)
                    except (NoAnswer, Halt, Review, ValueError) as exc:
                        week.model = None
                        log.info("stage=knowledge_failed reason=%s", type(exc).__name__)

    def search_course():
        for number, (week, student) in enumerate(queue, 1):
            log.info("stage=context current=%d total=%d", number, len(queue))
            with times.student(student.work, student.sid), times.during("context") as part:
                try:
                    week.look_up(student, link, client)
                except (NoAnswer, OSError, ValueError):
                    part["result"] = "failed"

    def evaluate():
        with times.during("gpu_wait"):
            wait()
        for number, (week, student) in enumerate(queue, 1):
            log.info("stage=submission current=%d total=%d", number, len(queue))
            with times.student(student.work, student.sid), times.during("evaluation") as part:
                if finished.take(week, student, client.model):
                    part["result"] = "reused"
                else:
                    week.steps = finished.steps() if VERSION == "0.4" else None
                    week.evaluate(student, client, guard)
                    finished.keep(student)
            log.info("row=%d status=%s", number, student.done["status"])
        client.release()
    steps = dict(store_course_text=store_course_text, read_records=lambda: read_records(queue, engine, link, wait, times), search_course=search_course, evaluate_students=evaluate)
    with tempfile.TemporaryDirectory(dir=job) as scratch, open(os.devnull, "w") as sink, redirect_stdout(sink):
        scratch = Path(scratch)
        with times.during("prepare"):
            batches = portal_run.prepare_export(job / "input.zip", scratch / "inbox")
        if set(selected) != {b["work_id"] for b in batches}:
            raise ValueError("Assignment selection differs from the export")
        weeks += [ContextWeek(scratch / f"v0-{b['work_id']}", b, scratch / "inbox" / b["folder"], selected[b["work_id"]]) for b in batches]
        queue += [(week, student) for week in weeks for student in week.accepted.values()]
        try:
            if queue and VERSION == "0.4":
                flow.job(steps)
            elif queue:
                for step in steps.values():
                    step()
        except Halt as exc:
            log.error("stage=gpu failure=%s", exc)  # fixed sentences, never student text
            for _, student in queue:
                if student.done is None:
                    student.finish("FAILED", BUSY)
        results = [student.done for week in weeks for student in week.students]
        for done in results:
            rename(done)
    pending = job / "result.tmp"
    pending.write_text(json.dumps(dict(evaluator="V0", evaluatorVersion=VERSION, results=results), allow_nan=False))
    pending.replace(job / "result.json")
    finished.clear()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", type=Path)
    job = parser.parse_args().job.resolve()
    os.umask(0o077)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    log.addHandler(logging.FileHandler(job / "diagnostics.log"))
    log.setLevel(logging.INFO)
    # v0 always marks with V2.2, whatever settings.json says about V2.
    portal_run.KIT = kit_folder(KIT)
    portal_run.PROMPTS = portal_run.KIT / "prompts"
    try:
        run(job)
    except Exception as exc:
        # Never a message or a traceback: they can hold student text.
        log.error("stage=worker failure=%s", type(exc).__name__)
        sys.exit("v0 could not process this job.")


if __name__ == "__main__":
    main()
