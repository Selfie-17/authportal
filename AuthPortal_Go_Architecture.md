# AuthPortal Go Architecture

**Implementation blueprint · 27 November 2026**

## 1. Architecture decision

Build **one Go backend with feature modules** and a separate **background worker** from the same Go repository. Keep the React/Vite frontend, existing Aiven MySQL schema, and private Backblaze B2 storage. Move the API and MySQL as close together as provider availability allows, ideally into the same region. Keep Redis or Valkey for short-lived shared state. Use MySQL as the source of truth for users, submissions, marks, and jobs.

This design targets **1,400 active users**. Capacity depends on what they do at the same time. The current project has no verified 1,400-user result. Go is an opportunity to improve startup and resource use. The main workload changes are bounded SQL queries, direct file transfers, and background jobs.

```mermaid
flowchart TD
    U["Students, teachers, admins"] --> WEB["React frontend and CDN"]
    WEB --> EDGE["HTTPS load balancer"]
    EDGE --> API["Go API replicas"]
    API --> DB["Aiven MySQL"]
    API --> SHARED["Redis or Valkey"]
    API --> B2["Private Backblaze B2"]
    WEB -->|"Signed uploads and downloads"| B2
    WORKER["Go background worker"] --> DB
    WORKER --> B2
    WORKER --> MAIL["Gmail API"]
```

The API owns access decisions and metadata. The browser transfers files straight to B2 after authorization. The worker handles file validation, ZIP creation, and mail. The worker and API can be scaled independently.

## 2. Scope and access rules

| Role | Build first | Existing behavior to decide explicitly |
|---|---|---|
| Student | Sign in, upload C source files and a PDF, view own submission status and history, replace a submission | Own-file downloads and deleting own submissions exist today. Confirm the desired delete and retention policy. |
| Teacher | View a searchable student grid with Week 1–12 marks and open the relevant report | The Java app currently also allows edits to scores and feedback, evaluation deletion, email actions, and ZIP downloads. Proposed Go launch policy keeps teachers read-only unless these permissions are explicitly approved. |
| Admin | View dashboard and users, change roles, import evaluation JSON, request ZIPs, send report mail and test mail | Existing account creation and disable, submission and feedback management, email automation, and email retry UI can be brought over according to the agreed feature scope. |

Enforce role and object ownership in Go, including on every request for a signed download URL or job result. Define teacher cohort scope with the department before launch. If teachers should see only assigned sections, model those assignments explicitly. Protect the final active admin and audit role changes, imports, report emails, and administrative deletions.

## 3. Backend layout and request handling

| Area | Suggested implementation |
|---|---|
| Entry points | `cmd/api`, `cmd/worker`, and a separately run migration command |
| Feature modules | `internal/auth`, `internal/submissions`, `internal/evaluations`, `internal/admin`, `internal/jobs` |
| Infrastructure | Go `net/http`, `database/sql` with a MySQL driver, explicit SQL via sqlc or hand-written queries, S3-compatible client for B2 |
| API contract | OpenAPI with request and response examples, consistent errors, pagination, and contract tests against the React client |
| Deployment | One container image with different API and worker entry points. Use graceful shutdown and separate liveness and readiness endpoints. |

Pass request contexts to SQL and external calls. Use explicit HTTP and SQL deadlines. Limit JSON and request sizes. Keep jobs out of request goroutines. Use structured logs with route, request ID, status, and duration. Keep student files, credentials, JWTs, and signed URLs out of logs. Collect route p95, error rate, MySQL pool wait and in-use connections, queue age, worker failures, and upload completion failures.

### Authentication

- Reuse the existing unique email index and preserve user IDs, password hashes, identity links, and role values. Verify compatibility with representative Spring BCrypt hashes and non-ASCII passwords before enabling Go login. Keep the database lookup and password verification separately timed. Release the SQL connection before hashing. Bound the number of simultaneous password verifications and measure the effect under a login burst.
- For Google sign-in, validate the issuer, audience, expiry, nonce, and the account claims required by your institutional login policy. Store OAuth state and the app's one-time exchange codes in the shared store with short expiry and atomic consumption. Test a callback and exchange on different replicas.
- Preserve the current browser auth contract during migration where practical. If changing token format or signing keys, plan a controlled re-login. Enforce account-disable and role changes across replicas through explicit session or token revocation. Treat shared-state failure as an authentication failure for flows that require single-use or rate-limit state.

### Database and dashboard

- One long-lived SQL pool per process. Calculate the total connection budget across maximum API replicas, workers, migration jobs, and operational headroom. As a staging hypothesis, start with 10–15 open connections per API replica and 4–8 per worker, then measure. Verify TLS and hostname validation for the database connection.
- Retain the current submission uniqueness rule on user, week, year, and section during migration. Add an explicit term or course-run identifier only after the department defines how multiple terms should coexist.
- Page roots first, then batch related rows. For the teacher grid, select a page of student IDs or an explicit cohort, then fetch summary marks for weeks 1–12 for those IDs. Use stable ordering with a unique tie-breaker and server-side filters. Retrieve detailed evaluation JSON and PDF data only when a report is opened.
- Check query plans with realistic data before adding indexes. Candidate access patterns are submissions by owner and date, admin submissions by selected filters and date, and evaluation by student, week, and provider. Aggregate dashboard counts in SQL. Add scoped caching only where measurement justifies it and define freshness after updates.
- Keep transactions short. Fetch and authorize file metadata in SQL, then open storage after the transaction ends. Record database wait, execution, and file transfer independently wherever instrumentation supports it.

## 4. Submit files without routing their bytes through Go

```mermaid
sequenceDiagram
    participant B as Browser
    participant A as Go API
    participant D as MySQL
    participant S as Private B2
    participant W as Worker
    B->>A: Create upload session with file manifest
    A->>D: Authorize and reserve staging keys
    A-->>B: Return short-lived signed PUT URLs
    B->>S: Upload C files and PDF
    B->>A: Finalize with idempotency key
    A->>D: Record finalization request and validation job
    A-->>B: Return pending validation status
    W->>S: Validate and promote the verified file versions
    W->>D: Commit accepted revision and receipt
    B->>A: Fetch submission receipt and status
```

Create the upload session for the signed-in owner. Check file count, extensions, size limits, week, and quota. Use an allowlisted CORS origin and server-generated keys. The existing code limits individual files to **20 MiB** and permits up to **20 files**. Decide with the department whether to tighten the new default to one PDF plus the allowed C source files.

A signed PUT can be reused while valid. Treat staging objects as mutable. Bind validation to a verified object version and promote that exact version into a separate private final key with worker-only write access. Confirm version-specific reads or copies in the chosen B2 API. If the provider path cannot pin a version, validate and write the same bytes to the final key in a bounded worker operation. Never publish a mutable staging key. Check actual size, type and content, and keep submitted code as inert data.

Make finalize idempotent and return the existing outcome on retries. Commit the new revision and its file references in one transaction only after the final objects are ready. Keep the previous accepted revision visible until then. Handle expiry, partial failure, duplicates, and cleanup with a worker and a staging lifecycle policy. Show students the difference between **upload received**, **validating**, and **accepted**. Authorize downloads by submission ownership or assigned staff scope before issuing short-lived signed GETs.

## 5. Jobs and integration boundaries

| Job | Processing model |
|---|---|
| ZIP export | Admin request returns a job ID. The worker streams approved files into an archive, stores it privately, and exposes a time-limited download after authorization. Apply limits on archive size and concurrent ZIP jobs. |
| Gmail reports and test email | Queue individual deliveries, rate-limit against the sending account's quota, and store status per recipient. Retry transient confirmed failures with backoff. Flag ambiguous provider outcomes for review to avoid duplicate sends. Keep test email separate from batch dispatch. |
| Evaluation JSON import | Validate schema and provider, store the source privately if retention permits, and upsert by student, week, and provider in bounded batches. Report invalid rows and final counts. |
| Upload validation and cleanup | Lease jobs in MySQL and retry expired leases. Reconcile orphan staging and final objects using retained job metadata. |

Use a durable MySQL jobs table with status, attempt count, run time, lease expiry, and idempotency keys. Write job and business intent together where they must agree. Keep worker concurrency bounded so jobs leave resources for sign-in and submissions. The portal imports evaluation results. Running OCR or model inference on the same servers would be a separate workload and capacity decision.

## 6. Delivery order and migration

| Phase | Build | Exit check |
|---|---|---|
| 1 | Go API skeleton, local MySQL, read-only queries, React API mapping, metrics | Local and staging requests work. Compare baseline latency and memory with Java on equivalent infrastructure. |
| 2 | Password login, Google callback and exchange, role enforcement, account status | Existing hashes and Google-linked accounts work. Test permission denial, token changes, and cross-replica sign-in. |
| 3 | Submission sessions, private transfers, validation worker, accepted receipts | Test retries, replacement, expired URLs, malformed files, and authorization. Recorded submissions match accepted objects. |
| 4 | Teacher grid, report views, admin lists and stats | Compare marks and search results with the Java application using a sanitized fixture database. Measure query counts and latency. |
| 5 | Admin imports, ZIP worker, Gmail and job status | Validate permissions and duplicate handling. Test using a controlled recipient list and a staging bucket. |
| 6 | Capacity, failure recovery, and production cutover | Pass the agreed targets below, verify a restore, and rehearse rollback. |

Start with the existing **Flyway V1–V12 schema** in a sanitized staging copy. Keep one owner for schema migrations and apply new tables or columns additively. Preserve B2 object keys and database IDs. Store any new file-reference format alongside legacy references until both versions can read the data. Compare counts and sample file access, marks, and accounts before cutover.

Use one active writer for shared production workflows during the switch. Keep the Java deployment available for rollback. Rollback is safe only while Java can interpret data written by Go, including new submissions. Before cutover, agree on the handling of queued jobs, pending uploads, and any format introduced by Go. Pause destructive migrations until after the rollback window.

## 7. Capacity plan for 1,400 users

**Production-shaped staging baseline:** two Go API replicas with **4 dedicated vCPUs and 8 GB RAM each**, one **2 vCPU / 4 GB worker**, and managed MySQL at **2–4 vCPUs, 4–8 GB RAM**, with standby if the uptime requirement warrants it. Use **150–250 GB** private object storage as an initial allowance. These are test sizes, not measured minimums. A 12-week term at 1,400 students and 5 MB each uses **84 GB of new files** before revisions or backups. Size multi-term retention separately.

| Scenario | Target load | Proposed launch check |
|---|---|---|
| Mixed browsing | 1,400 active sessions. At one API request per user every 10 s, about 140 requests/s. | Run realistic student and teacher actions. Core reads p95 ≤ 1 s and unexpected API failures under 1%. |
| Sign-in burst | 1,400 unique test accounts starting over 60 s, then a separate 10 s spike | Aim for password login p95 ≤ 2 s during the 60 s burst. Set a separate pass threshold for the 10 s spike. Record pool, password CPU, throttling, and failures. |
| Deadline uploads | 1,400 uploads around the same deadline using realistic file sizes | At 5 MB each, 7 GB total. Every reported success must have a persisted receipt and accessible files. Track validation backlog and time to acceptance separately from transfer. |
| Competition and failure | Repeat browsing during a ZIP export and during removal of one API replica | Verify the agreed error budget, no duplicate or lost accepted submissions, and successful sign-ins across replicas. |
| Soak and recovery | At least one sustained run and a backup restore rehearsal | Track memory, queue age, pool waits, and consistency. Set a recovery time and acceptable data-loss window with the department. |

Keep the existing k6 scripts as a starting point. Use both scenarios with virtual users and arrival-rate scenarios for fixed bursts. Count dropped iterations alongside errors. Store staging seeds and per-route percentiles, and confirm the load generator has headroom. Buy larger instances only when the test identifies the limiting resource.

## References and decisions to confirm

- AuthPortal repository at commit `27e017e`. Existing sources include `frontend/src/config/api.js`, the Java controllers, `authportal/src/main/resources/db/migration/`, and `load-testing/tests/`. This document is a proposed architecture, with workload targets and permissions marked as planning decisions.
- [Go database connection management](https://go.dev/doc/database/manage-connections)
- [Aiven TLS certificates](https://aiven.io/docs/platform/concepts/tls-ssl-certificates)
- [Backblaze B2 S3-compatible API](https://help.backblaze.com/hc/en-us/articles/360047815993-Does-the-B2-S3-Compatible-API-support-Pre-Signed-URLs)
- [Presigned URL behavior](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html)
- [Redis atomic GETDEL](https://redis.io/docs/latest/commands/getdel/)
- [k6 arrival-rate tests](https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/constant-arrival-rate/) and [dropped iterations](https://grafana.com/docs/k6/latest/using-k6/scenarios/concepts/dropped-iterations/)

Confirm teacher permissions and cohort boundaries, student deletion and retention rules, actual file-size distribution, and acceptable latency during the peak. Begin with **Phase 1 and a sanitized copy of the existing MySQL schema**.