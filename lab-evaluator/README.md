# Lab evaluator V2 — Phases 1 and 2

The default command validates a local submission inventory. It performs no OCR, inference, grading, emailing or portal writes. It never executes submitted source. Use Python 3.12 and Ubuntu's poppler-utils package (/usr/bin/pdfinfo). Inventory needs no pip dependencies. The full test suite also uses Pillow and jsonschema. Run from lab-evaluator/.

```text
input/W01/
  manual.pdf
  week.json
  students.csv          (optional, header id,email)
  DEMO01/
    report.pdf
    src/main.c
```

Example week.json for a C lab

```json
{"lab_profile":"data_structures_lab","experiment_ids":["Exp 1"]}
```

Supply only the current week's manual. List each experiment once. For a single weekly lab use one experiment ID and treat numbered questions as mandatory requirements later. Choose a matching ID under reference/v2/prompts/. Basic Python has no V2 profile. Ask the user which profile to use before testing a real submission.

```sh
python3 -m unittest -v
python3 evaluate.py W01
python3 evaluate.py W01 DEMO01 --force --prompts-dir reference/v2/prompts
```

A batch includes student folders and any additional IDs from the roster. Selected IDs limit processing. IDs start with a letter or digit and allow ASCII letters, digits, periods, underscores and hyphens up to 100 characters. A student needs exactly one readable PDF and at least one UTF-8 source file or notebook. Nested source folders are supported. See pipeline/ingest.py for extensions. Unsupported files, links, invalid notebooks or unreadable submissions require review. The safety limits are 128 MiB per submission, 500 files and 12 nested folders. The manual is limited to 128 MiB. Files are never silently trimmed.

The parent of the prompts directory names the version and holds the schemas and lab_profiles folder. Each work/v2/W01/DEMO01/ingest.json stores paths, hashes, PDF page counts, experiment IDs and status. Keep input/ and work/ private. Ingestion compares file contents, relevant week settings and selected kit files on each run. Unchanged successful inventories skip rewriting. Email is validated separately and never copied into the manifest. A skipped inventory says nothing about later evaluation stages. Exit codes are 0 for success, 1 for individual failures and 2 for batch configuration errors.

## Constraints for later phases

- Keep the original kit unchanged. A dimension score with no supporting evidence must trigger needs_review without changing any marks. Track this outside the faculty schema.
- Before any GPU or Ollama run, check V1 usage and report the result to the user. Never stop or reconfigure V1 services.
- Work on each phase requires separate approval. Use synthetic tests before real data.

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

Empty and failed pages require review and are retried on rerun. A resource halt leaves remaining pages pending. Only consume transcription.json alongside a matching complete ocr.json and a current successful inventory. The transcription uses one section per page, null headings and unverified medium legibility for nonempty OCR. A failed page gets a low-legibility placeholder and a limitation. Review all automatic transcriptions against the source. No grading runs in this phase.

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
