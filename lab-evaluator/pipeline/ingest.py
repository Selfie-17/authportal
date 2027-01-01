"""Local Phase 1 inventory. Never import, render or run a submission."""
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile

BASE = Path(__file__).resolve().parents[1]
KIT = BASE / "reference/v2"
CODE = {".ipynb", ".py", ".c", ".h", ".java", ".html", ".htm", ".css",
        ".js", ".mjs", ".jsx", ".ts", ".tsx", ".php", ".json"}
LIMIT = 128 * 1024 * 1024
FORMAT = 2
# V2.1 has one prompt and one schema for each of these. V2 has none of them.
V21 = ("question_goal", "record_finder", "upload_finder", "program_test", "second_look", "viva_task")
# V2.2 has these as well. It also reads every record page a second time (second_reading.py).
V22 = ("output_test", "output_choice", "line_repair", "manual_match")
DEFAULTS = {"model": "qwen3.5:9b", "kit": "v2", "basic_python_profile": None,
            "basic_python_profile_is_temporary": False,
            "v0": "0.4"}  # "0.1" brings the first v0 back: its program tests, repeats, page reading and context size


def identifier(value):
    if not isinstance(value, str) or not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,99}", value):
        raise ValueError("invalid week, student or profile identifier")
    return value


def directory(path, create=False):
    if create:
        path.mkdir(exist_ok=True, mode=0o700)
    if not stat.S_ISDIR(path.lstat().st_mode):
        raise ValueError("expected a directory without links")
    return path


def read(path, limit=LIMIT):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > limit:
        raise ValueError("linked, oversized or non-regular file")
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), "rb") as f:
        data = f.read(limit + 1)
    if not data or len(data) > limit:
        raise ValueError("empty or oversized file")
    return data


def digest(data):
    return hashlib.sha256(data).hexdigest()


def pdf_pages(data):
    if not data.startswith(b"%PDF-"):
        raise ValueError("invalid PDF header")
    result = subprocess.run(["/usr/bin/pdfinfo", "-"], input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=30, env={"LC_ALL": "C"})
    pages = re.search(rb"^Pages:\s+([0-9]+)\s*$", result.stdout, re.M)
    if result.returncode or not pages or int(pages[1]) < 1:
        raise ValueError("unreadable PDF")
    return int(pages[1])


def load_json(data):
    try:
        return json.loads(data.decode("utf-8-sig"))
    except (UnicodeError, ValueError, RecursionError):
        raise ValueError("invalid JSON") from None


def options(path=None):
    """Read settings.json. A missing file or key means the default."""
    path = path or BASE / "settings.json"
    if not os.path.lexists(path):
        return dict(DEFAULTS)
    found = load_json(read(path, 65536))
    if not isinstance(found, dict) or set(found) - set(DEFAULTS):
        raise ValueError("settings.json has an unknown setting")
    result = {**DEFAULTS, **found}
    if not isinstance(result["model"], str) or not result["model"]:
        raise ValueError("settings.json needs a model name")
    if result["v0"] not in ("0.1", "0.2", "0.3", "0.4"):
        raise ValueError("settings.json names an unknown version of v0")
    return result


def kit_folder(name):
    """reference/v2, reference/v2.1 or reference/v2.2. A wrong name never falls back to another version."""
    folder = BASE / "reference" / identifier(name)
    if not (folder / "output_schema.json").is_file():
        raise ValueError(f"unknown kit {name}")
    return folder


def settings(folder, prompts, chosen_options=None):
    config = load_json(read(folder / "week.json", 65536))
    if not isinstance(config, dict):
        raise ValueError("expected a week.json object")
    ids = config.get("experiment_ids")
    if (not isinstance(ids, list) or not ids or
            any(not isinstance(i, str) or not i.strip() or i != i.strip() for i in ids)
            or len(set(ids)) != len(ids)):
        raise ValueError("provide unique nonempty experiment_ids")
    profile = requested = identifier(config.get("lab_profile"))
    temporary = False
    if requested == "basic_python":
        # V2 has no such profile. The user chooses a substitute. Never guess it.
        chosen_options = chosen_options or options()
        profile, temporary = (chosen_options[k] for k in ("basic_python_profile", "basic_python_profile_is_temporary"))
        if profile is None:
            raise ValueError("V2 has no basic Python profile. Ask which profile to use, "
                             "then set basic_python_profile in settings.json.")
        profile = identifier(profile)
    prompts = directory(Path(prompts))
    if not (prompts / profile).exists():
        raise ValueError("unknown lab_profile. V2 has no basic Python profile. Ask which profile to use.")
    chosen = directory(prompts / profile)
    assets = [chosen / "code_reader.md", chosen / "evaluator.md",
              directory(prompts.parent / "lab_profiles") / (profile + ".md")]
    assets += [prompts.parent / name for name in
               ("code_reader_schema.json", "report_transcription_schema.json", "output_schema.json",
                "validate_output.py")]
    assets += [p for n in V21 + V22 for p in (chosen / f"{n}.md", prompts.parent / f"{n}_schema.json") if os.path.lexists(p)]
    manual = read(folder / "manual.pdf")
    return {"week": folder.name, "lab_profile": profile, "requested_profile": requested, "temporary_profile": bool(temporary), "experiment_ids": ids,
            "version": identifier(prompts.parent.name),
            "kit_hashes": {p.name: digest(read(p)) for p in assets},
            "manual": {"sha256": digest(manual), "pages": pdf_pages(manual)}}


def roster(folder):
    path = folder / "students.csv"
    if not os.path.lexists(path):
        return {}
    rows = csv.reader(read(path, 2**20).decode("utf-8-sig").splitlines(), strict=True)
    if next(rows, None) != ["id", "email"]:
        raise ValueError("expected CSV header id,email")
    emails = {}
    for row in rows:
        if len(row) != 2 or identifier(row[0]) in emails or not re.fullmatch(r"[^@\s]+@[^@\s]+", row[1]):
            raise ValueError("invalid or duplicate student CSV row")
        emails[row[0]] = row[1]
    return emails


def files(folder, depth=0):
    if depth > 12:
        raise ValueError("too many nested folders")
    for item in sorted(directory(folder).iterdir()):
        if stat.S_ISDIR(item.lstat().st_mode):
            yield from files(item, depth + 1)
        else:
            yield item


def inventory(folder):
    entries = []
    size = reports = 0
    for item in files(folder):
        ext = item.suffix.lower()
        if ext not in CODE | {".pdf"}:
            raise ValueError("unsupported file in submission")
        if len(entries) >= 500:
            raise ValueError("too many files")
        data = read(item, LIMIT - size)
        size += len(data)
        entry = {"path": item.relative_to(folder).as_posix(), "sha256": digest(data),
                 "bytes": len(data)}
        if ext == ".pdf":
            entry["pages"] = pdf_pages(data)
            reports += 1
        else:
            if b"\0" in data or not data.decode("utf-8-sig").strip():
                raise ValueError("expected nonempty UTF-8 source")
            if ext == ".ipynb":
                book = load_json(data)
                cells = book.get("cells") if isinstance(book, dict) else None
                if not isinstance(cells, list) or not cells or any(
                    not isinstance(c, dict) or c.get("cell_type") not in ("code", "markdown", "raw")
                    or not isinstance(c.get("source"), (list, str))
                    or not all(isinstance(line, str) for line in c["source"])
                    or not isinstance(c.get("outputs", []), list) for c in cells
                ):
                    raise ValueError("invalid notebook cells")
        entries.append(entry)
    if reports != 1:
        raise ValueError("expected exactly one report PDF")
    return entries


def has_code(entries):
    """False when any code exists only as handwriting in the report."""
    return any(Path(e["path"]).suffix.lower() in CODE - {".json"} for e in entries)


def save(path, record, force):
    data = (json.dumps(record, sort_keys=True, indent=2) + "\n").encode()
    return replace(path, data, force) or record.get("status", "saved")


def replace(path, data, force=False):
    """Write a private file atomically. Return "skipped" if it already matches."""
    if os.path.lexists(path):
        if not stat.S_ISREG(path.lstat().st_mode):
            raise ValueError("invalid manifest destination")
        if not force and path.read_bytes() == data:
            return "skipped"
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
        try:
            f.write(data)
            f.flush()
            os.replace(f.name, path)
        finally:
            Path(f.name).unlink(missing_ok=True)
    return None


def ingest(week, selected=(), force=False, prompts=KIT / "prompts", base=BASE, chosen_options=None):
    folder = directory(directory(base / "input") / identifier(week))
    config = settings(folder, prompts, chosen_options)
    emails = roster(folder)
    names = set(emails)
    invalid = 0
    for item in folder.iterdir():
        if item.name not in ("manual.pdf", "week.json", "students.csv"):
            try:
                names.add(identifier(item.name))
            except ValueError:
                invalid += 1
    targets = sorted(set(map(identifier, selected)) or names)
    if (not targets and not invalid) or set(targets) - names:
        raise ValueError("empty batch or unknown student ID")
    out = directory(base / "work", True)
    for component in (config["version"], week):
        out = directory(out / component, True)
    # Avoid printing untrusted paths or using them as output names.
    results = {f"[invalid-entry-{i + 1}]": "needs_review"
               for i in range(0 if selected else invalid)}
    for sid in targets:
        record = dict(config, student_id=sid, manifest_version=FORMAT)
        try:
            record["files"] = inventory(folder / sid)
            record["code_uploaded"] = has_code(record["files"])
            record["status"] = "ingested"
        except (OSError, ValueError, subprocess.TimeoutExpired) as exc:
            record.update(status="needs_review", reason=str(exc) if type(exc) is ValueError
                          else "missing, unreadable or timed-out input")
        try:
            path = directory(out / sid, True) / "ingest.json"
            results[sid] = save(path, record, force or record["status"] == "needs_review")
        except (OSError, ValueError):
            results[sid] = "write_failed"
    return results
