"""Build a standalone code-reader and evaluator prompt for each lab.

Shared rules live in the stage*.md files; course
details live in lab_profiles/<lab_id>.md. Edit those, then run:
    python build_prompts.py
Output: prompts/<lab_id>/code_reader.md, record_finder.md, upload_finder.md, question_goal.md, program_test.md, second_look.md, output_test.md,
output_choice.md, line_repair.md, manual_match.md, evaluator.md and viva_task.md
"""
import re
from pathlib import Path

ROOT = Path(__file__).parent
LABS = {
    "data_structures_lab": "Data Structures Lab (26CS1282)",
    "oop_java_lab": "Object Oriented Programming through Java Lab (26CS2181)",
    "data_science_python_lab": "Data Science using Python Lab (23CS2282)",
    "web_technologies_lab": "Web Technologies Lab (23CS2283)",
    "ann_lab": "Artificial Neural Networks Lab (26DA1182, M.Tech)",
    "ads_python_lab": "Advanced Data Structures using Python Lab (26DA1181, M.Tech)",
}

STAGE1_PROFILE = re.compile(r"^- `<lab_profile>`.*$", re.M)
STAGE3_PROFILE = re.compile(r"^5\. `<lab_profile>`.*$", re.M)


MTECH = {"ann_lab", "ads_python_lab"}


def record_guide(lab_id, title):
    """Student-facing record guide: common format + lab items."""
    g = ROOT / "record_guides"
    common = (g / "_common.md").read_text()
    if lab_id in MTECH:
        lines = common.split("\n")
        i = next(n for n, l in enumerate(lines) if l.startswith("| A7 "))
        lines.insert(i + 1, (g / "_mtech_extra.md").read_text().strip())
        common = "\n".join(lines)
    return (f"# Record guide: {title}\n\n"
            "This guide tells you what to write in your handwritten lab record. "
            "If your faculty's lab manual gives different experiments or instructions, follow the manual.\n\n"
            + common + "\n" + (g / f"{lab_id}.md").read_text())


def course_block(lab_id, title):
    body = (ROOT / "lab_profiles" / f"{lab_id}.md").read_text()
    body = re.sub(r"^# .*\n", "", body, count=1)          # drop profile title
    body = re.sub(r"^## ", "### ", body, flags=re.M)     # nest headings
    return (f"\n## Course context: {title}\n\n"
            "This section is part of your instructions. It adds course-specific guidance only: it never overrides the "
            "lab manual supplied at run time, the D1–D5 definitions, the evidence rules or the score bands. "
            "Where the manual and this section disagree, follow the manual. Use the experiment ids below "
            "(e.g. \"Exp 3\", \"Lab 5\") as `experiment_id` unless the manual numbers them differently.\n"
            + body
            + "\n### Record guide (what the handwritten report must contain)\n\n"
            "Students received this guide. Use it to check the report transcription (see \"Record guide checks\" above).\n\n"
            + re.sub(r"^(#+) ", lambda m: "#" * (len(m.group(1)) + 3) + " ",
                     record_guide(lab_id, title).split("\n", 2)[2], flags=re.M))


def strip_header(text, title, stage):
    text = re.sub(r"^# .*\n", f"# {title} — {stage} (v2.2)\n", text, count=1)
    return re.sub(r"^> Pipeline:.*\n", "", text, flags=re.M)


def build():
    s1 = (ROOT / "stage1_code_reader.md").read_text()
    s2 = {n: (ROOT / f"stage2_{n}.md").read_text() for n in ("record_finder", "upload_finder")}
    plain = {n: (ROOT / f"stage2_{n}.md").read_text() for n in ("question_goal", "program_test", "second_look",
                                                                          "output_test", "output_choice", "line_repair", "manual_match")}
    s3 = (ROOT / "stage3_synthesizer.md").read_text()
    s4 = (ROOT / "stage4_viva_task.md").read_text()
    for lab_id, title in LABS.items():
        out = ROOT / "prompts" / lab_id
        out.mkdir(parents=True, exist_ok=True)
        block = course_block(lab_id, title)
        c = STAGE1_PROFILE.sub(
            "- The **Course context** section at the end of this prompt (language, experiments, common mistakes to "
            "check). Use its \"Common mistakes to check\" list when looking for issues and its \"Do not penalize\" "
            "list to avoid false issues.", s1)
        c = strip_header(c, title, "Code Reader") + block
        c = c.replace("Return only one JSON object that validates against `code_reader_schema.json`.",
                      f"Return only one JSON object that validates against `code_reader_schema.json`, with `lab_profile` set to \"{lab_id}\".")
        e = STAGE3_PROFILE.sub(
            "5. The **Course context** section at the end of this prompt. Use its D2–D5 cues to read each dimension "
            "for this course, its \"Do not penalize\" list, its course outcomes for `course_outcomes`, and its "
            "\"Viva focus\" when writing viva questions.", s3)
        e = strip_header(e, title, "Final Evaluator") + block
        e = e.replace("validates against `output_schema.json`.",
                      f"validates against `output_schema.json`, with `inputs_summary.lab_profile` set to \"{lab_id}\".")
        k = {n: strip_header(STAGE1_PROFILE.sub(
            "- The **Course context** section at the end of this prompt.", text), title, n.replace("_", " ").title()) + block for n, text in s2.items()}
        assert "<lab_profile>" not in c + e + "".join(k.values()), lab_id
        for old in out.glob("*.md"):
            old.unlink()
        for n, text in k.items():
            (out / f"{n}.md").write_text(text)
        for n, text in plain.items():
            (out / f"{n}.md").write_text(strip_header(text, title, n.replace("_", " ").title()))
        (out / "code_reader.md").write_text(c)
        (out / "evaluator.md").write_text(e)
        (out / "viva_task.md").write_text(strip_header(s4, title, "Viva Task"))
        rg = ROOT / "deliver" / "record_guides"
        rg.mkdir(parents=True, exist_ok=True)
        (rg / f"{lab_id}_record_guide.md").write_text(record_guide(lab_id, title))
        print(f"built prompts/{lab_id}/")


if __name__ == "__main__":
    build()
