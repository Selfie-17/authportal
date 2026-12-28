"""review.csv: faculty approve each report. Nothing here sends anything to anyone."""
import csv
import io
import os

from .ingest import read, replace

COLUMNS = ["student_id", "status", "average_total", "approved", "faculty_checked", "check_needed", "report_sha256"]


def load(path):
    if not os.path.lexists(path):
        return {}
    rows = list(csv.DictReader(io.StringIO(read(path).decode("utf-8-sig")), strict=True))
    if rows and not {"student_id", "approved", "faculty_checked", "report_sha256"} <= set(rows[0]):
        raise ValueError("review.csv has missing columns. Restore them before running again.")
    found = {}
    for row in rows:
        if row["student_id"] in found:
            raise ValueError("review.csv lists a student twice")
        found[row["student_id"]] = row
    return found


def yes(row, column):
    return (row.get(column) or "").strip().lower() == "yes"


def sync(path, current):
    """Merge faculty decisions into the current rows. Return {student: why an approval was refused}.

    A changed or missing report resets both answers. A report that needs a check
    cannot be approved until faculty_checked is also "yes" for the same report.
    """
    old, refused, out = load(path), {}, []
    for row in sorted(current, key=lambda r: r["student_id"]):
        before = old.get(row["student_id"], {})
        same = bool(row["report_sha256"]) and before.get("report_sha256") == row["report_sha256"]
        checked = same and yes(before, "faculty_checked")
        approved = same and yes(before, "approved")
        if yes(before, "approved") and not same:
            refused[row["student_id"]] = "the report changed or is missing"
        elif approved and row["check_needed"] and not checked:
            approved = False
            refused[row["student_id"]] = "a faculty check is needed first"
        out.append(dict(row, approved="yes" if approved else "no", faculty_checked="yes" if checked else "no"))
    text = io.StringIO()
    writer = csv.DictWriter(text, COLUMNS, lineterminator="\n")
    writer.writeheader()
    writer.writerows(out)
    replace(path, text.getvalue().encode())
    return refused
