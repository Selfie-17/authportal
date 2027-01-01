# Lab evaluator V2

Evaluates a weekly lab on this computer: a handwritten record (PDF) and uploaded code, against that week's manual. It writes a faculty report, a student report and an approval list. Marks are always provisional. It never executes student code, sends email or writes to the portal.

**Status.** Inventory, OCR and cropping have run on real pages. The code reader, evaluator, reports and approval list have run only with a fake model and synthetic submissions. See STATUS.md for the current state.

## Setup

Ubuntu packages poppler-utils (pdfinfo, pdftotext, pdftoppm, pdfimages) and an Ollama server on this computer with the model from settings.json. Use the OCR environment for every command, because it has Jinja2, jsonschema, OpenCV and PaddleOCR.

```sh
PYTHON="$HOME/Report-Analyser/.venv-paddle18/bin/python"
```

settings.json holds these choices:

- model: the Ollama model name.
- kit: the version, "v2", "v2.1" or "v2.2". It is used by the portal job and by evaluate.py. `evaluate.py --kit v2` chooses another one for one run.
- basic_python_profile: V2 has no basic Python profile. For such a lab, write "lab_profile": "basic_python" in week.json. The value is a folder in reference/v2/prompts/ and was chosen by the user. With null, such a week stops. Never guess it.
- v0: the version of v0, "0.4" when nothing is written here. "0.3", "0.2" or "0.1" goes back to that version, for the next evaluation and without a restart.
- basic_python_profile_is_temporary: true marks that choice as temporary in the faculty report. The weekly manual has priority over the substitute, and conflicts are listed for faculty.

## Input

```text
input/W01/
  manual.pdf            this week's manual only, with real text (not a scan)
  week.json
  students.csv          (optional, header id,email)
  DEMO01/
    report.pdf          exactly one PDF
    src/main.c          code files in any folder
```

```json
{"lab_profile":"data_structures_lab","experiment_ids":["Exp 1"]}
```

One weekly lab is normally one experiment, and its numbered questions are mandatory requirements. IDs start with a letter or digit and allow letters, digits, periods, underscores and hyphens, up to 100 characters. See pipeline/ingest.py for the accepted code extensions. Any other file type, a link or an invalid notebook sends the student to review. The limits are 128 MiB per submission, 500 files and 12 nested folders.

## Run

```sh
"$PYTHON" -B evaluate.py W01                    # check the files only
"$PYTHON" -B evaluate.py --preflight            # GPU, V1 and Ollama status
"$PYTHON" -B evaluate.py W01 --all              # OCR the whole batch, then evaluate it
"$PYTHON" -B evaluate.py W01 DEMO01 --all       # selected students
"$PYTHON" -B evaluate.py W01 --ocr              # or one stage at a time
"$PYTHON" -B evaluate.py W01 --evaluate
"$PYTHON" -B evaluate.py W01 --approvals        # after faculty edit review.csv (no GPU)
```

GPU commands ask for OK and refuse to start while V1, an Ollama model or another GPU program is active. They check again before every page and every model call, and stop if V1 starts work. A rerun continues and skips finished work. --force redoes it. A changed input is processed again. Exit codes are 0 for success, 1 when a student needs review and 2 when the run could not start or had to stop.

Results are private files in work/v2/W01/DEMO01/: ocr.json, transcription.json, code_analysis.json, evaluation.json, faculty.html, student.html and llm_log.jsonl (for each call: tokens, time, GPU share, stop reason and failed checks; it can quote student text).

## Approval

work/v2/W01/review.csv lists every student with approved=no. Every report needs a faculty check, because the model can miss a mistake without any warning. Faculty compare the report with the submission, write yes in both faculty_checked and approved, then run --approvals. Without faculty_checked, approval goes back to no. When either report file changes or is missing, both answers go back to no.

check_needed lists what to look at first. An empty cell does not mean that the report is correct. It names these cases:

- "OCR unverified - faculty check needed": code exists only in handwriting, for the whole submission or for one experiment.
- A score cites no evidence. The mark is not changed.
- A record page gave no text.
- The submission contains text that may be addressed to the evaluator.

## Saved output and record

The faculty report has a table with each saved notebook output beside the record lines that report it. Python builds it without the model, and no mark uses it. "same values" means that a record line names the program and shows exactly its words and numbers. "check" means a difference, or that no clear line was found. "not compared" means that there is no saved output, as in .py, .java and web files. The table does not say whether the program is correct.

## V2.1

V2.1 has its own prompts and schemas in reference/v2.1 (see the README there). What is different from V2:

- Handwritten and uploaded programs are both checked, in separate requests. A mistake names the record page or the notebook.
- Each program is tested alone. When a mistake is found, Python writes the correction into a copy of the text and the copy is tested again. A mistake that this does not prove goes to faculty only.
- Python works out simple conditions, formulas, gaps between limits and type conversions with its own small evaluator (pipeline/facts.py), because the model often compares numbers wrongly. Student code is still never run.
- A mistake in the record that can be an OCR error goes to faculty only, with its page.
- Suspicions about copying are for faculty only.
- The student report has A4 pages: what the student did, then the mistakes with the correct answers.

## V2.2

V2.2 has everything of V2.1, with prompts and schemas in reference/v2.2. V2.1 is unchanged and can be chosen again in settings.json. What is new:

- **Two readings of each page.** The evaluation model also reads the page as a picture (pipeline/second_reading.py), because PaddleOCR often misreads handwritten code. The evaluation uses the second reading. ocr.json keeps the first one, and reading.json has both next to each other.
- **A mistake in the record needs two readings that show it.** When the first two do not agree, the page is read a third time, larger and in two halves. A possible reading error is for faculty only and is not given to the marks stage. The same holds for signs that look alike on paper (2 and a, 5 and s, ; and :), for a word too many that may be crossed out, and for a line that nobody can read.
- **Python finds the program of each question** in the record or in a long file, joins lines that were broken on paper and restores lost indents (pipeline/programs.py). No character inside a line changes. The cells of a notebook are placed by its headings ("Question 9") when it has them.
- **Python proves mistakes without the model** (pipeline/proofs.py): missing marks, a name that never gets a value, input() text compared with a number, a test that is always true, a decimal between two limits, a label that does not fit its value, a wrong conversion. For even or odd, leap year, positive or negative and the largest of three numbers it knows the right answers.
- **Python works out what a simple program displays** (pipeline/trace.py) by reading its syntax tree step by step. Student code is still never run: there is no exec, eval, import, file or network access, only numbers, texts and lists, with limits for steps and size.
- **The model only judges these results** (pipeline/python_check.py). A correction must change a wrong result, and the model must then choose the right output without knowing which one is the student's.
- **Spelling:** the correction must be an English word of the word list /usr/share/dict/words. Names, other languages, British spelling, short forms and singular or plural are not mistakes. Without the list, only this filter is missing.
- **JavaScript files** are parsed with `node --check` (pipeline/web_check.py). They are never run. Faculty sees the line that a browser cannot read.
- **Work for another task than the manual** is reported at the top for faculty. The questions are then not tested. The marks are for the student's own task, without the manual, so they can be too high. Faculty is told so.
- **A README or a picture next to the work** no longer stops the evaluation. It is left out, and faculty sees its name. An archive still needs a person.

`python -m tests.planted FOLDER [NAMES]` measures the real model with planted mistakes in invented submissions.

## v0

The default evaluator of the portal (`portal_run_v0.py`). It reads each page once with PaddleOCR, asks the portal for course knowledge and relationships, and marks with the V2.2 kit. It sends no picture to Qwen and does not use the `kit` in settings.json. Since 0.2 it asks fewer questions for the same report (`pipeline/one_look.py`, `web_facts.py`, `web_values.py`, `marks_repair.py`, `page_tables.py`, `ahead.py`, `crop_short.py`; its own questions are in `v0/`). Since 0.3 Python follows nearly every Python program itself (`follow.py`), places numbered files (`placing.py`) and writes most of the report (`short_report.py`). Since 0.4 the steps are LangGraph graphs (`flow.py`), a doubtful mark gets a second look with tools (`second_look.py`), and the student gets hints (`hints.py`, `course_notes.py`); this needs the packages of `requirements-v04.txt` in their own folder, otherwise 0.3 runs. `python -m tests.compare_versions 0.3 0.4` compares two versions with an invented class. It only runs as a portal job. See `docs/EVALUATOR_V0.md`.

## Time report

`analyser/timeline.py` notes when each part of a portal job happened: page reading, second reading, every model answer with its retries, and waiting for the GPU. Only numbers and fixed words are kept, never student text or the wording of a failed check. The worker sends them with the results, or with a failure. The administrator who started the evaluation opens them on the AI Evaluations page: menu of the job, "Time report".

## Rules built into the code

- V2 only: code is judged only from uploaded files. Handwritten code is never corrected, and the evaluator is told not to judge it.
- Every record page from page 1 is used. A missing or failed page stops that student's evaluation.
- Every Ollama request sets num_ctx and reserves 12288 tokens for the answer. The default is 40960. When the estimate is close to that limit, Ollama counts the tokens, and the smallest of 65536, 131072, 212992 and 262144 that holds input + 12288 is used. If it does not fit in 262144, the student goes to review. Nothing is cut.
- An answer that stops early, a prompt count that differs from the measured count or is far below the estimate, or a model that is not fully on the GPU counts as a failure.
- Python calculates totals, averages, bands and every copy of the marks. It rejects citations of files, lines, cells or pages that do not exist. An answer that fails is retried twice with the errors.
- The student report receives only student_view. V2 only: file names, code positions, faculty terms and other students' ids are rejected.
- The kit in reference/v2/ stays unchanged. Results go to work/VERSION/.

## Tests

```sh
"$PYTHON" -B -m unittest
```

They use synthetic data, a fake OCR engine and a fake Ollama server on a local port. They need no GPU.

## Phase 2 — local report OCR

The optional GPU adapter targets the existing separate Python environment with PaddleOCR and PaddleX 3.8, PaddlePaddle GPU, OpenCV and pynvml. It uses the local PP-DocLayoutV4 and PaddleOCR-VL-1.8 directories under ~/.paddlex/official_models/. It runs no installer or Docker pull. Docker GPU support was unavailable during development. The local adapter requires separate approval and a successful synthetic test before use on student records.

From lab-evaluator/ run the following checks. The first two Python commands only use synthetic fixtures and CPU tests. The preflight prints status without loading Paddle. The last command requires explicit GPU approval.

```sh
python3 -m unittest -v
mkdir -p work/_synthetic
python3 -m tests.synthetic work/_synthetic/handwriting.pdf
PYTHON="$HOME/Report-Analyser/.venv-paddle18/bin/python"
"$PYTHON" -B evaluate.py --preflight
"$PYTHON" -B evaluate.py --synthetic
```

After verifying synthetic results, the operator can run a single submission locally. Replace W01 and STUDENT_ID with the configured week and student folder. Omitting the ID requests the whole week. Confirm the intended lab profile first.

```sh
"$HOME/Report-Analyser/.venv-paddle18/bin/python" -B evaluate.py W01 STUDENT_ID --ocr
```

The CLI asks for OK, then rechecks resources. It refuses to start when the active V1 worker, loaded Ollama models or other GPU compute processes are detected, when status cannot be verified, or below 12 GiB free. This is a conservative guard, not a guarantee of fit. Between pages, the resident model requires at least 2 GiB of remaining headroom. These checks do not reserve the GPU or prevent V1 from starting mid-page. Run during a quiet window.

Each report has a private work/v2/W01/STUDENT_ID/ocr.json checkpoint. The PDF digest, model weight digest, package versions, OCR options, renderer and image scale determine reuse. Use --force for a fresh scan. Each successful page stores its original OCR text and original timing. Timing includes rendering, guard checks and first-page initialization. peak_gpu_mib is total device usage sampled every 50 ms during recognition, including unrelated allocations. It is null when no GPU measurement was made.

Pages are cropped to the paper and straightened by default, and kept whole when the paper edge is unclear or the crop fails. ocr.json records what happened to each page. Use --full-page to turn cropping off. Each page has a 120-second limit, including model startup on the first page. A page that exceeds it is marked needs_review, its worker process is replaced and the batch continues. One worker is shared by the whole batch, so the model loads once. The limit has only been tested with a fake model.

Empty and failed pages require review and are retried on rerun. A resource halt leaves remaining pages pending. Only consume transcription.json alongside a matching complete ocr.json and a current successful inventory. The transcription uses one section per page, null headings and unverified medium legibility for nonempty OCR. A failed page gets a low-legibility placeholder and a limitation. Review all automatic transcriptions against the source. The evaluator refuses a record with a failed or missing page. A page without text is evaluated and held for a faculty check.

## Phase 2 GPU diagnostics

V2 sets auto_growth and synchronous CUDA launches inside the OCR process. PaddleX uses batches of one for pages, layout detection and local recognition, with queues disabled. The worker releases unused Paddle GPU cache after loading and after successful recognition. The 12 GiB admission threshold and 2 GiB resident threshold remain active. The renderer keeps the 1,800-pixel long edge. Process and device peaks are sampled using NVML, so brief spikes between samples may be missed.

The synthetic-only tests.gpu_probe module is for approved diagnostics. Check preflight and obtain approval before running. The serial and ten modes use the production settings, bypass cache reuse and validate the transcription schema. The ten-page fixture repeats two synthetic exercises five times with new character placement. See [measurements](GPU_RESULTS.md).

The optional sample_ocr.py script is for a later, separately authorized local run. Perform the preflight first. In a terminal, it asks privately for a folder containing only handwritten PDFs. It samples a regular PDF recursively without detecting handwriting from the page contents. Use a dedicated collection outside this project. It refuses to replace an existing sample. The input copy and OCR output are private plaintext under input/SAMPLE01 and work/v2/sample/SAMPLE01. Only page metrics are returned. Exit status 1 indicates a failed page or a blocked run. The script does no grading.

## OCR experiments

ocr_experiment.py tries one OCR change at a time on the private samples in input/. Only the crop step exists. It uses the CPU, loads no OCR model and prints metrics only. It needs OpenCV from the OCR environment. The crop tests are skipped without it.

```sh
"$HOME/Report-Analyser/.venv-paddle18/bin/python" -B ocr_experiment.py crop --run crop-4
```

Results go to work/v2/experiments/RUN/SAMPLE/. An existing run is never overwritten. The check folder shows the original with the cut outlined in red beside the result. The crops folder holds the images meant for OCR. The photo is cut only at sides with a clear paper edge. The page is turned only when the slope of the writing agrees in both halves. Review every crop for lost writing before using it.
