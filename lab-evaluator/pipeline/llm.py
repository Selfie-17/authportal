"""Local Ollama client. Every request that can load the model sets num_ctx."""
import json
import math
import re
import time
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

from .ocr import Halt

NUM_PREDICT = 12288    # 8192 cut the first answer for a lab with 10 questions
# The smallest one that holds the prompt and the answer is used. 262144 is the maximum of qwen3.5:9b.
CONTEXTS = (40960, 65536, 131072, 212992, 262144)
# On the 16 GB card, 262144 leaves about 18% of the model in normal memory: 4 instead of 40 tokens a second.
# That is accepted above ALL_ON_GPU only, and never below MIN_GPU_SHARE.
ALL_ON_GPU = 131072
MIN_GPU_SHARE = .7
MARGIN = 1.25          # real counts of synthetic text were 0.27 to 1.17 of the estimate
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


def estimated(messages):
    return sum(estimate(m["content"]) + 8 for m in messages)


def choose(client, messages, start=None):
    """Return (smallest context that holds the prompt and the answer, exact tokens, placement).

    The estimate decides only when it leaves plenty of room. Otherwise Ollama counts the
    tokens, so a larger context is used only when it is needed. The context is None when none is enough.
    """
    start = start or client.first
    if start == client.first and math.ceil(estimated(messages) * MARGIN) + NUM_PREDICT <= start:
        return start, None, client.place(start)
    tokens = None
    for num_ctx in (c for c in CONTEXTS if c >= start):
        placed = client.place(num_ctx)
        tokens = client.count(messages, num_ctx)
        if tokens is not None and tokens + NUM_PREDICT <= num_ctx:
            return num_ctx, tokens, placed
    return None, tokens, {}


class TooLong(Review):
    pass


class Ollama:
    first = CONTEXTS[0]  # the smallest context that this client loads. v0 starts with a larger one, so the model is loaded once

    def __init__(self, model, url="http://127.0.0.1:11434", timeout=7200):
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
            if exc.code == 400 and b"longer than the context" in exc.read(4096):
                raise TooLong("The prompt is longer than the context.") from None
            raise Review(f"Ollama refused the request (HTTP {exc.code}).") from None
        except (URLError, OSError, ValueError):
            raise Halt("Ollama is not answering. Stopping evaluation.") from None

    def loaded(self):
        return self.request("/api/ps")["models"]

    def body(self, messages, num_ctx, **extra):
        return dict(model=self.model, messages=messages, stream=False, think=False, keep_alive="3m",
                    options=dict(OPTIONS, num_ctx=num_ctx), **extra)

    def place(self, num_ctx):
        """Load the model at this context and confirm that it is on the GPU: all of it, or most of it for the largest sizes."""
        self.request("/api/chat", self.body([], num_ctx))
        self.placed = num_ctx
        ours = [m for m in self.loaded() if m.get("model") == self.model or m.get("name") == self.model]
        if not ours:
            raise Review("Ollama did not keep the model loaded.")
        share = ours[0].get("size_vram", 0) / ours[0].get("size", 1)
        if share < (1 if num_ctx <= ALL_ON_GPU else MIN_GPU_SHARE):
            raise Review(f"The model does not fit on the GPU with num_ctx {num_ctx}.")
        if ours[0].get("context_length", num_ctx) < num_ctx:
            raise Review("Ollama used a smaller context than requested.")
        return dict(gpu_percent=round(100 * ours[0]["size_vram"] / ours[0]["size"]), context_length=ours[0].get("context_length"),
                    model_mib=ours[0]["size"] // 2**20)

    def count(self, messages, num_ctx):
        """Exact prompt tokens, or None when Ollama refuses the prompt as too long. It does not cut it."""
        body = self.body(messages, num_ctx)
        body["options"]["num_predict"] = 1
        try:
            tokens = self.request("/api/chat", body).get("prompt_eval_count")
        except TooLong:
            return None
        if type(tokens) is not int:
            raise Review("Ollama did not report the prompt size.")
        return tokens

    def release(self):
        """Free the GPU for V1 when a batch ends. Only a model that this run loaded."""
        if self.placed:
            num_ctx, self.placed = self.placed, None
            try:
                self.request("/api/chat", dict(self.body([], num_ctx), keep_alive=0))
            except (Halt, Review):
                pass  # Ollama unloads it after keep_alive anyway

    def chat(self, messages, schema, num_ctx, limit=NUM_PREDICT, think=False):
        """think (v0): the model writes notes for itself before the answer. They count for the limit, and nobody keeps them."""
        body = dict(self.body(messages, num_ctx, format=schema), think=think)
        body["options"]["num_predict"] = limit
        return self.request("/api/chat", body)


def gpu_guard(client, first=False):
    """Give way to V1. Only our own model may be loaded once a run has started."""
    from .paddle_engine import guard, preflight
    state = preflight()
    if first:
        guard(state)
    elif state["v1_worker"] or any(client.model not in (m.get("model"), m.get("name")) for m in client.loaded()):
        raise Halt("V1 worker or another Ollama model is active. Stopping evaluation.")


def ask(client, system, user, schema, check, log, guard=gpu_guard, repair=None, limit=NUM_PREDICT, early=False, retries=RETRIES, think=False):
    """Return a checked answer, or raise Review after the retries with the errors.

    repair(answer) may fix formal mistakes that the model did not correct itself. The result is checked again.
    early (v0): repair the first answer already, and ask again only when that does not help.
    """
    base = [dict(role="system", content=system), dict(role="user", content=user)]
    previous, errors, smallest = None, [], client.first
    for attempt in range(1 + retries):
        options = [base]
        if errors:
            fix = dict(role="user", content="Your previous answer failed these checks. Return the complete corrected JSON object.\n"
                       + "\n".join(f"- {e}" for e in errors[:40]))
            options = [base + [fix]]
            if previous is not None:
                options.insert(0, base + [dict(role="assistant", content=previous), fix])
        guard(client)
        start = time.monotonic()
        for messages in options:  # the previous answer is left out when it does not fit; the submission never is
            num_ctx, exact, placed = choose(client, messages, smallest)
            if num_ctx:
                break
        tokens = estimated(messages)
        if num_ctx is None:
            log(dict(attempt=attempt, estimated_tokens=tokens, measured_tokens=exact, result="does_not_fit"))
            size = f"{exact} input tokens" if exact else f"more than {CONTEXTS[-1]} input tokens"
            raise Review(f"The submission needs {size} plus {NUM_PREDICT} for the answer. "
                         f"That does not fit in {CONTEXTS[-1]}. Nothing was cut.")
        smallest = num_ctx  # a retry is never shorter, so do not load a smaller context again
        load_seconds = round(time.monotonic() - start, 1)
        start = time.monotonic()
        reply = client.chat(messages, schema, num_ctx, limit, **(dict(think=True) if think else {}))
        count, produced, reason = (reply.get(k) for k in ("prompt_eval_count", "eval_count", "done_reason"))
        entry = dict(attempt=attempt, num_ctx=num_ctx, estimated_tokens=tokens, measured_tokens=exact, prompt_eval_count=count,
                     eval_count=produced, done_reason=reason, seconds=round(time.monotonic() - start, 1), load_seconds=load_seconds, **placed)
        cut = count != exact if exact else type(count) is not int or count < TRUNCATED * tokens
        if cut or count + NUM_PREDICT > num_ctx:
            log(dict(entry, result="prompt_not_confirmed"))
            raise Review("Ollama did not confirm that it read the whole prompt.")
        before, told = previous, errors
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
                if errors and repair and (attempt or early) and repair(answer) and not check(answer):
                    log(dict(entry, result="ok_after_repair", errors=errors[:40]))
                    return answer
        log(dict(entry, result="ok" if not errors else "failed_checks", errors=errors[:40]))
        if not errors:
            return answer
        if early and previous is not None and (previous, errors) == (before, told):
            break  # the next request would be word for word the same as this one, and so would its answer
    raise Review(f"The answer failed its checks {1 + attempt} times.")
