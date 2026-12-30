# Private lab evaluations

This page is about V1. The default evaluator is v0, see [EVALUATOR_V0.md](EVALUATOR_V0.md). For V2 see `lab-evaluator/README.md`, for V3 (Gemini reads, Qwen evaluates) see [EVALUATOR_V3.md](EVALUATOR_V3.md).

## Enable the service

1. Generate a new secret with `openssl rand -hex 32`. Set it as `RGUKT_WORKER_TOKEN` in the Spring backend environment and on the trusted workstation. Keep it out of Git, frontend settings and logs. Anyone holding it can claim jobs and retrieve submissions. A missing or short key disables new jobs.
2. Deploy the updated backend and frontend. Spring runs Flyway V24 on startup against MySQL 8. The portal uses its existing email service. Verify the sender configuration and the requesting admin's address. Failed email delivery leaves the private results available.
3. On the workstation, use Python 3.11+, Poppler (`poppler-utils`) and Ollama with `qwen3.5:9b` on loopback port 11434. Run from the repository root.

```bash
cd analyser
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python -m unittest
ollama list
```

If the model is missing, run `ollama pull qwen3.5:9b`. Start the worker with your backend origin, omitting `/api`. Use HTTPS for a remote portal. The following example uses a local backend.

```bash
export RGUKT_PORTAL_URL=http://127.0.0.1:8080
read -rs -p 'Backend worker token ' RGUKT_WORKER_TOKEN
echo
export RGUKT_WORKER_TOKEN
.venv/bin/python portal_agent.py
```

Keep the worker running while evaluating. It polls outbound every ten seconds when idle. No inbound GPU port is needed. For unattended operation use the supplied user service example with the two variables in a private file at `~/.config/rgukt/evaluator.env` (mode 600). Use one `NAME=value` per line. Adjust its paths for your checkout and copy it to `~/.config/systemd/user/rgukt-evaluator.service`. Run `systemctl --user daemon-reload` and `systemctl --user enable --now rgukt-evaluator.service`.

## Run a batch

1. Open **Admin → AI evaluations**. Filter by session, semester, branch, year, subject, section and week. Check the selected rows and submission count. Start with a small synthetic assignment.
2. Click **Evaluate selected**. Confirm the subject profile and enter the experiment IDs from each week's manual. Use the designated text PDF or paste verified requirements, including expected results, if the manual is scanned.
3. Click **Start evaluation**. You can close the browser. Return to **Private evaluation reports → View reports** and search by student or work ID. Expand a row to inspect evidence, provisional marks, feedback and viva questions. Check the originals before using any marks.

The worker downloads the selected portal ZIP, including relevant materials, submissions and roster metadata, in a private temporary directory. It processes one handwritten PDF and supported code per complete submission. It never executes student code. Six supplied subject profiles are adapted for weekly assignments. Unclear scans and incomplete records are flagged or skipped. The worker submits structured drafts and status messages, then removes its temporary files during normal cleanup.

Only the initiating admin can view that job in the portal. If at least one report was generated, only that admin is emailed a count and viewing instructions. There are no report attachments, student emails or changes to published grades. Treat stored reports and database backups as private student records.

## Troubleshooting

- On the workstation, run `journalctl --user -u rgukt-evaluator.service -f` to follow new jobs. Look for the stage, prompt size, validation rule and attempt number. Row numbers follow export order. The delivery summary counts drafts, skipped rows and failures separately. A successful delivery can contain zero drafts.
- **Input too long** means the combined instructions and submission exceed the worker's 76,000-character guard. Larger prompts use a 32,768-token model context. The worker also rejects truncated responses. Split large assignments by experiment and retain the required evidence.
- **Model output failed validation** means three attempts failed checks. Inspect the stage and rule in the workstation log. The worker omits raw validation messages because they can include student work.
- After fixing a failure, use **Retry failed** on the original job to queue only failed submissions. Skipped submissions require separate review.
- **Queued** means the workstation has yet to claim the job. Check the backend URL, shared secret and worker process.
- **Partial** means some submissions were skipped or failed. Read the row messages before retrying.
- If submissions changed before download, refresh the preview and start a new job. A stopped worker's lease expires after ten minutes. After three interrupted attempts, the next poll marks the job failed.
- **Unavailable** or **Failed** in the email column means the admin should check the portal directly and verify mail settings.

## Numbered Python exercises

The workstation uses question-level review for weekly jobs with one experiment ID, direct Python files, and a sequential numbered list under a supported heading such as “Questions to Be Covered” or “Exercises”. Use numbered comments such as `#1.` and `# Q2` or individual files named `q1.py`, `q2.py`. The worker separates sample solutions from assigned questions. It extracts the required observation sections, test count and explicit restrictions. It preserves the existing whole-submission route for unsupported layouts, custom marking schemes it recognizes, instructor comparison files, notebooks, ZIPs, other languages and multi-experiment jobs.

The parser checks activity against the entire Python file. It never imports or executes student code. Transcription uses a thumbnail orientation check, page references and selective contrast-enhanced rereading. Unreadable records are held for manual review. Question boundaries and transcribed test rows remain estimates. Numeric comparison is limited to simple two-input arithmetic tables.

For each mapped question, two local calls review evidence. The second receives the proposed viva and answer but no first-pass judgments. Both calls use the same model, so agreement alone is insufficient for a deduction. A quoted line may be real but irrelevant. Check the full record before accepting results.

### Provisional rubric

Each question starts with five dimensions of 20. The worker averages each dimension across questions, rounds each average to one decimal place and sums the five averages. This is a deduction-based estimate. It can be generous when evidence is unresolved. The values below are software defaults, not a faculty-approved grading key.

| Dimension | Current automatic deductions |
| --- | --- |
| D1 Completion | 20 for a heading with no implementation, replacing any inactivity penalty |
| D2 Implementation | 12 for an inactive block, a file blocked by a syntax error, or direct constant arithmetic with a zero divisor |
| D3 Results | Proportional shortfall for a readable partial table when both reviews agree and the code accepts input |
| D4 Consistency | 10 for a supported input-count mismatch that both reviewers classify as material |
| D5 Presentation | 5 per missing required aim or description heading when both readings find the layout incomplete |

All other unverified allegations are review items or advisory observations. A high provisional score does not prove executability or verify every recorded output. Faculty decide the official marks. No new reports are emailed to students.

### Permanent OCR transcripts

The portal worker stores a complete, readable transcription before grading under
`~/.local/share/rgukt-evaluator/transcripts/` on the workstation. This private
directory (0700) contains one JSON file (0600) per submission revision, PDF and
reader configuration. The archive has no automatic expiry. It is separate from
the 24-hour inference cache and from the backend database. The files contain
sensitive plaintext, including any identifiers written on the original pages.
Restrict access to the evaluator account and include the directory in protected
backups if it needs to survive disk or workstation replacement.

A match requires the same work, student, hand-in, revision, SHA-256 of the PDF,
OCR model tag, instruction and extraction version. On a validated match the worker
restores the entire transcript to the job's private scratch area without rendering
the PDF or running OCR. Grading still uses the current rubric and manual.
An unreadable or partial scan is never promoted to permanent storage. A damaged
entry is ignored and replaced after successful extraction. Changing the PDF or
revision creates a different key and preserves older records. Bump `OCR_VERSION`
in `analyser/reader.py` when changing preprocessing or replacing weights under
the same tag to invalidate both temporary and permanent OCR lookups.

The worker logs `archive=saved`, `archive=hit`, or a storage error without
student data. If storage is unavailable, the worker can still grade the current
scan. Standalone CLI experiments and historical jobs are not automatically
imported. The next portal evaluation creates the first archive entry for each
submission. No backend change is required.

### Recovery and live progress

The agent uses `~/.cache/rgukt-evaluator` (directory mode 0700, files 0600) for local, unencrypted intermediate evidence. A checkpoint may contain private transcriptions and model excerpts. Keys depend on the stage, input and prompt/schema or extraction version. The worker ignores entries after 24 hours. Expired files are removed at job start and hourly while the agent runs. Changing the model behind the same Ollama tag requires clearing its cache to force new reads. The CLI disables checkpoints unless `RGUKT_REVIEW_CACHE` is set to a private directory.

One transient network retry is allowed per question pass, with up to three attempts for invalid model output. A new retry or reclaimed job reuses successful unchanged passes. Unfinished passes resume from their start. An agent restart is required for agent changes. The updated backend accepts optional stage counters in worker heartbeats every 15 seconds. It uses the existing job message field and requires no database migration. Old agents can continue sending empty heartbeats. The frontend displays the current page or per-submission question number on active jobs.

### Live V3 calibration

Portal workers automatically select V3 for single-experiment, numbered weekly Python assignments with direct Python files, an explicit requirement for executable code and no recognized custom weights. The worker logs `stage=rubric version=V3`. Unsupported assignments keep their previous grading path. Eligible submissions with insufficient evidence are skipped for faculty review. The standalone CLI still requires `--weekly --calibrated` to request V3. No JAR change is required.

The five dimensions still carry 20 points each. V3 treats completion and implementation as one 40-point delivery decision for an inactive answer. The default split below is a proposed policy, not an empirically fitted grade or an official marking scheme.

| Evidence | D1 completion | D2 implementation |
| --- | ---: | ---: |
| Active solution with no identified defect | 20 | 20 |
| Attempt present only in a string or comments | 5 | 8 |
| Empty heading or placeholder alone | 0 | 0 |

The 5 points recognize an attempt. The remaining 15 completion points require an active submission. The 8 implementation points preserve V2's partial algorithm credit. This allocation replaces the previous source scores. It does not apply another percentage penalty or reduce the other three dimensions for inactivity. The record keeps its evidence-based credit. Distinct input procedures can still affect D4 independently. An active block has not necessarily been executed or tested.

V3 withholds a numeric recommendation when sources cannot be mapped, the file fails parsing, the assigned rubric has custom weights, or the record or required test table cannot be read. Unresolved qualitative issues remain visible for faculty review. Compare against independent faculty marks across several weeks before applying the policy to a cohort.
