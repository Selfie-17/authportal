# Evaluator V3: Gemini reads, Qwen evaluates

V3 is a third choice next to V1 and V2.2. V1 stays the default. V1 and V2.2 work as before.

```
Portal page → job with one task per student (MySQL)
  1. Portal (Java): split the PDF → Gemini API, one page per request → pages saved
  2. Workstation (Python): saved text + code files + manual → qwen3.5:9b → marks and reports
  → each report saved at once → draft for the teacher
```

- **Only Gemini looks at the record.** The package for the workstation has no record PDF. `portal_run_v3.py` starts no OCR engine, and `TextOnly` refuses every request that contains a picture. If Gemini fails, Gemini is asked again. There is no other reader.
- **Only Qwen evaluates.** V3 uses the V2.2 prompts, checks, marks and reports without a change.
- **Two queues.** Several records are read at once. The workstation evaluates one student at a time, as soon as that student's text is there. Old and new versions share the workstation: the older request goes first.
- **Student code is never executed.** Every report is a draft until a teacher checks it. No email is sent.

## Settings (portal `.env`)

| Setting | Default | Meaning |
|---|---|---|
| `GEMINI_API_KEY` | empty | The key. It stays in the portal: never in the page, the logs or the workstation. |
| `GEMINI_BILLING_CONFIRMED` | `false` | Set it to `true` only after billing is on for the project of the key. Until then V3 cannot be started. |
| `GEMINI_OCR_MODEL` | `gemini-3.5-flash-lite` | V3 never changes the model by itself. |
| `GEMINI_CONCURRENCY` | `3` | Requests to Gemini at the same time (1 to 16). |
| `GEMINI_RETRIES` | `4` | More tries for one page. |
| `GEMINI_TIMEOUT_SECONDS` | `120` | For one request. |

Restart the portal after a change.

**Why billing matters:** Google's terms for the unpaid service say that people may read what is sent and that Google may use it, and that personal information must not be sent. Records can show names and IDs. The terms also ask for users of 18 or older, so ask the college first.

## What happens when something fails

| Problem | What V3 does |
|---|---|
| Timeout, no connection, HTTP 5xx, wrong form | Asks again with growing, partly random waits. Then the student goes back to the queue, up to 3 rounds |
| HTTP 429 | The same, and waits as long as Google says (`Retry-After`, `retryDelay`). Nobody else asks during that wait. A wait over one minute is spent in the queue |
| Free tier, refused key, unknown model | Stops at once with the reason. Nothing else is tried |
| Page blocked, too long or not copied by Gemini | The page is marked as not read. It never counts as missing work. If too many pages are missing, the student needs review |
| Damaged PDF, no PDF, two handwritten PDFs | Needs review, with the reason |
| Workstation stops, GPU busy, unusable answer | Only the evaluation is tried again, up to 3 times. The saved text is used |
| Portal restarts | Reading goes on with the pages that are missing |

Good pages are never sent twice. The same PDF with the same model and prompt is read once, also for a later run. A failed student never holds up the others.

## Pages and endpoints (administrators)

**AI evaluations → Evaluation Reports → Progress** shows both stages of every student, the measured times, the text that Gemini read, and the retry buttons. **Compare versions** shows measured times and failures of V1, V2 and V3. It does not say which one marks better.

| Endpoint under `/api/academics/ai-evaluations` | Purpose |
|---|---|
| `POST /` with `"evaluator": "V3"` | Start |
| `GET /{id}/progress` | Stages, times and retries of every student |
| `GET /{id}/extraction?workId=&studentId=` | The text that Gemini read |
| `POST /{id}/retry` `{"stage": "OCR" or "EVALUATION", "students": [...]}` | Repeat one stage. Both fields are optional |
| `GET /comparison` | Numbers for each version |

The older endpoints (list, detail, times, report, export, retry-failed, force-rerun) also work for V3.

## Storage (migration V40, only additions)

- `lab_document_extractions`, `lab_extraction_pages`: what was read. Found again by the SHA-256 of the PDF and of the reading settings.
- `lab_extraction_calls`: every request, with start, duration, result and tokens.
- `lab_evaluation_tasks`: both states, times, tries and the result of each student.
- `lab_evaluation_jobs.config_json`: the models and settings of the job.
- Google's whole answers are in the file storage under `evaluations/extractions/`.

All times are stored in UTC milliseconds. Durations come from a clock that never jumps, except the whole evaluation stage, which is the difference between two stored times. A time that was not measured is empty. The reading time is that of every try, also after **Read again**.

## Limits

- One reading cannot prove a small sign. V2.2 compares two or three readings. V3 therefore sends doubtful signs and single misspelt words to the teacher, not to the student.
- Qwen gives the marks in one answer together with the reasons, so there is no separate time for "marks" without the reasons.
- Accuracy on real handwriting has not been measured. That needs pages that a person has checked.

## Go back

Set `GEMINI_BILLING_CONFIRMED=false` and restart: V3 can no longer be started. To go back completely, start the 2.3 program again. The new tables and columns can stay, because 2.3 does not use them. Its worker cannot finish V3 jobs, so do this only when no V3 job waits or runs.
