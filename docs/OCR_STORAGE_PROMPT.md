# Prompt for permanent OCR storage

Implement durable OCR transcript reuse for the RGUKT Lab Portal Python evaluation worker. Keep the running backend JAR, portal database, frontend, and evaluation service online. Do not restart services, queue live jobs, send notifications, or change existing grades.

- Save the complete validated transcript immediately after successful OCR, before grading, so a grading failure does not require another scan. Preserve page order, text, legibility and limitations. Never promote partial or unreadable results.
- Use a private workstation data directory separate from the 24-hour cache. Store one atomic JSON record per work, student, hand-in, revision, PDF SHA-256 and OCR configuration. Use opaque file names, directory mode 0700 and file mode 0600. Keep student data and paths out of logs.
- Before rendering a PDF, check the stored identity, checksum, schema and page coverage. On a valid hit, restore transcript.json and proceed with the current grading rules. Skip PDF rendering and OCR entirely. Changes to the rubric alone must not invalidate OCR.
- Safely recover from corrupt entries and storage errors. Keep prior revisions separate. Preserve existing V3 grading, moderation and teacher approval behavior.
- Add automated tests for cross-job reuse after grading failure, expiry of temporary checkpoints, isolation of students and revisions, PDF changes, OCR version changes, invalid records, interrupted writes, and permissions.
- Document the storage location, retention, backup requirements, invalidation policy and limits. Report the test results and verify that the running services were left untouched.
