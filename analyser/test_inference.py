"""Exercise prompt sizing and validation without sending any requests."""
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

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
            infer("model", "s" * 20000, "x" * 60000, {})
        self.post.assert_not_called()
        self.assertIn("prompt_chars=80000", logs.output[0])

    def test_truncation_is_not_graded(self):
        self.post.return_value.json.return_value["done_reason"] = "length"
        with self.assertLogs("evaluation"), self.assertRaisesRegex(EvaluationError, "too long"):
            infer("model", "prompt", "data", {})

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
