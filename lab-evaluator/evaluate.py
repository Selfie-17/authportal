"""Inventory and optional Phase 2 OCR."""
import argparse
import csv
from pathlib import Path
import subprocess

from pipeline.ingest import KIT, ingest, BASE, read, directory
from pipeline.ocr import Halt, extract
from pipeline.paddle_engine import PaddleEngine, preflight, guard
from pipeline.batch_ocr import process
from importlib.metadata import PackageNotFoundError
import json


def main():
    parser = argparse.ArgumentParser(description="Validate and inventory submissions locally and optionally transcribe reports")
    parser.add_argument("week", nargs="?")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--preflight", action="store_true")
    mode.add_argument("--ocr", action="store_true")
    mode.add_argument("--synthetic", action="store_true")
    parser.add_argument("ids", nargs="*")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--full-page", action="store_true", help="OCR the full page without cropping")
    parser.add_argument("--prompts-dir", type=Path, default=KIT / "prompts")
    args = parser.parse_args()
    try:
        if args.preflight or args.ocr or args.synthetic:
            state = preflight()
            print(json.dumps(state), flush=True)
            if args.preflight:
                return 0
            guard(state)
            if input("Allow this local GPU run? Type OK: ").strip() != "OK":
                return 2
            guard(preflight())
            engine = PaddleEngine()
            if args.synthetic:
                folder = directory(directory(BASE / "work") / "_synthetic")
                doc, reused = extract(read(folder/"handwriting.pdf"), folder, engine, force=args.force)
                print("Reused:", reused)
                for page in doc["pages"]:
                    print(page["page"], page["status"], page["seconds"], page["peak_gpu_mib"])
                return int(doc["status"] != "complete")
        if not args.week:
            parser.error("a week is required")
        results = ingest(args.week, args.ids, args.force, args.prompts_dir)
        if args.ocr:
            process(args.week, args.prompts_dir, results, engine, args.force, crop=not args.full_page)
    except (Halt, PackageNotFoundError, EOFError, OSError, ValueError, csv.Error, subprocess.TimeoutExpired) as exc:
        parser.error(str(exc))
    for sid, status in results.items():
        print(sid, status)
    return int(any(status in {"needs_review", "write_failed"} for status in results.values()))


if __name__ == "__main__":
    raise SystemExit(main())
