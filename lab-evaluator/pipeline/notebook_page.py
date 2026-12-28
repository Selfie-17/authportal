"""Read a notebook that was saved as a web page. The page is parsed as text and never opened or run.

Jupyter puts about 300 KB of its own styling into such a page. Only the cells and their saved outputs are the
student's work. If any visible text lies outside them, None is returned and the whole file is used as it is.
"""
from html.parser import HTMLParser
import re

VOID = set("area base br col embed hr img input link meta source track wbr".split())
BLOCK = set("p div li tr h1 h2 h3 h4 h5 h6 pre table ul ol blockquote".split())
MARK = re.compile(r"jp-Notebook-cell|\b(?:code|text)_cell\b[^\"]*\brendered\b")


class Page(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.stack, self.cells, self.lost, self.prompt = [], [], 0, ""

    def role(self):
        return self.stack[-1][1] if self.stack else None

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        names = set((attrs.get("class") or "").split())
        role = self.role()
        if role != "skip":
            if tag in ("style", "script", "title") or "anchor-link" in names:
                role = "skip"
            elif "jp-Notebook-cell" in names or names & {"code_cell", "text_cell"}:
                kind = "code" if names & {"jp-CodeCell", "code_cell"} else "raw" if "jp-RawCell" in names else "markdown"
                self.cells.append(dict(cell_type=kind, source="", outputs=[], execution_count=None))
                role = "cell"
            elif role is None:
                pass
            elif names & {"jp-InputPrompt", "input_prompt"}:
                role = "prompt"
            elif names & {"jp-OutputPrompt", "output_prompt"}:
                role = "skip"
            elif role == "cell" and names & {"jp-CodeMirrorEditor", "input_area", "jp-RenderedMarkdown", "text_cell_render", "jp-RawCell"}:
                role = "source"
            elif role == "cell" and names & {"jp-OutputArea-output", "output_subarea"}:
                self.cells[-1]["outputs"].append(dict(output_type="stream", text=""))
                role = "output"
            if role == "output" and tag in ("img", "svg", "canvas", "iframe"):
                self.cells[-1]["outputs"].append(dict(output_type="display_data", data={"image/png": ""}))
                if tag == "svg":
                    role = "skip"
            elif role == "source" and tag == "img":
                self.add("source", "[picture]")
        if tag in BLOCK or tag == "br":
            self.line(role)
        if tag in ("td", "th"):
            self.add(role, " ")
        if tag not in VOID:
            self.stack.append((tag, role))

    def handle_endtag(self, tag):
        if tag in VOID or not any(t == tag for t, _ in self.stack):
            return
        while self.stack:
            name, role = self.stack.pop()
            if role == "prompt" and self.role() != "prompt":
                number = re.search(r"\[\s*(\d+)\s*\]", self.prompt)
                self.cells[-1]["execution_count"], self.prompt = int(number[1]) if number else None, ""
            if name == tag:
                break
        if tag in BLOCK:
            self.line(role)

    def line(self, role):
        text = self.text(role)
        if text and not text.endswith("\n"):
            self.add(role, "\n")

    def text(self, role):
        if role == "source":
            return self.cells[-1]["source"]
        if role == "output":
            return next((o["text"] for o in reversed(self.cells[-1]["outputs"]) if "text" in o), "")
        return ""

    def add(self, role, data):
        if role == "source":
            self.cells[-1]["source"] += data
        elif role == "output":
            next(o for o in reversed(self.cells[-1]["outputs"]) if "text" in o)["text"] += data

    def handle_data(self, data):
        role = self.role()
        if role == "prompt":
            self.prompt += data
        elif role in ("source", "output"):
            # Outside <pre>, line breaks in the file are not line breaks on the page.
            if not any(t == "pre" for t, _ in self.stack):
                data = re.sub(r"\s+", " ", data)
                if not data.strip() and not self.text(role).strip():
                    return
            self.add(role, data)
        elif role != "skip":
            self.lost += len("".join(data.split()))


def notebook_page(text):
    """Return the notebook as Jupyter would store it, or None when this is any other web page."""
    if not MARK.search(text):
        return None
    page = Page()
    page.feed(text)
    page.close()
    if page.lost or not any(c["cell_type"] == "code" and c["source"].strip() for c in page.cells):
        return None
    for cell in page.cells:
        cell["source"] = cell["source"].strip("\n")
        cell["outputs"] = [o for o in cell["outputs"] if o["output_type"] != "stream" or o["text"].strip()]
        for output in cell["outputs"]:
            if "text" in output:
                output["text"] = output["text"].strip("\n")
    return dict(cells=page.cells)
