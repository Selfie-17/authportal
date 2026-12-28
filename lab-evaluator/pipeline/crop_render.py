"""Default page renderer for OCR: cropped and straightened, or the full page when unsure.

The crop runs in its own process. OpenCV threads can otherwise block the model
worker, which is started by forking this process.
"""
import json
import subprocess
import sys

from .ingest import BASE, digest, read
from .ocr import render

# A change to the crop code or its settings makes earlier OCR results stale.
SOURCE = "crop:" + digest(read(BASE / "pipeline/crop.py"))[:16]


def crop_render(pdf, page, edge, timeout=60):
    try:
        done = subprocess.run([sys.executable, "-B", "-m", "pipeline.crop", str(page), str(edge)],
                              input=pdf, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                              timeout=timeout, check=True, cwd=BASE)
        head, png = done.stdout.split(b"\n", 1)
        info = json.loads(head)
        if not png.startswith(b"\x89PNG"):
            raise ValueError("no image")
        return png, info
    except (OSError, ValueError, subprocess.SubprocessError):
        # Never lose a page because its crop failed.
        return render(pdf, page, edge), dict(status="fallback", reason="crop_failed")
