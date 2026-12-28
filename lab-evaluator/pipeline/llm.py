"""Local Ollama client. Every request that can load the model sets num_ctx."""
import json
import math
import re
import time
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

from .ocr import Halt

NUM_PREDICT = 8192
CONTEXTS = (40960, 65536)
MARGIN = 1.15          # the estimate ran up to 8% low against a real tokenizer
TRUNCATED = 0.5        # a prompt count below this share of the estimate was cut
RETRIES = 2
OPTIONS = dict(num_predict=NUM_PREDICT, temperature=0, seed=0,
               # The model's own default of 1.5 punishes the repeated keys JSON needs.
               presence_penalty=0)
PIECES = re.compile(r"[A-Za-z]+|[0-9]+|[^\sA-Za-z0-9\u0080-\U0010ffff]+|[\u0080-\U0010ffff]+|\n")


class Review(Exception):
    """This student needs a person. Other students continue. Messages hold no student text."""


def estimate(text):
    total = 0
    for piece in PIECES.findall(text):
        first = piece[0]
        if not first.isascii():
            total += 2 * len(piece)
        elif first.isalpha():
            total += math.ceil(len(piece) / 5)
        elif first.isdigit():
            total += len(piece)
        else:
            total += (len(piece) + 1) // 2
    return total


def fit(messages):
    """Return (estimated tokens, smallest context that holds prompt and answer, or None)."""
    tokens = sum(estimate(m["content"]) + 8 for m in messages)
    need = math.ceil(tokens * MARGIN) + NUM_PREDICT
    return tokens, next((c for c in CONTEXTS if need <= c), None)


class Ollama:
    def __init__(self, model, url="http://127.0.0.1:11434", timeout=1800):
        self.model, self.url, self.timeout = model, url, timeout
        self.placed = None  # context size this run loaded the model with
        self.open = build_opener(ProxyHandler({})).open

    def request(self, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        try:
            with self.open(Request(self.url + path, data, {"Content-Type": "application/json"}),
                           timeout=self.timeout if body else 10) as reply:
                return json.load(reply)
        except HTTPError as exc:
            raise Review(f"Ollama refused the request (HTTP {exc.code}).") from None
        except (URLError, OSError, ValueError):
            raise Halt("Ollama is not answering. Stopping evaluation.") from None

    def loaded(self):
        return self.request("/api/ps")["models"]

    def body(self, messages, num_ctx, **extra):
        return dict(model=self.model, messages=messages, stream=False, think=False, keep_alive="3m",
                    options=dict(OPTIONS, num_ctx=num_ctx), **extra)

    def place(self, num_ctx):
        """Load the model at this context and confirm that all of it is on the GPU."""
        self.request("/api/chat", self.body([], num_ctx))
        self.placed = num_ctx
        ours = [m for m in self.loaded() if m.get("model") == self.model or m.get("name") == self.model]
        if not ours:
            raise Review("Ollama did not keep the model loaded.")
        if ours[0].get("size_vram", 0) < ours[0].get("size", 1):
            raise Review(f"The model does not fit on the GPU with num_ctx {num_ctx}.")
        if ours[0].get("context_length", num_ctx) < num_ctx:
            raise Review("Ollama used a smaller context than requested.")
        return dict(gpu_percent=round(100 * ours[0]["size_vram"] / ours[0]["size"]), context_length=ours[0].get("context_length"),
                    model_mib=ours[0]["size"] // 2**20)

    def release(self):
        """Free the GPU for V1 when a batch ends. Only a model that this run loaded."""
        if self.placed:
            num_ctx, self.placed = self.placed, None
            try:
                self.request("/api/chat", dict(self.body([], num_ctx), keep_alive=0))
            except (Halt, Review):
                pass  # Ollama unloads it after keep_alive anyway

    def chat(self, messages, schema, num_ctx):
        return self.request("/api/chat", self.body(messages, num_ctx, format=schema))


def gpu_guard(client, first=False):
    """Give way to V1. Only our own model may be loaded once a run has started."""
    from .paddle_engine import guard, preflight
    state = preflight()
    if first:
        guard(state)
    elif state["v1_worker"] or any(client.model not in (m.get("model"), m.get("name")) for m in client.loaded()):
        raise Halt("V1 worker or another Ollama model is active. Stopping evaluation.")


def ask(client, system, user, schema, check, log, guard=gpu_guard):
    """Return a checked answer, or raise Review after two retries with the errors."""
    base = [dict(role="system", content=system), dict(role="user", content=user)]
    previous, errors = None, []
    for attempt in range(1 + RETRIES):
        messages = base
        if errors:
            fix = ("Your previous answer failed these checks. Return the complete corrected JSON object.\n"
                   + "\n".join(f"- {e}" for e in errors[:40]))
            messages = base + [dict(role="user", content=fix)]
            if previous is not None:
                longer = base + [dict(role="assistant", content=previous), dict(role="user", content=fix)]
                messages = longer if fit(longer)[1] else messages
        tokens, num_ctx = fit(messages)
        if num_ctx is None:
            log(dict(attempt=attempt, estimated_tokens=tokens, result="does_not_fit"))
            raise Review(f"The submission needs about {tokens} input tokens and does not fit. Nothing was cut.")
        guard(client)
        start = time.monotonic()
        placed = client.place(num_ctx)
        load_seconds = round(time.monotonic() - start, 1)
        start = time.monotonic()
        reply = client.chat(messages, schema, num_ctx)
        count, produced, reason = (reply.get(k) for k in ("prompt_eval_count", "eval_count", "done_reason"))
        entry = dict(attempt=attempt, num_ctx=num_ctx, estimated_tokens=tokens, prompt_eval_count=count,
                     eval_count=produced, done_reason=reason, seconds=round(time.monotonic() - start, 1), load_seconds=load_seconds, **placed)
        if type(count) is not int or count < TRUNCATED * tokens or count + NUM_PREDICT > num_ctx:
            log(dict(entry, result="prompt_not_confirmed"))
            raise Review("Ollama did not confirm that it read the whole prompt.")
        previous = reply.get("message", {}).get("content", "")
        if reason != "stop":
            previous = None  # half an answer is no use as an example
            errors = [f"The answer stopped early ({reason}). Use shorter sentences and fewer items."]
        else:
            try:
                answer = json.loads(previous)
            except (ValueError, RecursionError):
                errors = ["The answer was not valid JSON."]
            else:
                errors = check(answer)
        log(dict(entry, result="ok" if not errors else "failed_checks", errors=errors[:40]))
        if not errors:
            return answer
    raise Review(f"The answer failed its checks {1 + RETRIES} times.")
