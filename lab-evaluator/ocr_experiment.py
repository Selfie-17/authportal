"""Local OCR experiments on the private samples. Prints metrics only, never names or text.

    python -B ocr_experiment.py crop --run crop-1
    python -B ocr_experiment.py ocr --crops crop-1 --run ocr-crop-1 --gpu-approved

Cropping uses only the CPU. OCR needs an approved GPU run and reads every page,
including page 1, because answers can start on the first page.
"""
import argparse
from concurrent.futures import ProcessPoolExecutor
import json
import multiprocessing
import os
import re
from pathlib import Path
import sys

from pipeline.batch_ocr import PAGE_TIMEOUT
from pipeline.ingest import BASE, digest, directory, identifier, pdf_pages, read
from pipeline.ocr import Halt, extract, fingerprint
from pipeline.page_worker import PageWorker

WORKERS = 6  # leaves most CPU cores free for the portal


def samples(base=BASE):
    """Label each private sample by page count, so no original name is shown."""
    root = directory(base / "input")
    found = {}
    for path in sorted([*root.glob("SAMPLE01/report.pdf"), *root.glob("attachment-*/SAMPLE01/report.pdf")]):
        data = read(path)
        label = f"sample-{pdf_pages(data)}p"
        if label in found:
            raise ValueError("two samples have the same page count")
        found[label] = data
    if not found:
        raise ValueError("no samples")
    return found


def write(path, data):
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as f:
        f.write(data)


def crop_one(job):
    """Process one page in a worker. One bad page must not stop the others."""
    pdf, number, folder, edge = job
    try:
        import cv2
        from pipeline.crop import crop_page, native_render
        cv2.setNumThreads(2)
        final, check, info = crop_page(native_render(pdf, number), edge)
        write(folder / f"crops/page-{number:02}.png", cv2.imencode(".png", final)[1].tobytes())
        write(folder / f"check/page-{number:02}.jpg",
              cv2.imencode(".jpg", check, [cv2.IMWRITE_JPEG_QUALITY, 90])[1].tobytes())
    except Exception as exc:
        info = dict(status="failed", reason=type(exc).__name__)
    return dict(page=number, **info)


def crop(run, base=BASE, edge=1800):
    out = base / "work"
    for part in ("v2", "experiments"):
        out = directory(out / part, True)
    out = out / identifier(run)
    out.mkdir(mode=0o700)  # an existing result is never overwritten
    summary = {}
    # OpenCV threads do not survive a fork, so workers start as clean processes.
    with ProcessPoolExecutor(WORKERS, multiprocessing.get_context("spawn")) as pool:
        for label, pdf in samples(base).items():
            folder = directory(out / label, True)
            for name in ("crops", "check"):
                directory(folder / name, True)
            jobs = [(pdf, n, folder, edge) for n in range(1, pdf_pages(pdf) + 1)]
            pages = list(pool.map(crop_one, jobs))
            write(folder / "metrics.json", (json.dumps(pages, indent=2) + "\n").encode())
            summary[label] = pages
    return summary


def measure(pages):
    """Counts only. They describe the output's shape, not whether it is correct."""
    text = "\n".join(p["text"] for p in pages)
    seconds = [p["seconds"] for p in pages if p["seconds"] is not None]
    return dict(pages=len(pages), ok=sum(p["status"] == "ok" for p in pages),
                not_ok=[[p["page"], p["status"]] for p in pages if p["status"] != "ok"],
                mean_seconds=round(sum(seconds) / max(1, len(seconds)), 1), max_seconds=round(max(seconds, default=0), 1),
                characters=len(text), characters_page_1=len(pages[0]["text"]),
                latex=len(re.findall(r"\\[A-Za-z]+|\$", text)), table_cells=len(re.findall(r"<t[dh]\b", text)),
                slash=len(re.findall(r"(?<!<)/", text)), greater=len(re.findall(r"(?<=\s)>(?=[\s=\d])|&gt;", text)),
                **{"elif": len(re.findall(r"\belif\b", text)), "print": len(re.findall(r"\bprint\b", text))})


def baseline(pdf, base=BASE):
    """The earlier full-page run of the same PDF, matched by content."""
    root = base / "work/v2"
    for path in sorted([*root.glob("sample/SAMPLE01/ocr.json"), *root.glob("attachment-*/SAMPLE01/ocr.json")]):
        doc = json.loads(read(path))
        if doc.get("pdf_sha256") == digest(pdf) and doc["status"] == "complete":
            return doc
    return None


def recognise(run, crops, engine, base=BASE):
    root = directory(directory(base / "work/v2") / "experiments")
    source = directory(root / identifier(crops))
    jobs = []
    for label, pdf in samples(base).items():
        images = {}
        for n in range(1, pdf_pages(pdf) + 1):
            images[n] = read(source / label / f"crops/page-{n:02}.png")  # a missing page stops the run
        jobs.append((label, pdf, images))
    out = root / identifier(run)
    out.mkdir(mode=0o700)
    report = {}
    worker = PageWorker(engine)  # one model load for both samples
    try:
        for label, pdf, images in jobs:
            tag = f"{crops}:{fingerprint([digest(images[n]) for n in sorted(images)])}"
            doc, _ = extract(pdf, directory(out / label, True), worker, page_timeout=PAGE_TIMEOUT,
                             renderer=lambda _, n, edge, images=images: images[n], source=tag)
            old = baseline(pdf, base)
            report[label] = dict(
                peak_gpu_mib=doc["peak_gpu_mib"], crop=measure(doc["pages"]),
                full_page=measure(old["pages"]) if old else None,
                same_ocr_settings=bool(old) and old["settings"]["engine"] == doc["settings"]["engine"],
                page_seconds=[p["seconds"] for p in doc["pages"]],
                page_characters=[len(p["text"]) for p in doc["pages"]],
                full_page_characters=[len(p["text"]) for p in old["pages"]] if old else None)
            write(out / label / "metrics.json", (json.dumps(report[label], indent=2) + "\n").encode())
    finally:
        worker.close()
    return report


def private_ocr(run, crops):
    """Hide all library output. Only the metrics and fixed guard messages are shown."""
    from pipeline.paddle_engine import PaddleEngine, guard, preflight
    state = preflight()
    print(json.dumps(state), flush=True)
    guard(state)
    shown = os.dup(1)
    with open(os.devnull, "r+b") as null:
        for fd in (0, 1, 2):
            os.dup2(null.fileno(), fd)
    try:
        lines, code = recognise(run, crops, PaddleEngine()), 0
        code = int(any(r["crop"]["not_ok"] for r in lines.values()))
    except Halt as exc:
        lines, code = {"stopped": str(exc)}, 1
    except Exception as exc:
        lines, code = {"error_type": type(exc).__name__}, 1
    os.write(shown, (json.dumps(lines, indent=1) + "\n").encode())
    return code


def main():
    parser = argparse.ArgumentParser(description="Private OCR experiments, one at a time")
    parser.add_argument("experiment", choices=["crop", "ocr"])
    parser.add_argument("--crops", help="crop run to read, for ocr")
    parser.add_argument("--gpu-approved", action="store_true")
    parser.add_argument("--run", required=True, help="new result folder name")
    args = parser.parse_args()
    os.umask(0o077)
    if args.experiment == "ocr":
        if not args.crops or not args.gpu_approved:
            parser.error("ocr needs --crops and --gpu-approved")
        try:
            return private_ocr(args.run, args.crops)
        except Halt as exc:
            parser.error(str(exc))
    try:
        summary = crop(args.run)
    except FileExistsError:
        parser.error("that run already exists; choose a new name")
    except (OSError, ValueError) as exc:
        parser.error(type(exc).__name__)
    for label, pages in summary.items():
        for page in pages:
            print(label, json.dumps(page))
    return int(any(p["status"] == "failed" for pages in summary.values() for p in pages))


if __name__ == "__main__":
    sys.exit(main())
