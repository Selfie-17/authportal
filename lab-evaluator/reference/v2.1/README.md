# Lab evaluator V2.1: file guide

V2.1 is a copy of V2 with a new student report and new marking rules. V2 is unchanged in `reference/v2`. The version is chosen with `"kit"` in `settings.json` or with `evaluate.py --kit v2.1`.

**The prompts of one subject** are in `prompts/<lab>/`, in the order in which they run:

| Prompt | Work |
|---|---|
| `code_reader.md` | Stage 1: describe the uploaded code |
| (OCR) | Stage 2: read the handwritten record |
| `question_goal.md` | Stage 2a: say what each question asks. It sees no student work and runs once for a week |
| `record_finder.md`, `upload_finder.md` | Stage 2b: find the work for each question, in each copy separately |
| `program_test.md` | Stage 2c: test one program against one question |
| `second_look.md` | Stage 2c: try each reported mistake again with three inputs |
| `viva_task.md` | Stage 4: one small experiment for the student |
| `evaluator.md` | Stage 3: marks and faculty view |

Python writes the whole student view: the question table, the mistakes with proof, the total and the pages. The model never writes HTML.

| Lab | Folder |
|---|---|
| Data Structures Lab (26CS1282, C) | `prompts/data_structures_lab/` |
| OOP through Java Lab (26CS2181) | `prompts/oop_java_lab/` |
| Data Science using Python Lab (23CS2282) | `prompts/data_science_python_lab/` |
| Web Technologies Lab (23CS2283) | `prompts/web_technologies_lab/` |
| Artificial Neural Networks Lab (26DA1182, M.Tech) | `prompts/ann_lab/` |
| Advanced Data Structures using Python Lab (26DA1181, M.Tech) | `prompts/ads_python_lab/` |
| DBMS Lab, Python for Data Science Lab | waiting for syllabi |

**Outputs:** each stage has a schema with the same name (`question_goal_schema.json`, `record_finder_schema.json` and so on). Stage 1 uses `code_reader_schema.json`, Stage 2 `report_transcription_schema.json` and Stage 3 `output_schema.json`. Check a final file with `python validate_output.py out.json --experiments "Week 1"`.

**To change prompts:** edit the shared rules in the `stage*.md` files, or a subject in `lab_profiles/<lab>.md`, then run `python build_prompts.py`. Don't edit files in `prompts/` by hand; they get overwritten.

**Other files:** `examples/` holds sample outputs for each stage, `syllabi/` holds the uploaded syllabus pages, and `open_questions.md` lists the guesses still to confirm.
