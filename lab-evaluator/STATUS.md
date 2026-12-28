# Status: 2026-12-28

Branch `lab-evaluator-v2`, not pushed. V1 (`analyser/`, the portal and its worker) is live and must not be changed.

## Phases

| Phase | State | Tested with |
|---|---|---|
| 1. Inventory | Done | Synthetic submissions |
| 2. OCR and crop | Done, accuracy limited | 14 real pages, through the experiment script |
| 3. Code reader | Built | Fake model, and qwen3.5:9b on one synthetic submission |
| 4. Evaluator | Built | Fake model, and qwen3.5:9b on one synthetic submission |
| 5. Reports and approval | Built | Fake model, the kit's fictional example and the same synthetic submission |
| 6. Tests | 81 pass in the OCR environment | Synthetic data. No real student from upload to reports yet |

## Decisions

- OCR tuning has stopped. Cropping is the default, with 120 seconds per page. An unsure crop keeps the full page.
- Code is judged from uploaded files only. Student code is never corrected or run.
- Code found only in handwriting is marked "OCR unverified - faculty check needed" and blocks approval.
- Every report needs a faculty check before approval, even when nothing is flagged. A changed or missing report resets the check and the approval.
- Page 1 is never treated as a cover. Every page is required.
- **Temporary:** basic Python labs use `data_science_python_lab`. V2 has no basic Python profile. The weekly manual has priority over the profile, and conflicts are reported.
- The V2 prompts and schemas stay unchanged. Every Ollama call sets num_ctx: 40960 by default, 65536 only when input + 8192 needs it, and needs_review when 65536 is too small. Nothing is cut.
- No downloads or installs without the user's approval. No email is sent.
- Nobody but the user reads student files, names or OCR text. Scripts report numbers only.

## First runs of qwen3.5:9b (synthetic, record text typed by hand, no OCR)

One notebook, a 3-page record and a 2-page manual. Every call used num_ctx 40960, ended with done_reason stop and ran 100% on the GPU (6662 MiB).

| Run | Call | Seconds | Input tokens | Output tokens | Failed checks |
|---|---|---|---|---|---|
| 1 | Code reader | 18.6 | 4610 | 962 | 0 |
| 1 | Evaluator | 65.3 | 9739 | 3420 | 6 |
| 1 | Evaluator, retry 1 | 64.0 | 13239 | 3419 | 6 |
| 1 | Evaluator, retry 2 | 67.6 | 13239 | 3619 | 6 |
| 2 | Code reader | 17.1 | 4610 | 962 | 0 |
| 2 | Evaluator | 60.0 | 9779 | 3403 | 3 ids, plus 1 line of help |
| 2 | Evaluator, retry 1 | 61.6 | 13329 | 3360 | 0 |

Run 1 failed: the evaluator cited record sections (R) and inconsistencies (I) as evidence, and cited the wrong cell numbers. The run-time message, the retry text and the checks were then improved. The kit did not change. Run 2 passed after one retry.

Planted mistakes: is_prime(1) and the forbidden sorted() were found in both runs. The wrong average in the record (79, not 77.0) was found in run 1 and **missed in run 2**. The model's own total was 10 too high both times, and Python corrected it.

## Context test with 50-page records (synthetic, 10 questions, text typed by a script, no OCR)

The real token count was 0.27 to 1.17 of the estimate on synthetic text. So Ollama now counts the tokens whenever the estimate is close to a limit. Ollama 0.40 refuses a prompt that is longer than num_ctx (HTTP 400) and does not cut it.

| Record | Evaluator call | num_ctx | Input tokens | Output tokens | done_reason | Seconds | Peak GPU |
|---|---|---|---|---|---|---|---|
| About 190 words a page | First | 40960 | 25825 | 8192 | length | 146.6 | 9072 MiB |
| | Retry 1 | 40960 | 25860 | 6570 | stop | 117.5 | 9073 MiB |
| | Retry 2, passed | 40960 | 32717 | 6606 | stop | 121.5 | 9068 MiB |
| About 345 words a page | First | 65536 | 37788 | 8192 | length | 155.6 | 9731 MiB |
| | Retry 1 | 65536 | 37823 | 5097 | stop | 95.9 | 9720 MiB |
| | Retry 2, passed | 65536 | 43057 | 5087 | stop | 97.9 | 9721 MiB |
| About 680 words a page | Not sent | 65536 is too small | 63870 | - | needs_review | - | - |

Peak GPU is the whole card (16376 MiB) and includes about 1250 MiB used by the desktop. ollama ps showed 100% GPU in every call: 7.0 GB at 40960 and 7.7 GB at 65536. All 50 pages were in every evaluator prompt.

## Conflicts between the temporary profile and a basic Python manual

- The profile's Exp 1 to Exp 4 are large data science experiments. A weekly manual that uses the same ids means something else.
- Its Exp 1 expects files, pandas and NumPy arrays. A basic manual may forbid libraries.
- Its record guide adds items DSP1.1 to DSP4.4, and the evaluator prompt treats guide items as requirements.
- It expects Jupyter notebooks. A basic lab may use .py files.

## Known problems

1. OCR still misreads handwriting, including code, tables and LaTeX. This affects marks for results and understanding.
2. **The model can miss a mismatch without any warning.** Synthetic run 2, record page 2 and notebook cell 3:
   - Planted: the record says "Average = 79". The saved output of cell 3 shows 77.0.
   - Expected: an inconsistency that names 79, 77.0, record page 2 and cell 3, a D3 or D4 reason that uses it, and a viva question.
   - Reported: nothing about the average. The only inconsistency was that the record claims correct output although is_prime(1) returns True. The faculty report says that average(marks) prints 77.0. The student was told "Your average function works correctly" and "Your report is well-organized and follows the guide". No check failed, and check_needed was empty.
   - Run 1 did report it, with the same submission and an earlier run-time message. So one good run proves little.
   - 50-page records: the record outputs on page 26 (count_vowels: 8, not 5) and page 50 (fibonacci: 89, not 55) were planted. Neither record's report mentions them, and both say that the outputs are correct. The filler dry runs in this fixture are artificial, which may have distracted the model.
   - Effect: every report now needs a faculty check. The V2 prompts were not changed.

   The model also makes smaller mistakes. It named record page 2 for a sentence on page 3. The checks prove that a page exists, not that it says what is claimed.
   On its retry it replaced the refused record ids with code cells, so D5 cites no record page although it judges the record.
3. Scores without cited evidence are listed in check_needed, so many reports may have an entry there.
4. Other upload types, such as .csv datasets, send a student to review.
5. A scanned manual does not work. It must contain real text.
6. The answer limit of 8192 tokens is tight. With 10 questions, the first evaluator answer was cut off in both 50-page records, and a retry was needed. A larger week may go to review.
7. The model did not write the requested "Profile conflict:" item, and its D5 reason mentions the record guide of the substitute profile. Python now reports a shared experiment id.
8. Older jsonschema releases cannot resolve the kit schema's relative $id. This is handled in memory.
9. `evaluate.py --ocr` with cropping and the page limit has not run on the GPU through that command.
10. Which crop or OCR result reads code most accurately is unknown. No typed reference pages exist yet.
