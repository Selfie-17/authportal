"""Outbound RGUKT workstation agent. Set RGUKT_PORTAL_URL and RGUKT_WORKER_TOKEN."""
import argparse
from collections import Counter
import json
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

import requests

WORKER = Path(__file__).resolve().with_name("portal_worker.py")
MAX_BYTES = 2 * 1024**3
HEARTBEAT = 60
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
        self.config = {"assignments": claim["assignments"]}
        self.stop = threading.Event()
        self.last_ack = time.monotonic()

    def post(self, action, payload=None):
        return self.portal.post(self.prefix + action, self.lease, payload)

    def active(self):
        return not self.stop.is_set() and time.monotonic() - self.last_ack < STALE

    def heartbeat(self):
        while not self.stop.wait(HEARTBEAT) and self.active():
            try:
                with self.post("heartbeat"):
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

    def analyse(self, folder):
        (folder / "config.json").write_text(json.dumps(self.config), encoding="utf-8")
        self.download(folder / "input.zip")
        # Keep portal credentials out of OCR, Poppler and evaluator subprocesses.
        env = {k: os.environ[k] for k in ("PATH", "HOME", "LANG", "LC_ALL") if k in os.environ}
        # Only forward the worker's dedicated log. Its other streams can contain
        # student data or raw validation failures.
        with (folder / "diagnostics.log").open("w+", encoding="utf-8") as events, subprocess.Popen(
                [sys.executable, str(WORKER), str(folder)], env=env, stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as child:
            def forward_events():
                for event in events:
                    print(event.rstrip(), flush=True)

            try:
                while child.poll() is None and self.active():
                    forward_events()
                    self.stop.wait(2)
            finally:
                if child.poll() is None:
                    child.terminate()
                    try:
                        child.wait(5)
                    except subprocess.TimeoutExpired:
                        child.kill()
                forward_events()
            if child.returncode != 0:
                raise ValueError("Worker failed")
        data = json.loads((folder / "result.json").read_text(encoding="utf-8"))
        if not isinstance(data["results"], list):
            raise ValueError("Missing results")
        return {"results": data["results"]}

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
                    with self.post("fail"):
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
                        print(f"Results delivered: drafts={counts['DRAFT']} skipped={counts['SKIPPED']} "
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
    while True:
        try:
            claim = portal.claim()
            if claim:
                print("Processing evaluation", flush=True)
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
