"""Bound native OCR calls using a separate, reusable Linux process."""
import json
import multiprocessing
import time

from .ocr import Halt


def _work(channel, engine, peak):
    # A fresh process is used after a timeout. CUDA only initializes here.
    try:
        engine.shared_peak = peak
        while True:
            try:
                image = channel.recv_bytes()
            except EOFError:
                break
            if not image:
                break
            engine.metrics = {}
            engine.peak_gpu_mib = None
            try:
                text = engine.recognize(image)
                result = ("ok", text)
            except Halt as exc:
                # Halt messages are fixed strings, never student text.
                result = ("halt", str(exc))
            except Exception:
                result = ("failed", "")
            channel.send_bytes(json.dumps([*result, engine.peak_gpu_mib, engine.metrics]).encode())
    finally:
        channel.close()


class PageWorker:
    def __init__(self, engine):
        self.engine = engine
        self.settings = engine.settings
        self.ctx = multiprocessing.get_context("fork")
        self.peak = self.ctx.RawValue("i", 0)
        self.worker = None

    def close(self, force=False):
        if self.worker is None:
            return
        if not force and self.worker.is_alive():
            try:
                self.pipe.send_bytes(b"")
            except OSError:
                pass
            self.worker.join(3)
        self.pipe.close()
        if self.worker.is_alive():
            self.worker.kill()
        self.worker.join(5)
        if self.worker.is_alive():
            raise Halt("WorkerStopError")
        self.worker.close()
        self.worker = None

    def recognize_until(self, image, deadline):
        self.peak.value = 0
        if time.monotonic() >= deadline:
            raise TimeoutError
        if self.worker is None:
            self.pipe, child = self.ctx.Pipe()
            self.worker = self.ctx.Process(target=_work, args=(child, self.engine, self.peak))
            self.worker.start()
            child.close()
        try:
            self.pipe.send_bytes(image)
            if not self.pipe.poll(max(0, deadline - time.monotonic())):
                self.peak_gpu_mib = self.peak.value or None
                self.close(force=True)
                raise TimeoutError
            status, text, self.peak_gpu_mib, self.metrics = json.loads(self.pipe.recv_bytes())
        except TimeoutError:
            raise
        except (EOFError, OSError, ValueError):
            self.close(force=True)
            raise Halt("WorkerError") from None
        if status == "halt":
            raise Halt(text or "ResourceGuard")
        if status != "ok":
            raise ValueError("PageError")
        return text
