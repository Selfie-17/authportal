"""When each part of a portal job happened, for the time report of the administrator who started it.

Only numbers and fixed words go in: never student text, file names, or the wording of a failed check.
A fault here must never stop an evaluation, so nothing is raised to the caller.
"""
from contextlib import contextmanager
import json
from pathlib import Path
import time

NAME = "timing.json"
LIMIT = 5000  # events of one student
MAX_BYTES = 8_000_000


def result_of(entry):
    """One fixed word for how a model call of V2 ended, from its private log entry."""
    if entry["result"] != "failed_checks":
        return entry["result"]
    if entry.get("done_reason") not in (None, "stop"):
        return "stopped_early"
    return "not_json" if entry.get("errors") == ["The answer was not valid JSON."] else "failed_checks"


class Timeline:
    def __init__(self, folder=None):
        self.path = folder and Path(folder) / NAME
        self.steps, self.students = [], {}
        self.events = self.steps  # where the next event goes
        self.started = self.now()

    @staticmethod
    def now():
        return int(time.time() * 1000)

    @contextmanager
    def student(self, work, sid):
        """Everything that happens inside belongs to this submission."""
        before, self.events = self.events, self.students.setdefault((work, sid), [])
        try:
            yield
        finally:
            self.events = before

    def add(self, step, seconds=0, **details):
        """One thing that has just ended. Details without a value are left out."""
        if len(self.events) >= LIMIT:
            return
        self.events.append(dict(at=self.now() - int(seconds * 1000), step=step, seconds=round(seconds, 1),
                                **{k: v for k, v in details.items() if v is not None}))
        self.save()

    @contextmanager
    def during(self, step, **details):
        """Time a whole part, also when it fails. Put the outcome into the dict that this gives."""
        start = time.monotonic()
        try:
            yield details
        finally:
            self.add(step, time.monotonic() - start, **details)

    def call(self, stage, entry):
        """A model call of V2, from the entry that goes to its private log."""
        self.add("model", entry.get("seconds") or 0, stage=stage, attempt=entry["attempt"] + 1, load=entry.get("load_seconds"),
                 input=entry.get("prompt_eval_count"), output=entry.get("eval_count"), result=result_of(entry),
                 problems=len(entry.get("errors") or []) or None)

    def save(self):
        if not self.path:
            return
        try:
            pending = self.path.with_suffix(".tmp")
            pending.write_text(json.dumps(dict(startedMs=self.started, endedMs=self.now(), steps=self.steps, students=[
                dict(workId=work, studentId=sid, events=events) for (work, sid), events in self.students.items()])))
            pending.replace(self.path)
        except (OSError, TypeError, ValueError):
            pass


def load(folder):
    """The saved times, or None. A job without them is still a good job."""
    try:
        path = Path(folder) / NAME
        if path.stat().st_size > MAX_BYTES:
            return None
        value = json.loads(path.read_text(encoding="utf-8"))
        return value if isinstance(value, dict) else None
    except (OSError, ValueError):
        return None


# The job that this process works on. Outside a portal job nothing is saved.
current = Timeline()
