"""v0: the tables of a record page as plain text, one row in each line and a bar between the cells.

PaddleOCR writes a table as HTML. For the model that is three times as much text, and with words that only have spaces between them it does not see
an empty cell. Only the engine's own table form is changed, in the copy that the model reads. The stored page text stays as it is.
"""
import html
import re

from .feedback import table_lines

OWN = re.compile(r"<table border=1 style='margin: auto;[^>]*>.*?</table>", re.S)
CELL = re.compile(r"<t[dh]\b([^>]*)>(.*?)</t[dh]>", re.S)
PROGRAM = re.compile(r"[;{}]")  # the engine also writes lines of a program as a table. A bar would be a sign of the program there


def span(attributes, name):
    found = re.search(rf"\b{name}\s*=\s*[\"']?(\d+)", attributes)
    return min(int(found[1]), 50) if found else 1


def grid(table):
    """[[cell]]. A cell over several columns or rows stands at its first place, and the others are empty."""
    rows, below = [], {}
    for part in re.split(r"</tr>", table):
        cells, row = CELL.findall(part), []

        def covered():
            while below.get(len(row)):
                below[len(row)] -= 1
                row.append("")
        for attributes, text in cells:
            covered()
            wide, high = span(attributes, "colspan"), span(attributes, "rowspan")
            for i in range(wide):
                below[len(row)] = high - 1
                row.append("" if i else " ".join(html.unescape(text).split()))
        if cells:
            covered()
            rows.append(row)
    return rows


def as_text(text):
    def rows(match):
        found = grid(match[0])
        if not found or max(map(len, found)) == 1 or any(PROGRAM.search(c) for r in found for c in r):
            return table_lines(match[0])
        return "\n" + "\n".join(" | ".join(r) for r in found) + "\n"
    return OWN.sub(rows, text)
