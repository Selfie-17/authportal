"""Prepare a local copy of one RGUKT academic week ZIP for faculty review.

The export contains only student and file IDs. Supply the actual course, week,
semester and work ID from the same portal week. Never merge exports.
"""
import argparse
import hashlib
import io
import json
import re
import stat
import unicodedata
import zipfile
import zlib
from pathlib import Path

# AcademicWorkService caps hand-ins at 20 files of 20 MiB each.
MAX_FILE = 20 * 1024**2
MAX_BATCH = 2 * 1024**3
MAX_SOURCE = 50_000_000
SOURCE = set(".c .cc .cpp .h .hpp .py .java .js .jsx .ts .tsx .html .css .sql "
             ".xml .ipynb .r .php .jsp .m".split())
# Written notes, never graded. They are listed in the report so that a teacher can look at them.
NOTES = {".md", ".txt"}
STUDENT = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,31}")
FILE = re.compile(r"([1-9][0-9]{0,18})-(.+)")


def _name(entry):
    name = entry.orig_filename.removesuffix("/")
    kind = stat.S_IFMT(entry.external_attr >> 16)
    if (not name.isprintable() or "\\" in name or ":" in name
            or any(p in ("", ".", "..") for p in name.split("/"))
            or kind not in (0, stat.S_IFDIR if entry.is_dir() else stat.S_IFREG)
            or (entry.is_dir() and entry.file_size)
            or entry.flag_bits & 1
            or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)):
        raise ValueError("Unsafe ZIP path, special file, encryption or unsupported compression")
    return name


def _groups(batch):
    entries = batch.infolist()
    if len(entries) > 20000 or sum(e.file_size for e in entries) > MAX_BATCH:
        raise ValueError("Week export exceeds 20,000 entries or 2 GiB expanded")
    students, aliases, ids = {}, {}, set()
    for entry in entries:
        name = _name(entry)
        student, _, filename = name.partition("/")
        if (not STUDENT.fullmatch(student)
                or aliases.setdefault(student.lower(), student) != student):
            raise ValueError("Invalid or case-ambiguous student ID")
        files = students.setdefault(student, [])
        if entry.is_dir() and not filename:
            continue
        match = FILE.fullmatch(filename)
        if (entry.is_dir() or not match or "/" in filename or len(filename.encode()) > 255
                or match[1] in ids):
            raise ValueError("Expected studentID/uniqueFileID-filename from the academic week export")
        ids.add(match[1])
        files.append((int(match[1]), match[2], entry))
    if not ids:
        raise ValueError("No hand-ins in week export")
    return students


def _lines(value):
    return isinstance(value, str) or (isinstance(value, list) and all(isinstance(v, str) for v in value))


def _valid_cell(cell):
    if not isinstance(cell, dict) or cell.get("cell_type") not in ("code", "markdown", "raw"):
        return False
    outputs = cell.get("outputs", [])
    if not _lines(cell.get("source")) or not isinstance(outputs, list):
        return False
    for item in outputs:
        if not isinstance(item, dict) or not isinstance(item.get("data", {}), dict):
            return False
        if not all(_lines(s) for s in (item.get("text", ""), item.get("traceback", ""),
                                       item.get("data", {}).get("text/plain", ""))):
            return False
    return True


def _source(name, raw, seen):
    if Path(name).suffix.lower() not in SOURCE:
        raise ValueError("Unsupported file type. Use a separate PDF and source files only")
    key = unicodedata.normalize("NFC", name).casefold()
    if key in seen:
        raise ValueError("Duplicate source filename")
    seen.add(key)
    text = raw.decode("utf-8-sig")
    if not text.strip() or "\x00" in text or raw.startswith((b"%PDF-", b"MZ", b"\x7fELF", b"PK\x03\x04")):
        raise ValueError("Empty or binary source file")
    if key.endswith(".ipynb"):
        doc = json.loads(text)
        cells = doc.get("cells") if isinstance(doc, dict) else None
        if not isinstance(cells, list) or not cells or not all(map(_valid_cell, cells)):
            raise ValueError("Missing or malformed notebook cells")


def _source_zip(raw, seen, remaining):
    with zipfile.ZipFile(io.BytesIO(raw)) as source:
        entries = source.infolist()
        size = sum(e.file_size for e in entries)
        if size > remaining or len(entries) > 500:
            raise ValueError("Source archive exceeds the expansion or entry limit")
        members = []
        for entry in entries:
            name = _name(entry)
            if not entry.is_dir():
                _source(name, source.read(entry), seen)
                members.append(name)
        if not members:
            raise ValueError("No source files in ZIP")
        return size, members


def _prepare_student(batch, out, student, files, *, structured=False):
    (out / student).mkdir(mode=0o700)
    issues, code, pdfs, records, notes = [], [], [], [], []
    seen = set()
    remaining = MAX_SOURCE
    if len(files) > 20:
        issues.append("More than 20 files in hand-in")
    for number, original, entry in sorted(files):
        relative = f"{student}/{number}-{Path(entry.filename).name}" if structured else entry.filename
        record = dict(file_id=number, filename=original, size=entry.file_size)
        records.append(record)
        if Path(original).suffix.lower() in NOTES:
            record["not_evaluated"] = True
            notes.append(Path(original).name)
            continue
        if len(Path(relative).name.encode())>255:
            issues.append(f"File {number} name too long")
            continue
        if not 0 < entry.file_size <= MAX_FILE or len(files) > 20:
            issues.append(f"File {number} excluded by portal size or count limits")
            continue
        raw = batch.read(entry)
        record["sha256"] = hashlib.sha256(raw).hexdigest()
        ext = Path(original).suffix.lower()
        try:
            if ext == ".pdf":
                if not raw.startswith(b"%PDF-") or b"%%EOF" not in raw[-2048:]:
                    raise ValueError("Missing PDF header or end marker")
                pdfs.append(relative)
            elif ext == ".zip":
                size, members = _source_zip(raw, seen, remaining)
                remaining -= size
                record["members"] = members
                code.append(relative)
            else:
                remaining -= len(raw)
                if remaining < 0:
                    raise ValueError("Source files exceed 50 MB expanded")
                _source(original, raw, seen)
                # The analyser displays the portal's file ID prefix on direct sources.
                display = unicodedata.normalize("NFC", Path(relative).name).casefold()
                if display in seen:
                    raise ValueError("Ambiguous source reference")
                seen.add(display)
                code.append(relative)
        except (UnicodeError, json.JSONDecodeError, RecursionError):
            issues.append(f"File {number} has invalid UTF-8 or notebook JSON")
            continue
        except (zipfile.BadZipFile, RuntimeError, EOFError, zlib.error):
            issues.append(f"File {number} has unreadable ZIP content")
            continue
        except ValueError as exc:
            issues.append(f"File {number} excluded. {exc}")
            continue
        with (out / relative).open("xb") as dest:
            dest.write(raw)
        record["path"] = relative
    if len(pdfs) != 1:
        issues.append(f"Expected one PDF, found {len(pdfs)}")
    if not code:
        issues.append("Missing valid source code")
    return dict(student_id=student, status="needs_review" if issues else "ready",
                issues=issues, pdf=pdfs[0] if len(pdfs) == 1 else None, code=code, files=records, notes=notes)


def prepare(archive, out, *, course, week, semester, work_id):
    """Write a new private output directory. All manifest paths are relative to it."""
    archive, out = Path(archive), Path(out)
    if not course.strip() or week < 1 or semester not in (1, 2) or work_id < 1:
        raise ValueError("Supply the course, positive week and work ID, and semester 1 or 2")
    if archive.stat().st_size > MAX_BATCH:
        raise ValueError("Week export exceeds 2 GiB")
    with zipfile.ZipFile(archive) as batch:
        groups = _groups(batch)
        out.mkdir(mode=0o700, parents=True, exist_ok=False)
        students = [_prepare_student(batch, out, sid, files) for sid, files in sorted(groups.items())]
    manifest = dict(course=course.strip(), week=week, semester=semester, work_id=work_id,
                    students=students)
    with (out / "manifest.json").open("x", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("out", type=Path, help="new private output directory")
    parser.add_argument("--course", required=True)
    parser.add_argument("--week", required=True, type=int)
    parser.add_argument("--semester", required=True, type=int, choices=(1, 2))
    parser.add_argument("--work-id", required=True, type=int)
    args = parser.parse_args()
    try:
        rows = prepare(**vars(args))["students"]
    except (OSError, ValueError, zipfile.BadZipFile, RuntimeError, EOFError, zlib.error) as error:
        parser.error(str(error))
    ready = sum(s["status"] == "ready" for s in rows)
    print(f"{ready} ready, {len(rows) - ready} need review. See {args.out / 'manifest.json'}")
