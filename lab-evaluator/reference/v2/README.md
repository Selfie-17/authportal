# Lab evaluator: file guide

**Use these:** `prompts/<lab>/code_reader.md` (Stage 1) and `prompts/<lab>/evaluator.md` (Stage 3). Each one is a complete system prompt for one subject.

| Lab | Folder |
|---|---|
| Data Structures Lab (26CS1282, C) | `prompts/data_structures_lab/` |
| OOP through Java Lab (26CS2181) | `prompts/oop_java_lab/` |
| Data Science using Python Lab (23CS2282) | `prompts/data_science_python_lab/` |
| Web Technologies Lab (23CS2283) | `prompts/web_technologies_lab/` |
| Artificial Neural Networks Lab (26DA1182, M.Tech) | `prompts/ann_lab/` |
| Advanced Data Structures using Python Lab (26DA1181, M.Tech) | `prompts/ads_python_lab/` |
| DBMS Lab, Python for Data Science Lab | waiting for syllabi |

**Outputs:** Stage 1 → `code_reader_schema.json`; Stage 2 (your handwritten-report reader) → `report_transcription_schema.json`; Stage 3 → `output_schema.json`, then check with `python validate_output.py out.json --experiments "Exp 1,Exp 2"`.

**To change prompts:** edit the shared rules in `stage1_code_reader.md` / `stage3_synthesizer.md`, or a subject in `lab_profiles/<lab>.md`, then run `python build_prompts.py`. Don't edit files in `prompts/` by hand; they get overwritten.

**Other files:** `examples/` holds sample outputs for each stage, `syllabi/` holds the uploaded syllabus pages, and `open_questions.md` lists the guesses still to confirm.
