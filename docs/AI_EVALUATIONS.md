# Private lab evaluations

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
