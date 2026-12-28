"""Static normalization of Python submissions (.py, .ipynb, .zip, mixed).

Never executes student-submitted code. Enforces safe ZIP extraction, path
traversal checks, duplicate detection, and size/file-count limits.
"""
from dataclasses import dataclass, field
import hashlib
import io
import json
from pathlib import Path
import re
import stat
import unicodedata
import zipfile
import zlib

from weekly import MAX_FILE, MAX_SOURCE, _name, _valid_cell

MAX_ZIP_FILES = 500
MAX_EXTRACTED_FILES = 100
PYTHON_EXTS = frozenset({".py", ".ipynb"})
HEADER_HINT = re.compile(
    r"(?im)^[ \t]*(?:#+[ \t]*)?"
    r"(?:q(?:uestion)?|problem|program|ex(?:ercise)?)[ \t]*(?:no\.?|number)?[.: #_\-]*(\d{1,3})\b"
)


@dataclass
class SourceUnit:
    """One normalized Python source file written inside a private scratch dir."""
    path: Path
    display_name: str
    origin_format: str
    origin_name: str
    cell_count: int = 0
    cell_map: list = field(default_factory=list)

    @property
    def virtual_name(self):
        # report_checks._index treats names ending in '.ipynb' as raw notebook JSON
        # with "Cell N" markers. Append '.py' for normalized extracted notebook Python
        # so line-range checks stay strict while preserving original filename traceability.
        if self.display_name.lower().endswith(".ipynb"):
            return self.display_name + ".py"
        return self.display_name


@dataclass
class NormalizedSubmission:
    units: list
    raw_formats: list
    issues: list = field(default_factory=list)
    skipped_files: list = field(default_factory=list)
    is_python_only: bool = True
    total_bytes: int = 0

    @property
    def paths(self):
        return [u.path for u in self.units]


def _safe_filename(name):
    if not name or not name.isprintable() or "\\" in name or ":" in name:
        raise ValueError("Unsafe source filename")
    parts = name.split("/")
    if any(p in ("", ".", "..") for p in parts):
        raise ValueError("Unsafe relative path")
    return "/".join(parts)


def _dedupe_key(name):
    return unicodedata.normalize("NFC", name).casefold()


def _cell_text(value):
    return value if isinstance(value, str) else "".join(value)


def _extract_notebook_python(raw, origin_name):
    """Extract Python code cells in order, ignoring markdown for code grading.

    Returns (python_source, cell_count, cell_map) or raises ValueError for
    malformed notebooks. Never executes notebook code.
    """
    text = raw.decode("utf-8-sig")
    if "\x00" in text:
        raise ValueError("Binary content in notebook")
    try:
        doc = json.loads(text)
    except (json.JSONDecodeError, RecursionError) as exc:
        raise ValueError("Malformed notebook JSON") from exc
    cells = doc.get("cells") if isinstance(doc, dict) else None
    if not isinstance(cells, list) or not cells or not all(_valid_cell(c) for c in cells):
        raise ValueError("Missing or malformed notebook cells")

    metadata = doc.get("metadata") if isinstance(doc.get("metadata"), dict) else {}
    lang = ((metadata.get("kernelspec") or {}).get("language")
            or (metadata.get("language_info") or {}).get("name")
            or "python")
    if str(lang).strip().lower() not in ("", "python", "python3", "py"):
        raise ValueError(f"Unsupported notebook language: {lang}")

    chunks = []
    cell_map = []
    line_no = 1
    code_count = 0
    for idx, cell in enumerate(cells, 1):
        ctype = cell["cell_type"]
        if ctype != "code":
            # Markdown and raw cells are intentionally excluded from executable code grading.
            continue
        code_count += 1
        src = _cell_text(cell.get("source", ""))
        src_lines = src.splitlines()
        marker = f"# [notebook cell {idx} execution={cell.get('execution_count')}]"
        chunks.append(marker)
        cell_map.append(dict(
            cell_index=idx,
            execution_count=cell.get("execution_count"),
            start_line=line_no,
            end_line=line_no + len(src_lines),
            has_outputs=bool(cell.get("outputs")),
        ))
        line_no += 1
        if src_lines:
            chunks.extend(src_lines)
            line_no += len(src_lines)
        chunks.append("")
        line_no += 1

    if code_count == 0 or not any(line.strip() and not line.startswith("# [notebook cell ")
                                  for line in chunks):
        raise ValueError("Notebook contains no Python code cells")
    return "\n".join(chunks).rstrip() + "\n", code_count, cell_map


def _validate_py_bytes(raw):
    if not raw or len(raw) > MAX_FILE:
        raise ValueError("Source file exceeds size limit or is empty")
    if raw.startswith((b"%PDF-", b"MZ", b"\x7fELF", b"PK\x03\x04")):
        raise ValueError("Binary content disguised as Python source")
    text = raw.decode("utf-8-sig")
    if "\x00" in text:
        raise ValueError("NUL byte in Python source")
    if not text.strip():
        raise ValueError("Empty Python source file")
    return text


def _write_unit(out_dir, index, display_name, text, origin_format, origin_name,
                cell_count=0, cell_map=None):
    # Preserve stem/suffix safely in a flat private scratch file while retaining
    # the original relative path in display_name for traceability.
    stem = Path(display_name).stem
    safe_stem = re.sub(r"[^A-Za-z0-9._-]+", "_", stem).strip("._-") or f"source_{index}"
    target = out_dir / f"{index:03d}__{safe_stem}.py"
    target.write_text(text, encoding="utf-8")
    return SourceUnit(
        path=target,
        display_name=display_name,
        origin_format=origin_format,
        origin_name=origin_name,
        cell_count=cell_count,
        cell_map=cell_map or [],
    )


def _check_zip_entry(entry):
    name = _name(entry)
    kind = stat.S_IFMT(entry.external_attr >> 16)
    if kind == stat.S_IFLNK:
        raise ValueError("Symlink entry blocked in ZIP")
    if name.startswith("/") or ".." in name.split("/") or "\\" in name or ":" in name:
        raise ValueError("Unsafe path blocked in ZIP")
    return _safe_filename(name)


def normalize_sources(paths, out_dir):
    """Normalize .py, .ipynb, .zip, and mixed submissions into scratch .py units.

    Original filenames, directory structure, and notebook cell provenance are
    preserved in each SourceUnit. Duplicate files (by normalized path or exact
    SHA-256) are skipped cleanly without double-processing.
    """
    out_dir = Path(out_dir)
    out_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    raw_formats = sorted({Path(p).suffix.lower() or "(none)" for p in paths})
    result = NormalizedSubmission(units=[], raw_formats=raw_formats)
    seen_names = set()
    seen_hashes = set()
    remaining_bytes = MAX_SOURCE

    def add_bytes(display_name, raw, origin_format, origin_name):
        nonlocal remaining_bytes
        if len(result.units) >= MAX_EXTRACTED_FILES:
            result.issues.append(f"Exceeded {MAX_EXTRACTED_FILES} extracted source files limit.")
            result.skipped_files.append(display_name)
            return
        safe_name = _safe_filename(display_name)
        ext = Path(safe_name).suffix.lower()
        if ext not in PYTHON_EXTS:
            result.is_python_only = False
            result.skipped_files.append(safe_name)
            return
        key = _dedupe_key(safe_name)
        if key in seen_names:
            result.skipped_files.append(safe_name)
            return
        digest = hashlib.sha256(raw).hexdigest()
        if digest in seen_hashes:
            result.skipped_files.append(safe_name)
            return
        if len(raw) > MAX_FILE or len(raw) > remaining_bytes:
            result.issues.append(f"Source file {Path(safe_name).name} exceeds size limit.")
            result.skipped_files.append(safe_name)
            return
        try:
            if ext == ".ipynb":
                text, cell_count, cell_map = _extract_notebook_python(raw, origin_name)
            else:
                text = _validate_py_bytes(raw)
                cell_count, cell_map = 0, []
        except (UnicodeError, ValueError) as exc:
            result.issues.append(f"Invalid {ext} source {Path(safe_name).name}: {exc}")
            result.skipped_files.append(safe_name)
            return
        remaining_bytes -= len(raw)
        result.total_bytes += len(raw)
        seen_names.add(key)
        seen_hashes.add(digest)
        result.units.append(_write_unit(
            out_dir, len(result.units) + 1, safe_name, text,
            origin_format, origin_name, cell_count, cell_map,
        ))

    for raw_path in paths:
        path = Path(raw_path)
        ext = path.suffix.lower()
        if ext == ".zip":
            try:
                raw_zip = path.read_bytes()
                if len(raw_zip) > MAX_SOURCE:
                    raise ValueError("ZIP file exceeds 50 MB limit")
                with zipfile.ZipFile(io.BytesIO(raw_zip)) as zf:
                    entries = zf.infolist()
                    if len(entries) > MAX_ZIP_FILES:
                        raise ValueError(f"ZIP exceeds {MAX_ZIP_FILES} entries limit")
                    expanded = sum(e.file_size for e in entries)
                    if expanded > remaining_bytes:
                        raise ValueError("ZIP expanded size exceeds 50 MB limit")
                    # Reject unsafe entries before extracting anything.
                    safe_entries = []
                    for entry in entries:
                        name = _check_zip_entry(entry)
                        if entry.is_dir():
                            continue
                        # Ignore macOS metadata folders safely.
                        if name.startswith("__MACOSX/") or Path(name).name.startswith("._"):
                            result.skipped_files.append(name)
                            continue
                        safe_entries.append((name, entry))
                    for name, entry in safe_entries:
                        add_bytes(name, zf.read(entry), ".zip", path.name)
            except (OSError, zipfile.BadZipFile, RuntimeError, EOFError, zlib.error, ValueError) as exc:
                result.is_python_only = False
                result.issues.append(f"Unsafe or unreadable ZIP {path.name}: {exc}")
        elif ext in PYTHON_EXTS:
            try:
                add_bytes(path.name, path.read_bytes(), ext, path.name)
            except OSError as exc:
                result.issues.append(f"Unable to read source file {path.name}: {exc}")
        else:
            result.is_python_only = False
            result.skipped_files.append(path.name)

    return result
