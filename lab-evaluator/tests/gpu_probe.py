"""Synthetic-only measurement. No input paths from callers."""
import sys
from pipeline.paddle_engine import preflight, guard, PaddleEngine
from pipeline.ingest import BASE
from pipeline.ocr import extract
from tests.synthetic import create
import jsonschema
import json

def run():
    state = preflight()
    print(state, flush=True)
    guard(state)
    mode = sys.argv[1]
    assert mode in ("baseline", "growth", "serial", "ten")
    engine = PaddleEngine(trace=True, allocation=mode != "baseline", serial=mode in ("serial", "ten"))
    root = BASE / "work/_synthetic"
    out = root / mode
    out.mkdir(mode=0o700, exist_ok=True)
    source = root / "handwriting.pdf"
    if mode == "ten":
        source = out / "ten.pdf"
        create(source, repeats=5)
    doc, hits = extract(source.read_bytes(), out, engine, force=True)
    jsonschema.validate(json.loads((out/"transcription.json").read_text()),
                        json.loads((BASE/"reference/v2/report_transcription_schema.json").read_text()))
    print("schema valid", doc["status"], "reused", hits)
    for p in doc["pages"]:
        print(p["page"],p["status"],p["seconds"],p["peak_gpu_mib"],p["gpu_mib"]["process_peak"])
    return int(doc["status"] != "complete")

if __name__ == "__main__":
    sys.exit(run())
