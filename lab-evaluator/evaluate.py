"""One command for a week or selected students: inventory, OCR, evaluation, reports, approval."""
import argparse
import csv
from pathlib import Path
import subprocess

from pipeline.ingest import ingest, BASE, read, directory, kit_folder, options
from pipeline.ocr import Halt, extract
from pipeline.paddle_engine import PaddleEngine, preflight, guard
from pipeline.batch_ocr import process
from importlib.metadata import PackageNotFoundError
import json


def main():
    parser = argparse.ArgumentParser(description="Check, transcribe and evaluate lab submissions on this computer. Marks are always provisional.")
    parser.add_argument("week", nargs="?")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--preflight", action="store_true")
    mode.add_argument("--ocr", action="store_true", help="transcribe the records (GPU)")
    mode.add_argument("--evaluate", action="store_true", help="read code, evaluate and write reports (GPU, after --ocr)")
    mode.add_argument("--all", action="store_true", help="--ocr, then --evaluate")
    mode.add_argument("--approvals", action="store_true", help="check review.csv after faculty edit it (no GPU)")
    mode.add_argument("--synthetic", action="store_true")
    parser.add_argument("ids", nargs="*")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--full-page", action="store_true", help="OCR the full page without cropping")
    parser.add_argument("--kit", help="v2, v2.1 or v2.2 (default: kit in settings.json)")
    parser.add_argument("--prompts-dir", type=Path, help="another prompts folder, instead of --kit")
    args = parser.parse_args()
    try:
        args.prompts_dir = args.prompts_dir or kit_folder(args.kit or options()["kit"]) / "prompts"
        ocr = args.ocr or args.all
        if args.preflight or ocr or args.evaluate or args.synthetic:
            state = preflight()
            print(json.dumps(state), flush=True)
            if args.preflight:
                return 0
            guard(state)
            if input("Allow this local GPU run? Type OK: ").strip() != "OK":
                return 2
            guard(preflight())
            engine = PaddleEngine() if ocr or args.synthetic else None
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
        accepted = dict(results)
        if ocr:
            process(args.week, args.prompts_dir, results, engine, args.force, crop=not args.full_page)
        if args.evaluate or args.all or args.approvals:
            from pipeline.batch_eval import Batch
            batch = Batch(args.week, args.prompts_dir, force=args.force)
            if args.approvals:
                refused = batch.approvals()
            else:
                # A record with blank pages is still evaluated, then held for a faculty check.
                results = accepted
                refused = batch.run(results)
            for sid, why in refused.items():
                print(f"{sid} not approved: {why}")
            print("Approval list:", batch.out / "review.csv")
    except (Halt, PackageNotFoundError, EOFError, OSError, ValueError, csv.Error, subprocess.TimeoutExpired) as exc:
        parser.error(str(exc))
    for sid, status in results.items():
        print(sid, status)
    return int(any(status in {"needs_review", "write_failed", "pending"} for status in results.values()))


if __name__ == "__main__":
    raise SystemExit(main())
