"""Outbound RGUKT workstation agent. Set RGUKT_PORTAL_URL and RGUKT_WORKER_TOKEN."""
import argparse
from collections import Counter
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

from review_cache import TTL, expire
import timeline

import requests

CACHE = Path.home() / ".cache/rgukt-evaluator"
WORKER = Path(__file__).resolve().with_name("portal_worker.py")
# V2 needs PaddleOCR, which lives in its own Python environment.
WORKER_V2 = Path(__file__).resolve().parents[1] / "lab-evaluator/portal_run.py"
WORKER_V0 = WORKER_V2.with_name("portal_run_v0.py")  # PaddleOCR reads, Qwen evaluates with course knowledge. The same Python.
# What the evaluator of v0 may ask the portal. It has no key and no address: it writes a file, and this program asks for it.
QUESTIONS = {"find-record", "save-record", "prepare", "vectors", "search", "context"}
WORKER_V3 = WORKER_V2.with_name("portal_run_v3.py")  # Gemini has read the record already. The same Python, without OCR.
PYTHON_V2 = Path(os.getenv("RGUKT_V2_PYTHON") or Path.home() / "Report-Analyser/.venv-paddle18/bin/python")
MAX_BYTES = 2 * 1024**3
HEARTBEAT = 15
# Stop local work before the portal's 10-minute lease can be reclaimed.
STALE = 510


class Rejected(Exception):
    def __init__(self, status):
        self.status = status


class Portal:
    def __init__(self, url, token):
        parsed = urlsplit(url)
        local = parsed.hostname in {"localhost", "127.0.0.1", "::1"}
        if (not parsed.hostname or parsed.username is not None or parsed.query or parsed.fragment
                or "\\" in url or any(c.isspace() for c in url)
                or not (parsed.scheme == "https" or (local and parsed.scheme == "http"))):
            raise ValueError("Use an HTTPS portal URL or HTTP loopback")
        if not re.fullmatch(r"[!-~]{32,}", token):
            raise ValueError("Missing or invalid worker token")
        self.base = url.rstrip("/") + "/api/analysis-worker/"
        self.token = token

    @contextmanager
    def post(self, path, lease=None, payload=None):
        headers = {"X-Worker-Token": self.token, "Accept-Encoding": "identity"}
        if lease:
            headers["X-Job-Lease"] = lease
        with requests.Session() as session:
            session.trust_env = False
            with session.post(self.base + path, headers=headers, json=payload,
                              timeout=(10, 90), stream=True, allow_redirects=False) as response:
                if not 200 <= response.status_code < 300:
                    raise Rejected(response.status_code)
                yield response

    def claim(self):
        with self.post("claim") as response:
            if response.status_code == 204:
                return None
            job = response.json()
            if (not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", str(job["id"]))
                    or not re.fullmatch(r"[!-~]+", job["lease"]) or not job["assignments"]):
                raise ValueError("Malformed job")
            return job


class Job:
    def __init__(self, portal, claim):
        self.portal = portal
        self.prefix = str(claim["id"]) + "/"
        self.lease = claim["lease"]
        self.progress = None
        self.times = None  # when each part happened, for the time report
        self.config = {"assignments": claim["assignments"]}
        self.evaluator = claim.get("evaluator") or "V1"
        if self.evaluator != "V1":
            self.config["evaluator"] = self.evaluator
        if self.evaluator == "V3":
            self.config["extraction"] = claim["extraction"]
        self.fresh = claim.get("fresh") is True
        # A forced re-run must not reuse earlier model answers. Its own stay until it ends, so that it can go on after a pause.
        # Verified OCR text is always reused.
        self.answers = CACHE / ("job-" + str(claim["id"])) if self.fresh else CACHE
        self.stop = threading.Event()
        self.last_ack = time.monotonic()

    def post(self, action, payload=None):
        return self.portal.post(self.prefix + action, self.lease, payload)

    def active(self):
        return not self.stop.is_set() and time.monotonic() - self.last_ack < STALE

    def heartbeat(self):
        while not self.stop.wait(HEARTBEAT) and self.active():
            try:
                with self.post("heartbeat", self.progress):
                    self.last_ack = time.monotonic()
            except Rejected as exc:
                if 400 <= exc.status < 500 and exc.status not in (408, 429):
                    self.stop.set()
            except requests.RequestException:
                pass  # The next heartbeat retries while the lease is valid.

    def download(self, path):
        with self.post("download") as response, path.open("wb") as target:
            length = int(response.headers.get("Content-Length", -1))
            if length > MAX_BYTES:
                raise ValueError("Oversized archive")
            for chunk in response.iter_content(1024 * 1024):
                if not self.active() or target.tell() + len(chunk) > MAX_BYTES:
                    raise ValueError("Interrupted transfer")
                target.write(chunk)
            if length >= 0 and length != target.tell():
                raise ValueError("Truncated archive")
        if not zipfile.is_zipfile(path):
            raise ValueError("Invalid archive")

    def track(self, line):
        # Only send recognized counters across the portal boundary.
        match = (re.fullmatch(r"stage=(question|verification) question=(\d+) total=(\d+)", line)
                 or re.fullmatch(r"stage=(submission|context) current=(\d+) total=(\d+)", line))
        page = re.fullmatch(r"stage=transcription page=(\d+)", line)
        if match:
            self.progress = dict(stage=match[1], current=int(match[2]), total=int(match[3]))
        elif page:
            self.progress = dict(stage="transcription", current=int(page[1]), total=0)
        elif line in ("stage=scoring", "stage=code_analysis", "stage=question_checks"):
            self.progress = dict(stage=line[6:], current=0, total=0)
        elif line.startswith("row=") or line == "stage=whole_submission":
            self.progress = dict(stage="processing", current=0, total=0)

    def command(self, folder):
        """The program of the job's own evaluator. A version that cannot run fails the job. It never falls back."""
        if self.evaluator == "V1":
            return [sys.executable, str(WORKER), str(folder)]
        worker = dict(V0=WORKER_V0, V2=WORKER_V2, V3=WORKER_V3).get(self.evaluator)
        if not worker or not worker.is_file() or not os.access(PYTHON_V2, os.X_OK):
            raise ValueError("Evaluator not available")
        return [str(PYTHON_V2), str(worker), str(folder)]

    def answer(self, folder):
        """Pass the questions of v0 on to the portal, one by one, and write each answer next to its question."""
        for path in sorted(folder.glob("ask-*.json")):
            if self.evaluator != "V0" or path.is_symlink() or not re.fullmatch(r"ask-\d{1,9}\.json", path.name):
                continue
            try:
                asked = json.loads(path.read_text(encoding="utf-8"))
                if asked["action"] not in QUESTIONS:
                    raise ValueError("Unknown question")
                with self.post("v0/" + asked["action"], asked["payload"]) as response:
                    result = {"ok": True, "value": response.json()}
            except Exception as exc:
                reason = f"HTTP {exc.status}" if isinstance(exc, Rejected) else type(exc).__name__
                print(f"Portal question failed ({reason})", flush=True)
                result = {"ok": False, "reason": reason}
            path.unlink()
            pending = folder / "answer.tmp"
            pending.write_text(json.dumps(result), encoding="utf-8")
            pending.replace(folder / path.name.replace("ask-", "answer-"))

    def analyse(self, folder):
        command = self.command(folder)
        (folder / "config.json").write_text(json.dumps(self.config), encoding="utf-8")
        started = time.monotonic()
        self.download(folder / "input.zip")
        downloaded = dict(at=int((time.time() - (time.monotonic() - started)) * 1000), step="download", seconds=round(time.monotonic() - started, 1))
        # Keep portal credentials out of OCR, Poppler and evaluator subprocesses.
        env = {k: os.environ[k] for k in ("PATH", "HOME", "LANG", "LC_ALL") if k in os.environ}
        # Off unless the workstation's own settings turn it on.
        if os.getenv("RGUKT_PARTIAL_REPORTS") == "1":
            env["RGUKT_PARTIAL_REPORTS"] = "1"
        env["RGUKT_REVIEW_CACHE"] = str(self.answers)
        # Only forward the worker's dedicated log. Its other streams can contain
        # student data or raw validation failures.
        with (folder / "diagnostics.log").open("w+", encoding="utf-8") as events, subprocess.Popen(
                command, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL, start_new_session=True) as child:
            def forward_events():
                for event in events:
                    self.track(event.strip())
                    print(event.rstrip(), flush=True)

            try:
                while child.poll() is None and self.active():
                    forward_events()
                    self.answer(folder)
                    self.stop.wait(.3 if self.evaluator == "V0" else 2)
            finally:
                if child.poll() is None:
                    child.terminate()
                    try:
                        child.wait(5)
                    except subprocess.TimeoutExpired:
                        try:
                            os.killpg(child.pid, signal.SIGKILL)  # with its OCR process, which holds GPU memory
                        except ProcessLookupError:
                            pass
                forward_events()
                self.times = timeline.load(folder)
                if self.times:
                    self.times["steps"] = [downloaded, *self.times.get("steps", [])]
            if child.returncode != 0:
                raise ValueError("Worker failed")
        data = json.loads((folder / "result.json").read_text(encoding="utf-8"))
        if not isinstance(data["results"], list):
            raise ValueError("Missing results")
        if data.get("evaluator", "V1") != self.evaluator:
            raise ValueError("Results of another evaluator")
        version = {"evaluatorVersion": data["evaluatorVersion"]} if data.get("evaluatorVersion") else {}
        return {"evaluator": self.evaluator, **version, "results": data["results"], **self.timing()}

    def timing(self):
        return {"timing": self.times} if self.times else {}

    def run(self):
        thread = threading.Thread(target=self.heartbeat, daemon=True)
        thread.start()
        try:
            try:
                with tempfile.TemporaryDirectory(prefix="rgukt-job-") as root:
                    payload = self.analyse(Path(root))
            except Exception as exc:
                print(f"Evaluation interrupted ({type(exc).__name__})", flush=True)
                if self.active():
                    with self.post("fail", self.timing() or None):
                        pass
                return False
            # Never send a failure after an ambiguous completion. A lost lease
            # is recoverable by the portal, and a finished job must stay finished.
            for delay in (0, 3, 10):
                if self.stop.wait(delay) or not self.active():
                    return False
                try:
                    with self.post("complete", payload):
                        counts = Counter(row.get("status") for row in payload["results"])
                        print(f"Results delivered: drafts={counts['DRAFT']} skipped={counts['SKIPPED'] + counts['NEEDS_REVIEW']} "
                              f"failed={counts['FAILED']}", flush=True)
                        return True
                except Rejected as exc:
                    print(f"Completion rejected (HTTP {exc.status})", flush=True)
                    if exc.status < 500 and exc.status not in (408, 429):
                        return False
                except requests.RequestException as exc:
                    print(f"Completion request failed ({type(exc).__name__})", flush=True)
            return False
        finally:
            if self.fresh and self.active():  # it ended. After a pause the answers wait for the rest of the job
                shutil.rmtree(self.answers, ignore_errors=True)
            self.stop.set()
            thread.join(timeout=1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true", help="Check the queue once and exit")
    args = parser.parse_args()
    try:
        portal = Portal(os.getenv("RGUKT_PORTAL_URL", ""), os.getenv("RGUKT_WORKER_TOKEN", ""))
    except ValueError:
        parser.error("Check RGUKT_PORTAL_URL and RGUKT_WORKER_TOKEN (minimum 32 characters)")
    delay = 10
    next_cleanup = 0
    while True:
        try:
            if time.monotonic() >= next_cleanup:
                if CACHE.is_dir() and not CACHE.is_symlink():
                    expire(CACHE)
                    for old in CACHE.glob("job-*"):  # re-runs that were paused and did not go on
                        if old.is_dir() and not old.is_symlink() and time.time() - old.stat().st_mtime > TTL:
                            shutil.rmtree(old, ignore_errors=True)
                next_cleanup = time.monotonic() + 3600
            claim = portal.claim()
            if claim:
                print(f"Processing evaluation ({claim.get('evaluator') or 'V1'})", flush=True)
                ok = Job(portal, claim).run()
                if not ok:
                    print("Job interrupted or rejected", flush=True)
                if args.once:
                    return int(not ok)
            elif args.once:
                return 0
            delay = 10
            if not claim:
                time.sleep(delay)
        except Exception as exc:
            reason = f"HTTP {exc.status}" if isinstance(exc, Rejected) else type(exc).__name__
            print(f"Portal request failed ({reason}). Check connectivity and worker configuration.", flush=True)
            if args.once:
                return 1
            time.sleep(delay)
            delay = min(delay * 2, 120)


if __name__ == "__main__":
    raise SystemExit(main())
