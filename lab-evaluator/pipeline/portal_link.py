"""Questions to the portal from inside an evaluation.

This program has no key and no address of the portal. It writes ask-N.json into the job folder; analyser/portal_agent.py
sends it with the lease of the job and writes answer-N.json. A question that fails never stops the evaluation by itself.
"""
import json
import time


class NoAnswer(Exception):
    """The portal did not answer or refused. The words are fixed and hold no student text."""


class Link:
    def __init__(self, folder, timeout=150, pause=.05):
        self.folder, self.timeout, self.pause, self.number = folder, timeout, pause, 0

    def ask(self, action, payload):
        self.number += 1
        question, answer = (self.folder / f"{kind}-{self.number}.json" for kind in ("ask", "answer"))
        pending = self.folder / "ask.tmp"
        pending.write_text(json.dumps(dict(action=action, payload=payload), allow_nan=False), encoding="utf-8")
        pending.replace(question)
        deadline = time.monotonic() + self.timeout
        while not answer.exists():
            if time.monotonic() >= deadline:
                question.unlink(missing_ok=True)
                raise NoAnswer("The portal did not answer in time.")
            time.sleep(self.pause)
        found = json.loads(answer.read_text(encoding="utf-8"))
        answer.unlink()
        if not found["ok"]:
            raise NoAnswer(f"The portal refused the question ({found['reason']}).")
        return found["value"]
