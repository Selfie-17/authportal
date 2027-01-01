"""Resumable OCR. No model imports or network activity in this module."""
from pathlib import Path
import json
import re
import subprocess
import time
from .ingest import digest, pdf_pages, read, save


def render(pdf, page, edge):
    proc = subprocess.run(["/usr/bin/pdftoppm", "-png", "-scale-to", str(edge),
                           "-f", str(page), "-l", str(page), "-singlefile", "-"],
                          input=pdf, capture_output=True, timeout=60, check=True)
    if not proc.stdout.startswith(b"\x89PNG"):
        raise ValueError("no image")
    return proc.stdout


def fingerprint(obj):
    return digest(json.dumps(obj, sort_keys=True, allow_nan=False).encode())


def reusable(path, key, count):
    try:
        doc = json.loads(read(path))
        if doc["key"] == key and doc["page_count"] == count:
            result = {}
            for entry in doc["pages"]:
                p = entry["page"]
                if type(p) is not int or not 1 <= p <= count or p in result:
                    return {}
                if (entry["status"] == "ok" and entry["text"].strip()
                        and entry["checksum"] == fingerprint({k:v for k,v in entry.items()
                                                              if k != "checksum"})):
                    result[p] = entry
            return result
    except (OSError, ValueError, TypeError, KeyError, AttributeError, RecursionError):
        pass
    return {}


def transcript(doc):
    sections, limits = [], ["Automatic OCR. Legibility is unverified."]
    for row in doc["pages"]:
        i = row["page"]
        good = row["status"] == "ok"
        if not good:
            limits.append(f"Page {i}: {row['status']}. Review the original.")
        sections.append(dict(section_id=f"R{i}", heading=None, pages=[i],
                             text=row["text"] if good else "[illegible]",
                             legibility="medium" if good else "low"))
    return dict(schema_version="1.0", page_count=doc["page_count"],
                sections=sections, limitations=limits)


# The model can loop on one image of a page and read another image of the same page well. A page that got stuck is
# therefore read again: first the full page without the crop, then smaller images.
RETRY_EDGES = (1400, 1100)


def images(pdf, page, edge, renderer, row):
    """Yield (image, what was changed) for each attempt at one page."""
    def first(size):
        image = renderer(pdf, page, size)
        if isinstance(image, tuple):
            image, row["crop"] = image
        return image
    yield first(edge), None
    if row.get("crop", {}).get("status") == "cropped":
        yield render(pdf, page, edge), "full page"
    for size in RETRY_EDGES:
        if size < edge:
            yield first(size), size


class Halt(RuntimeError):
    """Resource guard. Never attempt additional pages once triggered."""


def extract(pdf, out, engine, *, edge=1800, force=False, renderer=render, page_timeout=None,
            source="pdftoppm-png-v1", views=images):
    """views (v0): another choice of images for one page."""
    if page_timeout is None:
        return _extract(pdf, out, engine, edge, force, renderer, None, source, views)
    from .page_worker import PageWorker
    if isinstance(engine, PageWorker):
        # The caller owns a shared worker, so the model stays loaded between reports.
        return _extract(pdf, out, engine, edge, force, renderer, page_timeout, source, views)
    worker = PageWorker(engine)
    try:
        return _extract(pdf, out, worker, edge, force, renderer, page_timeout, source, views)
    finally:
        worker.close()


def reading_settings(engine, edge=1800, source="pdftoppm-png-v1"):
    """Everything that can change the text of a page. A text is used again only when all of it is the same."""
    return dict(engine=engine.settings, renderer=source, edge=edge,
                poppler=digest(read(Path("/usr/bin/pdftoppm"))), format=1)


def _extract(pdf, out, engine, edge, force, renderer, page_timeout, source, views=images):
    if not 512 <= edge <= 4096:
        raise ValueError("invalid image scale")
    count = pdf_pages(pdf)
    settings = reading_settings(engine, edge, source)
    key = fingerprint([digest(pdf), settings])
    cache = out / "ocr.json"
    target = out / "transcription.json"
    done = {} if force else reusable(cache, key, count)
    missing = [i for i in range(1, count+1) if i not in done]
    for i in missing:
        done[i] = dict(page=i, status="pending", text="", seconds=None, peak_gpu_mib=None)
    doc = dict(key=key, pdf_sha256=digest(pdf), settings=settings,
               page_count=count, pages=[done[i] for i in range(1, count+1)])

    def checkpoint():
        peaks = [p["peak_gpu_mib"] for p in doc["pages"] if p["peak_gpu_mib"] is not None]
        doc["peak_gpu_mib"] = max(peaks, default=None)
        doc["status"] = "complete" if all(p["status"] == "ok" for p in doc["pages"]) else "needs_review"
        save(cache, doc, False)

    if missing:
        target.unlink(missing_ok=True)
    checkpoint()
    for i in missing:
        row = done[i]
        start = time.perf_counter()
        stop = None
        engine.peak_gpu_mib = None
        engine.metrics = {}
        try:
            problem = None
            for image, change in views(pdf, i, edge, renderer, row):
                try:
                    # A normal page takes a small part of the limit, so a retry gets half of it.
                    deadline = time.monotonic() + page_timeout / (2 if change else 1) if page_timeout else None
                    text = engine.recognize_until(image, deadline) if deadline else engine.recognize(image)
                    if not isinstance(text, str):
                        raise ValueError("bad OCR response")
                    text.encode("utf-8")
                    if change:
                        row["retried"] = change
                    problem = None
                    break
                except Halt:
                    raise
                except Exception as exc:
                    problem = exc
            if problem:
                raise problem
            visible = re.sub(r"!\[[^\]]*\]\([^)]*\)|<[^>]*>", "", text)
            if visible.strip():
                row.update(status="ok", text=text)
            else:
                row.update(status="empty")
        except (TimeoutError, subprocess.TimeoutExpired):
            row.update(status="needs_review", error_type="TimeoutError")
        except Halt as exc:
            stop = exc
            row.update(status="failed")
        except Exception:
            # Avoid copying model diagnostics or student text into logs.
            row.update(status="failed")
        finally:
            row.update(seconds=round(time.perf_counter() - start, 6),
                       peak_gpu_mib=engine.peak_gpu_mib)
            row["gpu_mib"] = engine.metrics
            row["checksum"] = fingerprint(row)
            checkpoint()
        if stop:
            raise stop
    save(target, transcript(doc), False)
    return doc, count - len(missing)
