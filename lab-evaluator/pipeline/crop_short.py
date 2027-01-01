"""A page that the reader could not finish, in two halves (v0).

PaddleOCR-VL can run in circles on a whole page and still read both halves of it in a few seconds. All six pages that got stuck in the first week of v0
could be read this way, three of them for the first time. The cut is made between two lines of writing, and together the halves are the whole page.
"""
import subprocess
import sys

import cv2
import numpy as np

from .crop import crop_page, native_render
from .ingest import BASE
from .ocr import render


def writing(image):
    """For each row the share that is writing, without the printed lines and the margin of the paper."""
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    size = max(15, gray.shape[1] // 40) | 1
    dark = cv2.adaptiveThreshold(cv2.GaussianBlur(gray, (3, 3), 0), 255, cv2.ADAPTIVE_THRESH_MEAN_C, cv2.THRESH_BINARY_INV, size, 9)
    long_ = gray.shape[1] // 12
    for shape in ((long_, 1), (1, long_)):
        dark = cv2.subtract(dark, cv2.dilate(cv2.morphologyEx(dark, cv2.MORPH_OPEN, np.ones(shape[::-1], np.uint8)), np.ones((5, 5), np.uint8)))
    dark = cv2.morphologyEx(dark, cv2.MORPH_OPEN, np.ones((2, 2), np.uint8))
    edge = gray.shape[1] // 25  # the border of a photo is not paper
    rows = (dark[:, edge:-edge] > 0).mean(axis=1)
    height = max(3, gray.shape[0] // 100)
    return np.convolve(rows, np.ones(height) / height, "same")


def halves(image):
    """The upper and the lower half, cut at the emptiest place near the middle."""
    height = image.shape[0]
    first, last = int(height * .35), int(height * .65)
    rows = writing(image)[first:last]
    quiet = np.flatnonzero(rows <= rows.min() + 1e-9)
    at = first + int(quiet[np.argmin(abs(quiet + first - height / 2))])
    return image[:at], image[at:]


def half_render(pdf, page, edge, whole=False, timeout=60):
    """whole: of the photo as it is, without cutting out the paper first. (PNG of the upper half, PNG of the lower half), or None. OpenCV runs in a process of its own, as in crop_render.py."""
    try:
        done = subprocess.run([sys.executable, "-B", "-m", "pipeline.crop_short", str(page), str(edge), *["whole"] * whole], input=pdf, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=timeout, check=True, cwd=BASE)
    except (OSError, subprocess.SubprocessError):
        return None
    size = int.from_bytes(done.stdout[:8], "big")
    return done.stdout[8:8 + size], done.stdout[8 + size:]


def main():
    page, edge = int(sys.argv[1]), int(sys.argv[2])
    cv2.setNumThreads(2)
    pdf = sys.stdin.buffer.read()
    image = cv2.imdecode(np.frombuffer(render(pdf, page, edge), np.uint8), cv2.IMREAD_COLOR) if sys.argv[3:] else crop_page(native_render(pdf, page), edge)[0]
    upper, lower = (cv2.imencode(".png", part)[1].tobytes() for part in halves(image))
    sys.stdout.buffer.write(len(upper).to_bytes(8, "big") + upper + lower)


if __name__ == "__main__":
    main()
