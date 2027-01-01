# Status: 2027-01-01

V2 is part of the portal, next to V1. The last section describes how. The sections before it are the history of the stand-alone tool.

## Phases

| Phase | State | Tested with |
|---|---|---|
| 1. Inventory | Done | Synthetic submissions |
| 2. OCR and crop | Done, accuracy limited | 14 real pages, through the experiment script |
| 3. Code reader | Built | Fake model, and qwen3.5:9b on one synthetic submission |
| 4. Evaluator | Built | Fake model, and qwen3.5:9b on one synthetic submission |
| 5. Reports and approval | Built | Fake model, the kit's fictional example and the same synthetic submission |
| 6. Tests | 94 pass in the OCR environment | Synthetic data. No real student from upload to reports yet |

## Decisions

- OCR tuning has stopped. Cropping is the default, with 120 seconds per page. An unsure crop keeps the full page.
- Code is judged from uploaded files only. Student code is never corrected or run.
- Code found only in handwriting is marked "OCR unverified - faculty check needed" and blocks approval.
- Every report needs a faculty check before approval, even when nothing is flagged. A changed or missing report resets the check and the approval.
- The faculty report has a table of saved outputs beside record lines, built by Python without the model. It changes no mark and is not in the student report. No saved output means "not compared". An unclear or missing record line means "check".
- num_predict is 12288, and the num_ctx choice reserves that much.
- Page 1 is never treated as a cover. Every page is required.
- **Temporary:** basic Python labs use `data_science_python_lab`. V2 has no basic Python profile. The weekly manual has priority over the profile, and conflicts are reported.
- The V2 prompts and schemas stay unchanged. Every Ollama call sets num_ctx: 40960 by default, then the smallest of 65536, 131072, 212992 and 262144 that holds input + 12288, and needs_review when 262144 is too small. Nothing is cut.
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

The table above used num_predict 8192.

## Answer limit test with num_predict 12288 (synthetic, typed text, no OCR)

Every call ran 100% on the GPU. Peak GPU was 9073 MiB at 40960 and 9734 MiB at 65536.

| Lab | Call | num_ctx | Input tokens | Output tokens | done_reason | Seconds | Why it was retried |
|---|---|---|---|---|---|---|---|
| 15 questions, 15 pages | Code reader | 40960 | 5969 | 2145 | stop | 36.7 | - |
| | Evaluator | 40960 | 13528 | 6599 | stop | 116.6 | R1 to R15 and I1 cited as evidence in the two concept lists |
| | Retry 1, passed | 40960 | 20535 | 6600 | stop | 114.9 | - |
| 10 questions, 50 pages, 190 words a page | Evaluator | 40960 | 25825 | 9086 | stop | 163.0 | I1 to I10 cited as evidence |
| | Retry 1, passed | 65536 | 35357 | 9085 | stop | 170.0 | - |
| 10 questions, 50 pages, 345 words a page | Evaluator | 65536 | 37788 | 8879 | stop | 168.3 | R ids, I1 and names such as "cell 2" cited as evidence |
| | Retry 1 | 65536 | 47232 | 6989 | stop | 137.1 | I1 cited in concepts_needing_practice |
| | Retry 2, failed | 65536 | 44968 | 6990 | stop | 136.0 | The same single error, so needs_review |

No answer was cut. The 15-question answers would also have fitted in 8192. The proof is in the 50-page records: their first answers were cut at 8192 before, and now end at 9086 and 8879 tokens.

Planted wrong outputs: the model found 1 of 2 in the 15-question lab (page 14, not page 6) and 0 of 2 in the 190-word record. The comparison table marked all of them "check".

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
6. **One wrong reference could lose a whole evaluation (handled since 2026-12-28, see the first real job below).** Every retry in the 12288 test was caused by wrong evidence ids, and none by the answer limit. The 345-word record ended in needs_review only because concepts_needing_practice cited I1. That list supports no mark. A retry at temperature 0 often repeats the same mistake.
7. The model did not write the requested "Profile conflict:" item, and its D5 reason mentions the record guide of the substitute profile. Python now reports a shared experiment id.
8. Older jsonschema releases cannot resolve the kit schema's relative $id. This is handled in memory.
9. `evaluate.py --ocr` with cropping and the page limit has not run on the GPU through that command.
10. Which crop or OCR result reads code most accurately is unknown. No typed reference pages exist yet.
11. The comparison table reads words and numbers only. It links a record line to a program by the function or variable name. A student who uses another word, such as "greatest common divisor" for gcd_of, gets "check". Symbols, pictures and the correctness of the program are not compared. It has not been tried on real OCR text.
12. Marks can be too generous. The 15-question lab got 98 with two wrong outputs in the record, and D3 mentions only one of them.

## V1 portal: AI Evaluations work (2026-12-28)

This part is about the live V1 portal, not about the V2 evaluator.

**Rules from the user:** work in stages and wait for an OK after each. No push. Force re-run sends no email. Do not print student names, IDs or report contents. Partial reports are OFF by default. Do not force re-run anything until the user confirms that login, upload and the AI Evaluations page work.

| Stage | State |
|---|---|
| 1. Causes of failed and held jobs | Done |
| 2. Fixes | Live since 2026-12-28 16:52 (portal and worker) |
| 3. Force re-run menu, evaluation ZIP | Backend live since 2026-12-28 16:52. The page is live after the user copies it |
| 4. Backup, go live, re-run one student, then one small job | Backup and restart done. Re-runs wait for the user's confirmation |
| 5. Re-run all jobs through a queue, one student at a time, with pause and resume | Not started. Needs an OK, with the student count and a time estimate from stage 4 |

- Code: worktree `/home/cse/Documents/authportal-ai-fixes`, branch `ai-evaluation-fixes`, merged into `main` as adce4b5. The live worker reads `analyser/` from disk for every job, so never edit it in the main folder.
- Database: migration V36 adds three columns to `lab_evaluation_jobs` and the table `lab_evaluation_artifacts` (OCR text and report HTML). It only adds.
- Worker: numbered headings in notebook text cells, prompts up to 130,000 characters (num_ctx up to 65536), notes files ignored but listed, exact hold reasons, and the code line of a crash in the log.
- Page: true counts of generated, skipped and failed, a three-dot menu with Force re-run and Export evaluation ZIP, and a re-run of one student.
- Export ZIP: evaluation, OCR text, report HTML, lab PDF of the week, and student PDFs only on request. Evaluations made before the update have no stored OCR text or report HTML.
- Numbers from stage 1: 48 jobs, 272 attempts, 139 submissions, 31 with a report. With the new code 18 of 55 notebooks without question numbers match at least 7 of 15 questions, 14 of them all 15.
- Go-live order: backup and rollback commands, commit and merge, build, check that no job is queued or running, restart portal and worker, check logs. The user copies the page to `/var/www/authportal` with sudo.
- Partial reports: off unless the worker's settings file has `RGUKT_PARTIAL_REPORTS=1`. Checked by tests 24 and 25 in `analyser/test_pipeline_v3.py`.
- The portal runs in the background (log `authportal/logs/portal.log`, process ID in `authportal/logs/portal.pid`), started by `start-portal.sh` in the backup folder. It does not start by itself after a reboot.
- Start the portal only from a terminal inside the IDE. Ubuntu blocks `bwrap` for processes outside it, and the portal then runs student programs without isolation (only a warning in the log). A lasting fix is an AppArmor rule for `bwrap` (needs sudo) and `COMPILER_SANDBOX=required`.

## V2 as a second evaluator in the portal (2026-12-28)

**Order from the user:** make V2 live in the portal beside V1 and push it to `main`. Stop and ask if a step fails or anything is unsafe.

How it works:
- `analyser/portal_agent.py` takes one job at a time, for both versions. For V1 it starts `analyser/portal_worker.py`, for V2 `lab-evaluator/portal_run.py` with the Python of the OCR environment (`RGUKT_V2_PYTHON`, default `~/Report-Analyser/.venv-paddle18/bin/python`). A version that cannot run fails the job. Nothing falls back.
- `portal_run.py` unpacks the export with `portal_import.py`, builds the V2 folder layout in the private job folder, reads all records with PaddleOCR, frees the GPU, then evaluates. It waits up to 10 minutes for the GPU, because the model of a V1 job stays loaded for about 5. It never unloads a model that somebody else loaded.
- Admin only: "Evaluator" beside the Evaluate button and in Force re-run. V1 is the default. The version is stored in `lab_evaluation_jobs.evaluator` (migration V37) and shown on jobs, reports and teacher drafts. "Retry failed" keeps the version.
- The portal refuses results that name another version than the job.
- V2 jobs never send an email. V1 jobs still tell the administrator who started them, as before.
- Unsupported files (also .zip and .txt), several handwritten PDFs, records with many unread pages and too long work become NEEDS_REVIEW with the reason. A busy GPU becomes FAILED, so that "Retry failed" works.
- V2 needs exactly one lab manual PDF for the week. Pasted manual text is refused. The typed instructions of a week are not used, and the report says so.
- Reports are drafts. Only a teacher of the lab can make marks official. V2 never runs student code.

Profiles, chosen by the user, in `EvaluatorV2Profiles.java`. Never guess one:

| Subject | V2 profile |
|---|---|
| DSP | `basic_python` (temporary substitute: Data Science Python) |
| DS | `ads_python_lab` |
| OOPS, oops lab E-04 | `oop_java_lab` |
| WT | `web_technologies_lab` |
| ML, Reinforcement Learning, Design Thinking and all others | none yet, so V2 cannot be chosen. The user will supply prompts later. |

Checks: 464 backend, 69 worker, 112 V2 and 31 page tests pass. One synthetic submission went from upload to both reports with the real models: 3 pages, 165 s, GPU peak 9,190 MiB, all of it freed. A stopped job leaves no OCR process behind. The old portal version starts on the upgraded database.

### First real job: 6 submissions held, 0 reports (2026-12-28)

| Reason shown | Cause | Change |
|---|---|---|
| Too long for 65536 tokens (2) | A notebook saved as a web page holds about 300 KB of Jupyter's own styling. 165,000 to 174,000 tokens for about 5,000 tokens of work. | `pipeline/notebook_page.py` reads its cells and saved outputs. If any other visible text exists, the whole file is used as before. On the 3 real pages, no visible character was lost. |
| OCR incomplete for one page (2) | The OCR model loops on one image of a page until the 120 s limit. | The page is read again: full page without the crop, then at 1400 and 1100 pixels, 60 s each. |
| Two PDFs (1) | A typed printout beside the handwritten record. | The only PDF without its own text is the record. The typed one is named on the teacher's page. Two handwritten PDFs are still not guessed between. |
| Failed checks 3 times (1) | Known problem 6: `concepts_needing_practice` cited I1 on every retry. | After one failed model retry, references to things that are not evidence are removed and named as a reason for a check. Marks and text stay as they are, and all checks run again. |

A student who uploads one notebook twice (.ipynb and saved as a web page) made the model forget which one it cites. When all cells and outputs are the same, the copy is read once and named in the notes. Notebooks that differ are both read.

Repeated privately on the same 6 submissions with the real models: 5 of 5 got both reports in one run, 3 of them after removed references. The sixth had the two copies. A submission takes about 6 to 10 minutes after OCR, because most first answers fail a check and are asked again.

If one page (or up to 10% of the pages) still cannot be read, the draft is written, says which pages it does not consider, and is marked "Needs review". With more unread pages there is no draft.

### Maximum context 262144 (2026-12-28)

The user set the maximum to 262144, the limit of qwen3.5:9b. Measured with invented text on the RTX A4000 (16 GB):

| num_ctx | On the GPU | GPU memory free | Prompt tokens | Reading | Writing |
|---|---|---|---|---|---|
| 65536 | 100% | 6.1 GB | 50225 | 25 s | 45 tokens/s |
| 131072 | 100% | 4.1 GB | 115225 | 70 s | 37 tokens/s |
| 212992 | 100% | 1.5 GB | not measured | - | - |
| 262144 | 82% | 0.8 GB | 231471 | 323 s | 4 tokens/s |

- Below 131073 the whole model must be on the GPU, as before. The two largest sizes may keep up to 30% in normal memory.
- At 262144 one long answer can take 30 to 50 minutes, and up to 3 attempts are made. The limit for one request is now 2 hours. Other jobs wait meanwhile.
- The request path of V2 read 218975 tokens at 262144 and found all 3 planted facts. The quality of a real evaluation at that length is not tested.

Next steps:
1. Force re-run the 6 held submissions with V2, and let the teacher check the drafts.

**Not included:** unfinished V1 matching fixes (notebooks saved as HTML, several PDFs, headings by wording or order, a report for every student). They are uncommitted in the worktree `authportal-ai-fixes`. Do not merge or delete them.

## V2.1: new student report and marking fixes (started 2026-12-29)

**Order from the user:** copy the V2 kit to `reference/v2.1` and change only the copy. V2 stays selectable. Work on branch `evaluator-v2.1` in its own worktree. On the same day the user approved going live, pushing and restarting the services after the tests.

Rules to build in:
1. Check handwritten programs as well as uploaded code, and say which one has the mistake.
2. Different sample inputs or outputs in the record and the notebook are normal. They are not a mismatch and not a sign of copying.
3. The 3 required test cases are counted in the record.
4. Suspicions about copying go to faculty only, with evidence.
5. A mistake from the record needs its page number. If it could be an OCR error, it goes to faculty and not to the student.

Student report: A4. Page 1 "What you did" (question table, marks, viva task). Page 2 "Your mistakes and the correct answers" (page 3 when needed). The user's teacher supplied a sample PDF as a reference for layout and wording. It is not in the repository, and nothing about its student, mistakes or marks may be copied.

Python checks that every manual question appears once and that every quoted line exists on that page or in that cell. Otherwise the line goes to faculty.

**How it works:**
- The goal of each question is written once per week, without any student text.
- The handwritten and the uploaded programs are found in separate requests. Then each program is tested alone.
- Python gives the model facts about conditions, formulas, types and syntax (`pipeline/facts.py`). Student code is never run.
- Python puts each correction into a copy of the program, and the copy is tested again. A mistake reaches the student only when the corrected program passes. Otherwise the question says "Check with faculty".
- A record mistake that is only punctuation can be an OCR error. It goes to faculty with its page, unless the uploaded file has the same line.
- The model returns data only. Python writes the student view and adds the marks, and Jinja2 makes the pages.

- Python checks that a goal has every number of its question, and the formula for an area, a volume, a temperature and the like. It also finds decimal gaps between two limits (89.5) and a named conversion that no line does. Such a question is never "Right".
- The OCR sometimes writes a page of lines as one HTML table (26 of 413 saved pages). V2.1 turns it back into lines. Only the OCR's own table form is changed. A Python line without its colon is never "Right".
- When one program has several mistakes, each one is tested without the others. A correction that is not needed goes to faculty only.

**Choosing the version:** `"kit"` in `settings.json` is "v2.1" or "v2". The portal's evaluator "V2" uses it for every new job. Since portal 2.1 the pages show it as "V2.1": the result file carries `evaluatorVersion` (from `"kit"`), and the job keeps it. The value in the API and the database stays "V2".

**Stopped job:** the V2 job 445ab9cb (42 students) was stopped on 2026-12-29 at the user's request. It is marked as failed in the portal with the message "Stopped by the administrator", so the worker does not take it again. The user starts a new one. Do not start it.

**Also fixed:** in a portal job with several weeks, the second week stopped with "GPU busy", because the model of the week before was still loaded. This was in V2 as well.

**Live since 2026-12-29, 14:02.** Only the evaluation worker was restarted. The portal and nginx did not change.

### Portal 2.1 (2026-12-29)

- The JAR is now `authportal-2.1.jar`, and `/health` names the version. Migration V38 adds two empty columns (the kept profile of a subject, the exact version of a job).
- Teachers see the report pages and the OCR text of the drafts of their own labs, also when V2 made no report ("No report, needs your check"). The list of submissions renews itself every minute.
- The evaluation ZIP holds every file that the student handed in, with its own name, in `students/<ID>/original_files/`. A file that cannot be read is named in `MISSING_FILES_NOTICE.txt` and in the manifest.
- A subject can get another name. Its evaluator profile stays, because the profile is kept with the subject at the first change.
- One V2.1 student takes longer on real records than in the tests: the first one of a live job took about 27 minutes after the OCR.

**Results with qwen3.5:9b on invented students.** The full runs came before the last small fixes. Afterwards only the questions that these fixes affect were tested again.

| Test | Planted | Found and shown | Faculty only | Missed | False, shown to the student |
|---|---|---|---|---|---|
| The 7 mistakes in the notebook | 7 | 7 | 0 | 0 | 0 |
| The 7 mistakes in the record, typed text | 7 | 5 | 2 | 0 | 0 |
| The same record through the real OCR | 7 | 5 | 2 | 0 | 0 |
| Other mistakes | 7 | 6 | 1 | 0 | 0 |
| Second week | 8 | 7 | 1 | 0 | 0 |
| Java week | 2 | 0 | 1 | 1 | 0 |
| Correct programs (24 Python, 2 Java) | 0 | 0 | 0 | 0 | 0 |

Known limits: Java is weaker than Python, because most facts of `pipeline/facts.py` are for Python. In the Java week `balance = amount;` was missed in the upload, although an earlier version found it. Faculty sometimes gets a wrong claim about a correct line, with the reason. A student with 10 to 12 questions takes about 6 to 12 minutes.

## V2.2: better reading and program checks (started 2026-12-29)

**Order from the user:** improve the OCR and the accuracy of the program checks, using two audits of finished V2.1 evaluations (one Python week, one Web Technologies week), add what else is found, push to `main` and make it live. The two evaluation ZIPs were analysed outside the repository. No name, ID, mark or student text of them is in the repository.

**What the audits found, and what V2.2 does** (details in README.md):

| Finding | V2.2 |
|---|---|
| Reading errors were reported as mistakes | Two readings of each page, a third for proof, and doubtful signs go to faculty only |
| Mistakes in the notebook were missed | Python proves the common kinds, and works out what simple programs display |
| Cells or pages were matched to the wrong question | Headings and question texts are matched by Python |
| Too many "Check with faculty" | Only when something really needs a person |
| The manual and the work were about different tasks | Checked twice, said first in both reports, and not tested against the wrong manual |
| A student had no report because of a README file | The file is left out and named. `why_no_report.txt` in the ZIP gives the reason for each student without a report |
| Evidence that does not exist | Ids of inconsistencies become the evidence at the same place |

The first reading is kept: `reading.json`, and `ocr_first_reading.txt` in the evaluation ZIP.

**Known limits:** a real mistake that is only one doubtful sign in the handwriting goes to faculty, not to the student. A handwritten program with a missing line cannot be followed, and faculty gets a note. Programs with files, classes or libraries go back to the tests of V2.1. Java, SQL and HTML have no such proofs. The mistakes that V2.2 shows are still a draft until faculty checks them.


**Results with qwen3.5:9b on real work.** Six students of a Python week with 15 questions, and four of a Web Technologies week. Names and texts stay outside the repository.

| Six Python students | V2.1 | V2.2 |
|---|---|---|
| Code mistakes shown to the student | 55 | 25 |
| Spelling mistakes shown to the student | 92 | 13 |
| Questions with "Check with faculty" (of 90) | 42 | 7 |
| Time for one student after the first reading | 26 to 54 minutes | 7 to 15 minutes |

- Every code mistake that V2.2 shows was read by hand. For the record that is hardest to read, the pages were compared too, and all 9 shown mistakes were real. For the other records the text was compared, not each page.
- For the student with a reference report by a teacher, V2.2 found the 12 known code mistakes in both runs and gave 68 of 100, like the teacher. This is one student only.
- For 70 of 75 saved notebook outputs there is an input with which `trace.py` gives exactly the same text. For 4 no such input was found, and 1 program was not followed.
- All four Web Technologies students got both reports, with the warning that the manual is about another task. V2.1 gave no report to one of them.
- The last small fixes (section numbers, source of the results) are covered by tests. Only the student who needed the first of them was evaluated again after it.

## Portal 2.3: teacher dashboard and time report (2026-12-30)

- **Teacher dashboard:** the section was worked out from the digits of the student ID whenever its name was not a plain number, so 1,194 of 1,420 students stood in a wrong section. The page now shows the stored class only. A teacher gets the students of the classes assigned at that moment. The open page asks again every minute. Administrators get every enrolled student and the students without a class, in both semesters.
- **Time report:** see README. New columns `started_ms`, `finished_ms` and `timing_json` (migration V39). Jobs from before 2.3 have no such times, and the page says so.
- The evaluator itself is unchanged: still V2.2, with the same prompts, checks and marks.

## V3 (2026-12-30)

- `portal_run_v3.py` evaluates one student with text that Gemini read in the portal. It has no record PDF, starts no OCR engine and refuses pictures. See `docs/EVALUATOR_V3.md`.
- It uses the V2.2 kit without a change. Only the proof of a mistake is different: with one reading, doubtful signs go to faculty.
- Tested with invented submissions only.

## v0 (2026-12-30)

- `portal_run_v0.py` is the default evaluator of the portal: one reading by PaddleOCR, code as text, approved course knowledge and relationships from the portal, then Qwen with the V2.2 kit without a change. See `docs/EVALUATOR_V0.md`.
- Qwen gets text only. The second and third look at a page, which V2.2 has, is not allowed here, so more doubtful signs go to faculty.
- `knowledge/concepts.json` names the concepts of each subject and the experiment of the profile that each one belongs to. A test checks every name against the profile.
- The shared modules got small additions (`context` in `evaluator.py` and `batch_eval.py`, `reading_settings` in `ocr.py`). The tests of V2, V2.1, V2.2 and V3 pass without a change.
- Tested with invented submissions. The semantic search runs with PostgreSQL + pgvector 0.8.7 and `qwen3-embedding:0.6b` (5 tests against a real database). docs/EVALUATOR_V0_ARCHITECTURE.md has the phases and the measured times.

## v0 0.2: fewer calls and repeats (2027-01-01)

Why 0.1 asked so often: every claimed mistake got its own second look, each correction started the program test again (up to four rounds), and a small fault in the form of an answer (a missing evidence number, a line number) made the model write the whole report again. With temperature 0 a repeat often gave the same answer.

What 0.2 does instead:

- One test and one joint second look for each program (`one_look.py`). Program tests and line checks repeat at most once.
- Code settles what code can settle: web files are read by `web_facts.py`, and references and line numbers are repaired by `marks_repair.py`. No score is changed there.
- Code tells the model what kind of value a JavaScript name holds (`web_values.py`). Without this, 0.2 missed two mistakes that 0.1 always found: numbers from boxes joined as texts, and `undefined` where the browser answers `null`.
- An uploaded web program in which the web test proves nothing gets one second opinion: the program test of V2.2, asked once. It costs about one call for each submission, and it finds mistakes that 0.1 found and 0.2 had missed.
- The parts of a report that Python writes itself always fit the form. Before, one line with only a bracket too many had an empty correction, and the complete report was thrown away after three equal answers. The same request is never sent twice.
- One context size, so the model is loaded once. Pages are read ahead, and a page that gets stuck is read again in two halves, so its text is not lost.
- A submission that is finished stays finished when a job starts again.

Measured with real submissions (old and new program, same files, averages):

| | 0.1 | 0.2 |
|---|---|---|
| Web lab, complete runs, 10 submissions: evaluation | 630 s | 273 s |
| Web lab: page reading | 181 s | 108 s |
| Web lab: calls / repeats for each submission | 27.0 / 5.4 | 11.9 / 0.6 |
| The same with the second opinion, which was added later (measured with 6 other submissions: one call and about 30 s more, same marks) | | about 13 calls, about 300 s |
| Python lab, 12 submissions with about 16 questions: calls / repeats | 92.9 / 13.3 | 79.2 / 8.8 |
| Python lab: model time for the same work | 100% | 72% |
| Python lab: submissions without a report | 1 of 12 | 0 of 12 |

Marks (middle of four markings of the same work, 0.2 against 0.1): web lab +0.3 on average (6 submissions), Python lab -1.7 on average (15 submissions).

Mistakes in programs: 26 new invented programs that were written after the last rule (14 with one planted mistake, 12 right). 0.1 found 6 mistakes, 0.2 found 9, among them all six of 0.1. Neither called a right program wrong. The older 167 programs helped to build 0.2, so their numbers are kinder to it and are not given here.

The second opinion first blamed a few real web submissions wrongly. Since then its claims count only when a test saw this line fail, or when code proves them. With the final code all remarks on the 49 real web submissions of the first week were read one by one, and no wrong one is left.

Known limits:

- The marks step itself is not stable. The same work, with one empty line more in the request, moves by 6 marks on average and by up to 18. The size of the difference between 0.1 and 0.2 (2 to 4 marks for one submission) is about the size of this movement. The middle of several markings would make it steadier. That is not built.
- These numbers show that 0.2 marks like 0.1. They do not show that the marks are right, because no teacher has marked this work. Every report stays a draft.
- In the Python lab most calls that are left belong to the output test of V2.2 (about 26 for each submission). It was not changed.
- No version finds every mistake.

Back to 0.1: `"v0": "0.1"` in `settings.json`. No restart is needed, every evaluation starts its own program.

## v0 0.3: ten times faster for a Python week (2027-01-01)

Why 0.2 was slow: `trace.py` could not follow 334 of 703 real programs of a week about lists, sets and dictionaries. 259 of them only because it did not know how many values the program asks for. So the model calculated them by hand: 584 of 1,195 seconds for each student, and wrong results for right programs. The answer about the marks took 261 seconds more, because the complete form of V2.2 was written, and a cut answer was written again.

What 0.3 does instead is listed in `docs/EVALUATOR_V0.md`. New modules: `pipeline/follow.py`, `pipeline/placing.py`, `pipeline/short_report.py`. They are switched on by `ShortReading` in `portal_run_v0.py` only. V2.2, V3 and v0 0.1 and 0.2 run as before, and all their tests pass.

Measured with the same 4 hand-ins of a Python week with 15 questions (stored page texts, so without page reading):

| | 0.2 | 0.3 |
|---|---|---|
| Evaluation of one student | 1,126 to 1,299 s | 66 to 132 s, 91 s on average |
| Requests to the model for one student | 75 | 24 |
| The answer about the marks | 6,700 to 10,000 tokens, 261 s | about 1,000 tokens, 23 s |
| Reports | 3 of 4 | 4 of 4 |

Page reading did not change: about 108 s for a record.

Mistakes in programs (`python -m tests.planted_lists`, 15 invented programs about lists, sets, dictionaries and loops, each one right and with one mistake): no right program was blamed, 12 of 15 mistakes were found and proven. One of the three others was lost because the model named the same correction twice. That is corrected since then.

The marks are higher than those of 0.2 for the same work (Python week 86 to 100, before 78). The reasons of 0.2 were read one by one: most marks were taken away for missing screenshots, for wrong letters of the page reading, for programs that were not repeated in the record, or for scripts that were said to run too early. None of these is a fault of the student. 0.3 asks for the biggest gap before each score instead. When a mark was lowered for one of these reasons all the same, the model judges once more, and the teacher is told when it insists.

Known limits:

- A program is called right when its results for a few inputs are what the question wants. A mistake that needs another input can stay unseen.
- `follow.py` does not know classes, files, modules such as `random`, and `global`. Such programs go to the model's test as before.
- The order of texts in a Python set changes from run to run. Here it is always the same, so the real display can have another order.
- The marks are as unsteady as before, and no teacher has marked this work. Every report stays a draft.

Back to 0.2: `"v0": "0.2"` in `settings.json`. No restart is needed.

## v0 0.4: LangGraph, LangChain, a second look with tools, hints (2027-01-01)

What 0.4 does is listed in `docs/EVALUATOR_V0.md`. New modules: `pipeline/flow.py`, `pipeline/second_look.py`, `pipeline/course_notes.py`, `pipeline/hints.py`. `StepReading` in `portal_run_v0.py` switches them on. 0.1 to 0.3, V2.2 and V3 run as before.

Checked without the real model:

- 0.4 sends the model exactly the requests of 0.3 as long as no mark needs a second look (`tests/test_v04.py`, one by one).
- A job that stops while the model is thinking ends within 0.1 s, like 0.3, and "Retry failed" continues at the open step.
- LangSmith settings are removed before the packages are loaded, and no connection is opened during an evaluation. The comparison tool refuses every student that is not one of its three invented ones.
- Hints on 191 stored reports: 81 have a mistake in a program, 56 would get a hint. For the other 25 no topic is certain: the wrong line is a simple assignment, a call, a `print`, or a line that Python cannot read. Then no hint is shown.

Measured with the real model on the same hand-ins as 0.3 (stored page texts, so without page reading):

| | 0.3 | 0.4 |
|---|---|---|
| Python week, 4 students: evaluation of each | 132, 66, 99, 67 s | 125, 80, 100, 69 s |
| Web week, 4 students: evaluation of each | 188, 202, 142, 118 s | 175, 154, 144, 116 s |
| Marks of all 8 students, each of the 5 parts | | the same as 0.3 |
| The second look at marks (Python week) | | 0.8 requests and 3.0 s for a student |

The differences in time are as large as between two runs of the same version.

Known mistakes (`python -m tests.compare_versions 0.3 0.4`, 3 invented students, 15 programs with a mistake in the second and third): both versions find 13 of 15 mistakes, blame no right program, give the same marks (81, 35, 36) and need 117 requests. 335 s and 345 s. Only 0.4 gives hints, and only to the two students with mistakes.

- Nothing of pgvector changes a mark. Without approved notes of a teacher the search for notes does not run, because nothing else would be new for the model.
- "You had this before" appears only after a teacher has reviewed an earlier week of this student.

Since portal 2.6.0 an administrator can pause, continue and cancel an evaluation (`docs/EVALUATOR_V0.md`).

Back to 0.3: `"v0": "0.3"` in `settings.json`. No restart is needed.
