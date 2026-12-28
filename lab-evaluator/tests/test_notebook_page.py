"""Notebooks saved as web pages, in both layouts that Jupyter writes. Invented content only."""
import json
from pathlib import Path
import tempfile
import unittest

from pipeline.ingest import digest
from pipeline.notebook_page import notebook_page
from pipeline.submission import load

STYLE = "<style>" + ".jp-x{color:red}\n" * 20000 + "</style><script>var hidden = 1;</script>"
LAB = f"""<!DOCTYPE html><html><head><title>lab</title>{STYLE}</head><body class="jp-Notebook"><main>
<div class="jp-Cell jp-MarkdownCell jp-Notebook-cell"><div class="jp-InputPrompt jp-InputArea-prompt"></div>
<div class="jp-RenderedHTMLCommon jp-RenderedMarkdown jp-MarkdownOutput"><h2 id="q">Question 1<a class="anchor-link" href="#q">¶</a></h2><p>Add two
numbers.</p></div></div>
<div class="jp-Cell jp-CodeCell jp-Notebook-cell"><div class="jp-InputPrompt jp-InputArea-prompt">In&nbsp;[7]:</div>
<div class="jp-CodeMirrorEditor jp-Editor"><div class="highlight hl-ipython3"><pre><span class="k">for</span> i <span>in</span> range(2):
    <span class="nb">print</span>(i <span class="o">&lt;</span> 1)
</pre></div></div><div class="jp-OutputArea-child"><div class="jp-OutputPrompt jp-OutputArea-prompt">Out[7]:</div>
<div class="jp-RenderedText jp-OutputArea-output" data-mime-type="text/plain"><pre>True
False</pre></div></div><div class="jp-RenderedImage jp-OutputArea-output"><img src="data:image/png;base64,AAAA"></div></div>
</main></body></html>"""
CLASSIC = """<html><body><div id="notebook"><div class="cell border-box-sizing text_cell rendered"><div class="prompt input_prompt"></div>
<div class="text_cell_render rendered_html"><p>Aim</p></div></div><div class="cell border-box-sizing code_cell rendered">
<div class="prompt input_prompt">In&nbsp;[1]:</div><div class="input_area"><div class="highlight"><pre>x = 1
print(x)
</pre></div></div><div class="output_area"><div class="prompt"></div><div class="output_subarea output_text"><pre>1
</pre></div></div></div></div></body></html>"""


class SavedPage(unittest.TestCase):
    def test_cells_outputs_and_indentation_are_kept(self):
        text, code = notebook_page(LAB)["cells"]
        self.assertEqual((text["cell_type"], text["source"]), ("markdown", "Question 1\nAdd two numbers."))
        self.assertEqual((code["cell_type"], code["execution_count"]), ("code", 7))
        self.assertEqual(code["source"], "for i in range(2):\n    print(i < 1)")
        self.assertEqual(code["outputs"][0], dict(output_type="stream", text="True\nFalse"))
        self.assertEqual(code["outputs"][1]["data"], {"image/png": ""})
        text, code = notebook_page(CLASSIC)["cells"]
        self.assertEqual((text["source"], code["source"], code["execution_count"], code["outputs"][0]["text"]),
                         ("Aim", "x = 1\nprint(x)", 1, "1"))

    def test_other_pages_and_pages_with_more_text_stay_whole(self):
        self.assertIsNone(notebook_page("<html><body><h1>My shop</h1><script>let a = 1</script></body></html>"))
        self.assertIsNone(notebook_page(LAB.replace("</main>", "<p>Note to my teacher</p></main>")))
        self.assertIsNone(notebook_page('<div class="jp-Notebook-cell">'))

    def test_the_evaluator_gets_cells_not_styling(self):
        with tempfile.TemporaryDirectory() as tmp:
            files = {"lab.html": LAB.encode(), "site.html": b"<html><body>Hello</body></html>"}
            for name, data in files.items():
                (Path(tmp) / name).write_bytes(data)
            found = load(Path(tmp), dict(files=[dict(path=n, sha256=digest(d)) for n, d in files.items()]))
        self.assertEqual((found.saved_pages, list(found.cells), list(found.files), found.hidden_images), (["lab.html"], ["lab.html"], ["site.html"], 1))
        self.assertIn('<cell id="cell 2" type="code" execution_count="7"', found.text)
        self.assertNotIn("color:red", found.text)

    def test_an_exact_copy_is_read_once_and_a_changed_one_is_not_hidden(self):
        def cell(kind, source, **more):
            return dict(cell_type=kind, source=source, metadata={}, **more)

        def loaded(output):
            book = dict(nbformat=4, nbformat_minor=5, metadata={}, cells=[cell("markdown", "## Aim"), cell(
                "code", "x = 1\nprint(x)", execution_count=1, outputs=[dict(output_type="stream", name="stdout", text=output)])])
            files = {"a.html": CLASSIC.encode(), "a.ipynb": json.dumps(book).encode()}
            with tempfile.TemporaryDirectory() as tmp:
                for name, data in files.items():
                    (Path(tmp) / name).write_bytes(data)
                return load(Path(tmp), dict(files=[dict(path=n, sha256=digest(d)) for n, d in files.items()]))
        same = loaded("1\n")
        self.assertEqual((list(same.cells), same.copies, same.saved_pages), (["a.ipynb"], [("a.html", "a.ipynb")], []))
        self.assertIn('id="cell 2"', same.text)
        changed = loaded("2\n")
        self.assertEqual((list(changed.cells), changed.copies), (["a.html", "a.ipynb"], []))


if __name__ == "__main__":
    unittest.main()
