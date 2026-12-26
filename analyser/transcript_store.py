"""Persistent workstation OCR evidence, independent of grading and job scratch space."""
import hashlib
import json
import logging
import os
from pathlib import Path
import tempfile

import jsonschema

from reader import INSTRUCTION, MODEL, OCR_VERSION

log = logging.getLogger("evaluation")


def default_root():
    return Path.home() / ".local" / "share" / "rgukt-evaluator" / "transcripts"


def encode(value):
    return json.dumps(value, ensure_ascii=False, allow_nan=False, sort_keys=True).encode("utf-8")


def fingerprint(value):
    return hashlib.sha256(encode(value)).hexdigest()


def readable(report):
    sections = report["sections"]
    return bool(sections) and len(sections) == report["page_count"] and all(
        section["text"].strip() and section["legibility"] != "low"
        and "[illegible]" not in section["text"].lower() and "[?" not in section["text"]
        for section in sections)


class TranscriptStore:
    def __init__(self, root, schema):
        self.root = Path(root)
        self.validator = jsonschema.Draft202012Validator(schema)

    def key(self, row, pdf):
        meta = row["portal"]
        submission = [meta["work_id"], row["student_id"], meta["handin_id"], meta["revision"]]
        with pdf.open("rb") as stream:
            pdf_hash = hashlib.file_digest(stream, "sha256").hexdigest()
        return dict(submission=fingerprint(submission), pdf=pdf_hash, model=MODEL,
                    version=OCR_VERSION, instruction=fingerprint(INSTRUCTION))

    def path(self, key):
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        info = self.root.lstat()
        if (self.root.is_symlink() or not self.root.is_dir()
                or info.st_uid != os.getuid() or info.st_mode & 0o077):
            raise PermissionError("Private transcript directory required")
        return self.root / (fingerprint(key) + ".json")

    def valid(self, report):
        return (self.validator.is_valid(report) and readable(report)
                and all(s["pages"] == [n] and s["section_id"] == f"R{n}"
                        for n, s in enumerate(report["sections"], 1)))

    def load(self, key):
        try:
            path = self.path(key)
            if not path.exists():
                return None
            info = path.lstat()
            if (path.is_symlink() or not path.is_file() or info.st_uid != os.getuid()
                    or info.st_mode & 0o077):
                raise PermissionError("Unsafe transcript file")
            saved = json.loads(path.read_bytes())
            if isinstance(saved, dict) and saved.get("key") == key:
                report = saved.get("report")
                if (saved.get("digest") == fingerprint([key, report]) and self.valid(report)):
                    log.info("stage=transcription archive=hit pages=%d", report["page_count"])
                    return report
            log.warning("stage=transcription archive=invalid")
        except (OSError, ValueError, RecursionError) as exc:
            log.warning("stage=transcription archive=read_error type=%s", type(exc).__name__)
        return None

    def save(self, key, report):
        if not self.valid(report):
            return
        payload = encode(dict(key=key, report=report, digest=fingerprint([key, report])))
        try:
            path = self.path(key)
            temp = tempfile.NamedTemporaryFile(dir=self.root, delete=False)
            try:
                with temp:
                    temp.write(payload)
                    temp.flush()
                    os.fsync(temp.fileno())
                os.replace(temp.name, path)
            finally:
                Path(temp.name).unlink(missing_ok=True)
            log.info("stage=transcription archive=saved pages=%d", report["page_count"])
        except OSError as exc:
            # Storage faults must not discard a valid evaluation.
            log.warning("stage=transcription archive=write_error type=%s", type(exc).__name__)
