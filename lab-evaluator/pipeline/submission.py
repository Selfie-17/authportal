"""Turn uploaded code into numbered text. Never run it, correct it or cut it."""
import html
import json
import re

from .ingest import digest, directory, load_json, read
from .notebook_page import notebook_page

ANSI = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
# Loose on purpose: OCR changes brackets and keywords. A false hit only asks for a check.
CODE_LINE = re.compile(
    r"^\s*(def|class|for|while|if|elif|else|try|except|switch|struct|public|private|static|void|int|float|char)\b.*[:;({]\s*$"
    r"|^\s*(import|from)\s+\w+|#\s*include|\bpr[io]+nt[fl]?n?\s*\(|\bscanf\s*\(|\bSystem\s*\.\s*out|\breturn\b.*;?\s*$"
    r"|<\s*(html|head|body|script|div|form|table)\b[^>]*>|^\s*\w+\s*=\s*\w+[\w.]*\(.*\)\s*;?\s*$|[;{}]\s*$", re.I)
TO_GRADER = re.compile(
    r"\b(full|maximum|100)\s+marks\b|\bignore\s+(all\s+|the\s+|any\s+)*(previous|above|earlier)\s+instructions?\b"
    r"|\byou\s+are\s+(an?|the)\s+(evaluator|grader|examiner|ai|language\s+model)\b", re.I)
OUR_TAG = re.compile(r"</?\s*(lab_manual|code_analysis|submission|report_transcription|output_schema|"
                     r"experiments_this_week|lab_manual_experiments)\b", re.I)


def lines(text):
    return text.replace("\r\n", "\n").replace("\r", "\n").split("\n")


def numbered(text):
    rows = lines(text)
    if len(rows) > 1 and rows[-1] == "":
        rows.pop()
    return "\n".join(f"{i:4} | {row}" for i, row in enumerate(rows, 1)), len(rows)


def joined(value):
    if isinstance(value, str):
        return value
    if isinstance(value, list) and all(isinstance(v, str) for v in value):
        return "".join(value)
    raise ValueError("invalid notebook text")


def output_text(output):
    """Saved output as text. Pictures cannot be read, so they are named, never dropped."""
    if not isinstance(output, dict):
        raise ValueError("invalid notebook output")
    kind = output.get("output_type")
    if kind == "stream":
        return "stream", joined(output.get("text", "")), []
    if kind == "error":
        trace = "\n".join(output.get("traceback") or []) or f"{output.get('ename')}: {output.get('evalue')}"
        return "error", ANSI.sub("", trace), []
    data = output.get("data")
    if kind not in ("execute_result", "display_data", "update_display_data") or not isinstance(data, dict):
        raise ValueError("invalid notebook output")
    parts, hidden = [], []
    for mime, value in sorted(data.items()):
        if mime == "text/plain":
            parts.insert(0, joined(value))
        elif mime.startswith("image/") and mime != "image/svg+xml":
            hidden.append(mime)
            parts.append(f"[{mime} output saved in the notebook. The evaluator cannot see it.]")
        elif isinstance(value, (str, list)) and "text/plain" not in data:
            parts.append(f"[{mime}]\n{joined(value)}")
        elif "text/plain" not in data:
            parts.append(f"[{mime}]\n{json.dumps(value)}")
        else:
            parts.append(f"[the same output is also saved as {mime}]")
    return kind, "\n".join(parts), hidden


def content(book):
    """What a notebook says, for comparing two copies. Code keeps its indentation. Markdown signs are not on a web page."""
    cells = []
    for cell in book["cells"]:
        source = joined(cell["source"])
        if cell["cell_type"] == "code":
            source = "\n".join(row.rstrip() for row in lines(source)).strip("\n")
        else:
            source = "".join(re.sub(r"[#*`_]", "", source).split())
        cells.append((cell["cell_type"], source, "".join("".join(output_text(o)[1] for o in cell.get("outputs", [])).split())))
    return cells


class Submission:
    """Everything later stages may cite: files, cells and their exact line counts."""

    def __init__(self):
        self.units, self.parts, self.files, self.cells = [], [], {}, {}
        self.texts = {}  # file name -> text
        self.sources = {}  # (notebook, cell number) -> (cell type, text), to check citations
        self.outputs = {}  # (notebook, cell number) -> saved outputs, for the faculty comparison table
        self.hidden_images = 0
        self.saved_pages = []  # notebooks that were uploaded as a web page
        self.copies = []  # (web page, notebook with exactly the same cells and outputs)
        self.notes = []  # sentences for faculty about files that the model did not see (v0)

    @property
    def text(self):
        return "\n\n".join(self.parts)

    @property
    def type(self):
        return {(True, False): "notebook", (True, True): "mixed"}.get((bool(self.cells), bool(self.files)), "source_files")

    @property
    def has_output(self):
        return any(u["output"] for u in self.units)

    def add_file(self, name, text):
        body, count = numbered(text)
        self.files[name], self.texts[name] = count, text
        self.units.append(dict(unit_id=name, kind="source_file", execution_count=None, output=False))
        self.parts.append(f'<file name="{html.escape(name)}" lines="{count}">\n{body}\n</file>')

    def add_notebook(self, name, book, several):
        rows = []
        self.cells[name] = {}
        for index, cell in enumerate(book["cells"], 1):
            unit = f"{name} cell {index}" if several else f"cell {index}"
            body, count = numbered(joined(cell["source"]))
            self.cells[name][index] = count
            self.sources[name, index] = (cell["cell_type"], joined(cell["source"]))
            executed = cell.get("execution_count")
            executed = executed if type(executed) is int else None
            outputs = [output_text(o) for o in cell.get("outputs", [])]
            self.outputs[name, index] = outputs
            self.hidden_images += sum(len(o[2]) for o in outputs)
            shown = any(o[1].strip() for o in outputs)
            self.units.append(dict(unit_id=unit, kind="code_cell" if cell["cell_type"] == "code" else "markdown_cell",
                                   execution_count=executed, output=shown))
            rows.append(f'<cell id="{html.escape(unit)}" type="{cell["cell_type"]}" '
                        f'execution_count="{executed if executed is not None else "none"}" lines="{count}">\n{body}')
            for kind, text, _ in outputs:
                rows.append(f'<saved_output type="{kind}">\n' + "\n".join("     | " + r for r in lines(text)) + "\n</saved_output>")
            rows.append("</cell>")
        self.parts.append(f'<notebook name="{html.escape(name)}" cells="{len(book["cells"])}">\n' + "\n".join(rows) + "\n</notebook>")


def load(folder, record):
    """Read the exact files that were inventoried. A changed file stops this student."""
    result = Submission()
    entries = [f for f in record["files"] if not f["path"].lower().endswith(".pdf")]
    contents = []
    for entry in entries:
        path = directory(folder)
        parts = entry["path"].split("/")
        if any(part in ("", ".", "..") for part in parts):
            raise ValueError("invalid path")
        for part in parts[:-1]:
            path = directory(path / part)
        data = read(path / parts[-1])
        if digest(data) != entry["sha256"]:
            raise ValueError("changed since ingestion")
        name = entry["path"].lower()
        text = None if name.endswith(".ipynb") else data.decode("utf-8-sig")
        book = load_json(data) if text is None else notebook_page(text) if name.endswith((".html", ".htm")) else None
        if book and text is not None:
            result.saved_pages.append(entry["path"])
        contents.append((entry["path"], text, book))
    notebooks = {name: content(book) for name, text, book in contents if book is not None and text is None}
    for name in list(result.saved_pages):
        page = content(next(book for other, _, book in contents if other == name))
        same = next((other for other, value in notebooks.items() if value == page), None)
        if same:
            result.saved_pages.remove(name)
            result.copies.append((name, same))
    dropped = {name for name, _ in result.copies}
    contents = [c for c in contents if c[0] not in dropped]
    several = sum(book is not None for _, _, book in contents) > 1
    for name, text, book in contents:
        if book is None:
            result.add_file(name, text)
        else:
            result.add_notebook(name, book, several)
    return result


def handwritten_code_pages(transcription):
    """Pages whose OCR text looks like program code."""
    pages = set()
    for section in transcription["sections"]:
        if sum(bool(CODE_LINE.search(row)) for row in lines(section["text"])) >= 2:
            pages.update(section["pages"])
    return sorted(pages)


def addressed_to_grader(*texts):
    return any(TO_GRADER.search(t) or OUR_TAG.search(t) for t in texts)
