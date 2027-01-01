"""Only accept the manifests produced by this ingestion run."""
import json
from .ingest import BASE, directory, read, digest, identifier
from .crop_render import SOURCE, crop_render
from .ocr import extract
from .page_worker import PageWorker

PAGE_TIMEOUT = 120  # seconds, including model startup on the first page


def process(week, prompts, results, engine, force=False, base=BASE, page_timeout=PAGE_TIMEOUT, crop=True):
    worker = PageWorker(engine)
    try:
        return _process(week, prompts, results, worker, force, base, page_timeout, crop)
    finally:
        worker.close()


def _process(week, prompts, results, worker, force, base, page_timeout, crop, **more):
    images = {**(dict(renderer=crop_render, source=SOURCE) if crop else {}), **more}  # v0 has its own renderer and choice of images
    folder = directory(directory(base / "input") / identifier(week))
    version = identifier(prompts.parent.resolve().name)
    for sid, status in results.items():
        if status not in ("ingested", "skipped"):
            continue
        try:
            out = directory(base / "work")
            for part in (version, week, identifier(sid)):
                out = directory(out / part)
            record = json.loads(read(out / "ingest.json"))
            if (record["status"], record["week"], record["student_id"]) != ("ingested", week, sid):
                raise ValueError("wrong inventory")
            item, = [f for f in record["files"] if f["path"].lower().endswith(".pdf")]
            path = directory(folder / sid)
            parts = item["path"].split("/")
            if any(part in ("", ".", "..") for part in parts):
                raise ValueError("invalid path")
            for part in parts[:-1]:
                path = directory(path / part)
            pdf = read(path / parts[-1])
            if digest(pdf) != item["sha256"]:
                raise ValueError("changed since ingestion")
            doc, reused = extract(pdf, out, worker, force=force, page_timeout=page_timeout, **images)
            results[sid] = doc["status"]
            print(f"{sid} pages={doc['page_count']} reused={reused} peak_gpu_mib={doc['peak_gpu_mib']}")
            for p in doc["pages"]:
                print(f"page={p['page']} status={p['status']} seconds={p['seconds']} "
                      f"peak_gpu_mib={p['peak_gpu_mib']} crop={p.get('crop', {}).get('status', 'off')}")
        except (OSError, ValueError, KeyError, TypeError):
            results[sid] = "needs_review"
    return results
