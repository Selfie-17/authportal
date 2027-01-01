"""Synthetic workstation tests. No portal, Ollama, or mail connections."""
import io
import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

import requests

import timeline
from portal_agent import Job, Portal, Rejected

TOKEN = "x" * 32
CLAIM = dict(id="job-1", lease="samplelease", assignments=[{"workId": 7}])
ARCHIVE = (Path(__file__).parent / "portal-fixture.zip").read_bytes()


def reply(code=200, content=b"", length=None):
    response = MagicMock()
    response.__enter__.return_value = response
    response.status_code = code
    response.headers = {"Content-Length": str(len(content) if length is None else length)}
    response.iter_content.return_value = [content]
    response.json.return_value = CLAIM
    return response


class TimelineTests(unittest.TestCase):
    def test_only_fixed_words_leave_the_private_log(self):
        with tempfile.TemporaryDirectory() as d:
            times = timeline.Timeline(d)
            with self.assertRaises(ValueError), times.student(7, "S1"), times.during("evaluation"):
                times.call("evaluator", dict(attempt=0, seconds=3.21, load_seconds=1, eval_count=50, done_reason="stop",
                                             result="failed_checks", errors=["private words", "more"]))
                times.call("evaluator", dict(attempt=1, seconds=2, done_reason="length", result="failed_checks", errors=["x"]))
                times.call("evaluator", dict(attempt=2, seconds=2, done_reason="stop", result="failed_checks", errors=["The answer was not valid JSON."]))
                raise ValueError("private")
            times.add("gpu_wait", 2)
            saved = timeline.load(d)
            self.assertNotIn("private", json.dumps(saved))
            events = saved["students"][0]["events"]
            self.assertEqual([(e["step"], e.get("attempt"), e.get("result"), e.get("problems")) for e in events],
                             [("model", 1, "failed_checks", 2), ("model", 2, "stopped_early", 1), ("model", 3, "not_json", 1), ("evaluation", None, None, None)])
            self.assertEqual((events[0]["seconds"], events[0]["load"], events[0]["output"]), (3.2, 1, 50))
            self.assertEqual([s["step"] for s in saved["steps"]], ["gpu_wait"])

    def test_broken_times_are_no_fault_of_the_job(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertIsNone(timeline.load(d))
            (Path(d) / "timing.json").write_text("[1")
            self.assertIsNone(timeline.load(d))
        timeline.Timeline(Path(d) / "gone").add("ocr", 1)


class AgentTests(unittest.TestCase):
    def setUp(self):
        self.portal = Portal("https://example.invalid", TOKEN)
        self.job = Job(self.portal, CLAIM)
        mock = patch("requests.Session.post")
        self.post = mock.start()
        self.addCleanup(mock.stop)

    def test_invalid_configuration(self):
        for host in ["http://example.invalid", "https://name@host", "file:///tmp", "http://localhost.attacker.invalid"]:
            with self.assertRaises(ValueError):
                Portal(host, TOKEN)
        with self.assertRaises(ValueError):
            Portal("http://localhost:8080", "x")

    def test_the_stages_of_v3_are_passed_on_and_other_lines_are_not(self):
        job = Job.__new__(Job)
        job.progress = None
        for stage in ("code_analysis", "question_checks", "scoring"):
            job.track(f"stage={stage}")
            job.track("stage=private words")
            self.assertEqual(job.progress, dict(stage=stage, current=0, total=0))

    def test_no_redirect_or_empty_claim(self):
        self.post.side_effect = [reply(302), reply(204)]
        with self.assertRaises(Rejected):
            self.portal.claim()
        self.assertIsNone(self.portal.claim())
        self.assertFalse(self.post.call_args.kwargs["allow_redirects"])

    def test_delivery(self):
        self.post.side_effect = [reply(), reply(content=ARCHIVE), reply(204)]
        job = Job(self.portal, self.portal.claim())
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "worker.py"
            path.write_text("""import os, sys, json
from pathlib import Path
root = Path(sys.argv[1])
assert 'RGUKT_WORKER_TOKEN' not in os.environ
assert (root/'input.zip').is_file()
assert json.loads((root/'config.json').read_text()) == {'assignments':[{'workId':7}]}
print("private output", flush=True)
print("private stderr", file=sys.stderr)
(root/'diagnostics.log').write_text("row=1 status=FAILED")
(root/'result.json').write_text('{"results":[{"workId":7,"status":"FAILED"}], "irrelevant":42}')
""")
            with patch("portal_agent.WORKER", path), patch.dict("os.environ", RGUKT_WORKER_TOKEN=TOKEN):
                with patch("sys.stdout", new_callable=io.StringIO) as output:
                    self.assertTrue(job.run())
                self.assertIn("row=1 status=FAILED", output.getvalue())
                self.assertIn("drafts=0 skipped=0 failed=1", output.getvalue())
                self.assertNotIn("private", output.getvalue())
        self.assertEqual(self.post.call_args.kwargs["json"], {"evaluator": "V1", "results": [{"workId":7,"status":"FAILED"}]})
        self.assertEqual(self.post.call_args.kwargs["headers"]["X-Job-Lease"], "samplelease")
        self.assertEqual(self.post.call_args.kwargs["headers"]["X-Worker-Token"], TOKEN)
        self.assertTrue(self.post.call_args.args[0].endswith("/job-1/complete"))

    def test_the_times_go_with_the_results_and_with_a_failure(self):
        for code, action in ((0, "complete"), (1, "fail")):
            self.post.reset_mock()
            self.post.side_effect = [reply(content=ARCHIVE), reply(204)]
            job = Job(self.portal, CLAIM)
            with tempfile.TemporaryDirectory() as d:
                path = Path(d) / "worker.py"
                path.write_text("""import sys
from pathlib import Path
root = Path(sys.argv[1])
(root/'timing.json').write_text('{"steps":[{"at":5,"step":"prepare"}],"students":[]}')
(root/'result.json').write_text('{"results":[]}')
sys.exit(%d)
""" % code)
                with patch("portal_agent.WORKER", path), patch("sys.stdout", new_callable=io.StringIO):
                    self.assertEqual(job.run(), code == 0)
            self.assertTrue(self.post.call_args.args[0].endswith(action))
            self.assertEqual([s["step"] for s in self.post.call_args.kwargs["json"]["timing"]["steps"]], ["download", "prepare"])

    def test_forced_run_does_not_reuse_answers(self):
        from portal_agent import CACHE
        for claim, shared in ((CLAIM, True), (dict(CLAIM, fresh=False), True), (dict(CLAIM, fresh=True), False)):
            self.post.side_effect = lambda *a, **k: reply(content=ARCHIVE)
            with tempfile.TemporaryDirectory() as folder, patch("portal_agent.subprocess.Popen") as process:
                process.return_value.__enter__.return_value.poll.return_value = 0
                process.return_value.__enter__.return_value.returncode = 0
                (Path(folder) / "result.json").write_text('{"results":[]}')
                Job(self.portal, claim).analyse(Path(folder))
                used = process.call_args.kwargs["env"]["RGUKT_REVIEW_CACHE"]
            self.assertEqual(used == str(CACHE), shared)
            self.assertNotIn("RGUKT_PARTIAL_REPORTS", process.call_args.kwargs["env"])
            self.assertEqual(used == str(CACHE / "job-job-1"), not shared)

    def test_a_paused_job_stops_soon_and_a_forced_run_keeps_its_answers_until_it_ends(self):
        for paused in (True, False):
            with self.subTest(paused=paused), tempfile.TemporaryDirectory() as d:
                cache, path = Path(d) / "cache", Path(d) / "worker.py"
                path.write_text("""import os, sys, time
from pathlib import Path
kept = Path(os.environ['RGUKT_REVIEW_CACHE']); kept.mkdir(parents=True); (kept/'review-one').write_text('finished student')
%s
(Path(sys.argv[1])/'result.json').write_text('{"results":[]}')
""" % ("time.sleep(60)" if paused else ""))
                calls = []

                def answer(url, **more):
                    calls.append(url.rsplit("/", 1)[1])
                    return reply(content=ARCHIVE) if url.endswith("download") else reply(409 if url.endswith("heartbeat") else 204)
                self.post.side_effect = answer
                with patch("portal_agent.CACHE", cache), patch("portal_agent.WORKER", path), patch("portal_agent.HEARTBEAT", 1 if paused else 30), \
                        patch("sys.stdout", new_callable=io.StringIO):
                    started = time.monotonic()
                    self.assertEqual(Job(self.portal, dict(CLAIM, fresh=True)).run(), not paused)
                self.assertLess(time.monotonic() - started, 15)
                self.assertEqual((cache / "job-job-1/review-one").is_file(), paused)
                # A paused job has not failed: the portal hears nothing more about it.
                self.assertEqual([c for c in calls if c != "heartbeat"], ["download"] if paused else ["download", "complete"])

    def test_only_the_selected_evaluator_runs(self):
        def attempt(claim, answer, python=Path("/bin/true")):
            self.post.side_effect = lambda *a, **k: reply(content=ARCHIVE)
            with tempfile.TemporaryDirectory() as folder, patch("portal_agent.subprocess.Popen") as process, \
                    patch("portal_agent.PYTHON_V2", python):
                process.return_value.__enter__.return_value.poll.return_value = 0
                process.return_value.__enter__.return_value.returncode = 0
                (Path(folder) / "result.json").write_text(json.dumps(answer))
                try:
                    result = Job(self.portal, claim).analyse(Path(folder))
                except ValueError:
                    result = None
                config = Path(folder) / "config.json"
                return process, result, json.loads(config.read_text()) if config.is_file() else None

        v2 = dict(CLAIM, evaluator="V2")
        process, result, config = attempt(v2, dict(evaluator="V2", results=[]))
        self.assertEqual(Path(process.call_args.args[0][1]).parts[-2:], ("lab-evaluator", "portal_run.py"))
        self.assertEqual((result, config["evaluator"]), (dict(evaluator="V2", results=[]), "V2"))
        exact = dict(evaluator="V2", evaluatorVersion="2.1", results=[])
        self.assertEqual(attempt(v2, dict(exact, private="no"))[1], exact)  # which V2 it was goes to the portal as well
        process, result, config = attempt(dict(CLAIM, evaluator="V1"), dict(results=[]))
        self.assertEqual(Path(process.call_args.args[0][1]).name, "portal_worker.py")
        self.assertEqual((result["evaluator"], "evaluator" in config), ("V1", False))
        read = dict(model="m", pages=[dict(page=1, status="ok", text="a")])
        process, result, config = attempt(dict(CLAIM, evaluator="V3", extraction=read), dict(evaluator="V3", evaluatorVersion="3", results=[]))
        self.assertEqual(Path(process.call_args.args[0][1]).name, "portal_run_v3.py")
        self.assertEqual((config["extraction"], result["evaluatorVersion"]), (read, "3"))
        self.assertIsNone(attempt(dict(CLAIM, evaluator="V3", extraction=read), dict(evaluator="V2", results=[]))[1])
        process, result, config = attempt(dict(CLAIM, evaluator="V0"), dict(evaluator="V0", evaluatorVersion="0.1", results=[]))
        self.assertEqual(Path(process.call_args.args[0][1]).name, "portal_run_v0.py")
        self.assertEqual((config["evaluator"], result["evaluatorVersion"]), ("V0", "0.1"))
        self.assertIsNone(attempt(dict(CLAIM, evaluator="V0"), dict(evaluator="V2", results=[]))[1])
        # A V1 answer never counts as V2. A missing or unknown version starts nothing.
        self.assertIsNone(attempt(v2, dict(results=[]))[1])
        for claim, python in ((v2, Path("/nonexistent/python")), (dict(CLAIM, evaluator="V4"), Path("/bin/true"))):
            process, result, _ = attempt(claim, dict(results=[]), python)
            self.assertIsNone(result)
            process.assert_not_called()

    def test_only_the_known_questions_of_v0_reach_the_portal(self):
        job = Job(self.portal, dict(CLAIM, evaluator="V0"))
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)

            def ask(number, content, job=job):
                (folder / f"ask-{number}.json").write_text(content if isinstance(content, str) else json.dumps(content))
                job.answer(folder)
                answer = folder / f"answer-{number}.json"
                return json.loads(answer.read_text()) if answer.exists() else None

            self.post.side_effect = lambda *a, **k: reply()
            self.assertEqual(ask(1, dict(action="context", payload=dict(workId=7))), dict(ok=True, value=CLAIM))
            sent = self.post.call_args
            self.assertTrue(sent.args[0].endswith("/api/analysis-worker/job-1/v0/context"))
            self.assertIn("samplelease", json.dumps(sent.kwargs["headers"]))
            self.assertEqual(sorted(p.name for p in folder.iterdir()), ["answer-1.json"])
            count = self.post.call_count
            for n, wrong in enumerate((dict(action="../complete", payload={}), dict(action="claim", payload={}), dict(payload={}), "no JSON"), 2):
                self.assertFalse(ask(n, wrong)["ok"])
            self.assertEqual(self.post.call_count, count)  # nothing was sent
            self.post.side_effect = lambda *a, **k: reply(409)
            self.assertEqual(ask(9, dict(action="context", payload={})), dict(ok=False, reason="HTTP 409"))
            # The other evaluators have no questions.
            self.assertIsNone(ask(10, dict(action="context", payload={}), Job(self.portal, dict(CLAIM, evaluator="V2"))))
            job.track("stage=context current=3 total=9")
            self.assertEqual(job.progress, dict(stage="context", current=3, total=9))

    def test_truncated_archive(self):
        self.post.side_effect = [reply(content=ARCHIVE, length=len(ARCHIVE)+1), reply(204)]
        self.assertFalse(self.job.run())
        self.assertTrue(self.post.call_args.args[0].endswith("/job-1/fail"))

    def test_ambiguous_completion(self):
        self.post.side_effect = [requests.Timeout(), reply(409)]
        with patch.object(self.job, "analyse", return_value={"results":[]}), patch.object(self.job.stop, "wait", return_value=False), patch.object(self.job,"heartbeat"):
            self.assertFalse(self.job.run())
        self.assertEqual([item.args[0].split("/")[-1] for item in self.post.call_args_list], ["complete", "complete"])

    def test_expired_lease(self):
        self.post.return_value = reply(409)
        with patch.object(self.job.stop, "wait", return_value=False):
            self.job.heartbeat()
        self.assertFalse(self.job.active())


if __name__=="__main__":
    unittest.main()
