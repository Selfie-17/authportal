"""Exercise prompt sizing and validation without sending any requests."""
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import timeline
from analyser import EvaluationError, evaluate, infer


class InferenceTests(unittest.TestCase):
    def setUp(self):
        network = patch("requests.Session.post")
        self.post = network.start()
        self.addCleanup(network.stop)
        self.post.return_value.status_code = 200
        self.post.return_value.json.return_value = {
            "message": {"content": "{}"}, "prompt_eval_count": 12524, "done_reason": "stop"
        }

    def test_full_weekly_prompt(self):
        result = infer("model", "s" * 20000, "x" * 27000, {"type": "object"})
        self.assertEqual(result, {})
        body = self.post.call_args.kwargs["json"]
        self.assertEqual(body["options"]["num_ctx"], 32768)
        self.assertEqual(len(body["messages"][1]["content"]), 27000)

    def test_oversized_input_is_rejected_before_inference(self):
        with self.assertLogs("evaluation") as logs, self.assertRaisesRegex(EvaluationError, "Split"):
            infer("model", "s" * 20000, "x" * 120000, {})
        self.post.assert_not_called()
        self.assertIn("prompt_chars=140000", logs.output[0])

    def test_truncation_is_not_graded(self):
        self.post.return_value.json.return_value["done_reason"] = "length"
        with self.assertLogs("evaluation"), self.assertRaisesRegex(EvaluationError, "too long"):
            infer("model", "prompt", "data", {})

    def test_long_reports_get_room_for_the_answer(self):
        for size, stage, context, answer in ((1000, "question", 16384, 6000), (1000, "evaluator", 32768, 12288),
                                             (50000, "evaluator", 32768, 12288), (99000, "evaluator", 49152, 12288),
                                             (103301, "evaluator", 65536, 12288), (130000, "evaluator", 65536, 12288),
                                             (96500, "code_reader", 49152, 12288)):
            with self.subTest(size=size, stage=stage):
                infer("model", "", "x" * size, {"type": "object"}, stage=stage)
                options = self.post.call_args.kwargs["json"]["options"]
                self.assertEqual((options["num_ctx"], options["num_predict"]), (context, answer))
                # With the densest source code seen so far (2.8 characters a token), the prompt and the answer both fit.
                self.assertLess(size / 2.8 + answer, context)

    def test_every_try_is_timed_with_a_fixed_word(self):
        good = dict(self.post.return_value.json.return_value, eval_count=9, load_duration=2 * 10**9)
        bad = dict(good, message={"content": "private {"})
        times = timeline.Timeline()
        self.post.return_value.json.side_effect = [bad, good, good]
        with patch.object(timeline, "current", times), self.assertLogs("evaluation"):
            infer("model", "prompt", "data", {"type": "object"}, verify=lambda obj: ["private"] * (self.post.call_count == 2), stage="evaluator")
        self.assertEqual([(e["stage"], e["attempt"], e["result"], e.get("problems"), e["load"], e["output"]) for e in times.steps],
                         [("evaluator", 1, "not_json", None, 2, 9), ("evaluator", 2, "failed_checks", 1, 2, 9), ("evaluator", 3, "ok", None, 2, 9)])
        self.assertNotIn("private", json.dumps(times.steps))

    def test_schema_failure_is_private(self):
        self.post.return_value.json.return_value["message"]["content"] = '{"units":"private value"}'
        with self.assertLogs("evaluation") as logs, self.assertRaises(EvaluationError) as failure:
            infer("model", "prompt", "private input",
                  {"properties": {"units": {"type": "array"}}}, stage="code_reader")
        self.assertEqual(self.post.call_count, 3)
        self.assertIn("stage=code_reader attempt=3 validation=properties/units/type", logs.output[-1])
        self.assertNotIn("private", str(logs.output) + str(failure.exception))

    def test_cross_checks_do_not_log_evidence(self):
        with self.assertLogs("evaluation") as logs, self.assertRaises(EvaluationError):
            infer("model", "prompt", "data", {},
                  lambda _: ["invalid line range in private filename"], stage="evaluator")
        self.assertIn("validation=line_range", logs.output[-1])
        self.assertNotIn("private", str(logs.output))

    def test_missing_inference_basis_is_identified(self):
        spec = {"if": {"properties": {"basis": {"const": "inferred"}}},
                "then": {"required": ["inferred_from"]}}
        self.post.return_value.json.return_value["message"]["content"] = (
            '{"basis":"inferred","private key":"private value"}')
        with self.assertLogs("evaluation") as logs, self.assertRaises(EvaluationError):
            infer("model", "prompt", "data", spec, stage="code_reader")
        self.assertIn("validation=then/required missing=inferred_from", logs.output[-1])
        self.assertNotIn("private", str(logs.output))

    def test_code_reader_contract(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d)
            code = out / "sample.py"
            code.write_text("print(1)")
            transcript = out / "transcript.json"
            transcript.write_text(json.dumps(dict(schema_version="1.0", page_count=1, limitations=[],
                sections=[dict(section_id="R1", heading=None, pages=[1], text="One", legibility="medium")])))
            manual = out / "manual.txt"
            manual.write_text("Print one.")
            args = SimpleNamespace(manual=manual, transcript=transcript, code=[code], out=out,
                                   student="DEMO", lab="data_science_python_lab", ids=["Week 1"],
                                   model="model", weekly=True)
            with self.assertLogs("evaluation"), self.assertRaisesRegex(EvaluationError, "Code analysis"):
                evaluate(args)
            props = self.post.call_args.kwargs["json"]["format"]["properties"]
            self.assertEqual(props["lab_profile"]["enum"], [args.lab])
            self.assertEqual(props["units"]["minItems"], 1)
            self.assertIn("inferred_from", props["issues"]["items"]["required"])

    def test_wrong_experiment_id_is_corrected_only_when_there_is_one(self):
        sample = json.loads((Path(__file__).parent / "sample/portal-run/evaluation.json").read_text())
        view = sample["faculty_view"]
        for item in view["experiments"] + view["evidence"] + view["viva_questions"]:
            item["experiment_id"] = "Week 9"
        seen = {}

        def answer(model, system, data, spec, verify=None, *, stage="evaluation"):
            if stage == "code_reader":
                return dict(lab_profile="data_structures_lab", units=[{"unit_id": "U1"}], groups=[], issues=[])
            result = json.loads(json.dumps(sample))
            seen["errors"] = verify(result)
            seen["ids"] = {e["experiment_id"] for e in result["faculty_view"]["experiments"] + result["faculty_view"]["evidence"]}
            raise EvaluationError("stop")

        for ids in (["Experiment 1"], ["Experiment 1", "Experiment 2"]):
            with tempfile.TemporaryDirectory() as folder:
                out = Path(folder)
                code = out / "201-main.c"
                code.write_text("int x;\n" * 40)
                (out / "t.json").write_text(json.dumps(dict(schema_version="1.0", page_count=1, limitations=[], sections=[
                    dict(section_id="R1", heading=None, pages=[1], text="One", legibility="medium")])))
                (out / "m.txt").write_text("Print an array.")
                with patch("analyser.infer", side_effect=answer), self.assertRaises(EvaluationError):
                    evaluate(SimpleNamespace(manual=out / "m.txt", transcript=out / "t.json", code=[code], out=out, student="DEMO",
                                             lab="data_structures_lab", ids=ids, model="model", weekly=True))
            wrong = [e for e in seen["errors"] if "Unknown experiment" in e]
            if len(ids) == 1:
                self.assertEqual((seen["ids"], wrong), ({"Experiment 1"}, []))
            else:
                self.assertEqual(seen["ids"], {"Week 9"})
                self.assertTrue(wrong)
