# RGUKT Lab Portal (AuthPortal) — System Architecture

> **Architecture Reference:** Spring Boot 4.0.8 (Java 21) REST API · React 19 + Vite 6 SPA · MySQL 8.4 (Flyway V1–V20) · Backblaze B2 / Local Streaming Storage · Sandboxed GCC & OpenJDK Runner

---

## 1. High-Level System Architecture

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│                        Browser — React 19 + Vite 6 SPA                       │
│  Code-split Routes (Student / Teacher / Admin) · Monaco IDE · PDF.js · KaTeX │
└──────────────────────────────────────┬───────────────────────────────────────┘
                                       │ HTTPS / REST (JWT Bearer Auth)
                                       ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│                   Spring Boot 4.0.8 Application (Java 21)                    │
│                                                                              │
│  ┌────────────────────────────────────────────────────────────────────────┐  │
│  │ Security Layer (Spring Security + JJWT 0.12.6)                         │  │
│  │ • JwtAuthenticationFilter -> Cache-first UserCacheService lookup       │  │
│  │ • LoginRateLimiter (per-email/IP lockout)                              │  │
│  │ • EmailRoleResolver (multi-campus RGUKT domain & teacher allowlist)    │  │
│  │ • Google OAuth2 / OIDC + Single-Use Exchange Code (OAuth2ExchangeCode) │  │
│  └────────────────────────────────────────────────────────────────────────┘  │
│                                                                              │
│  ┌──────────────────────┐  ┌──────────────────────┐  ┌────────────────────┐  │
│  │ Academic Lab Workflow│  │ Evaluation & Email   │  │ Developer Tools    │  │
│  │ • Admin / Roster     │  │ • Eval Ingestion     │  │ • CompilerService  │  │
│  │ • Offerings & Faculty│  │   (Sem 1 & Sem 2)    │  │   (GCC / OpenJDK)  │  │
│  │ • 12 Default Weeks + │  │ • Teacher Grid &     │  │ • CodingAnalytics  │  │
│  │   Publish Visibility │  │   Feedback           │  │   (Toggleable /    │  │
│  │ • Student Handins &  │  │ • Bulk Email / ZIP   │  │    Default Paused) │  │
│  │   Magic-Byte Guard   │  │   via Gmail REST API │  │ • Career Compass   │  │
│  └──────────┬───────────┘  └──────────┬───────────┘  └─────────┬──────────┘  │
│             │                         │                        │             │
│             ▼                         ▼                        ▼             │
│  ┌──────────────────────┐  ┌──────────────────────┐  ┌────────────────────┐  │
│  │ Data Access Layer    │  │ StorageService       │  │ Isolated Runtime   │  │
│  │ • Spring Data JPA    │  │ • LocalStorageService│  │ • Temp Sandboxes   │  │
│  │ • NamedParameterJdbc │  │ • BackblazeB2Storage │  │ • Private Analytics│  │
│  │ • HikariCP Pool      │  │   (AWS SDK v2 S3)    │  │   Store (JSONL)    │  │
│  └──────────┬───────────┘  └──────────┬───────────┘  └────────────────────┘  │
└─────────────┼─────────────────────────┼──────────────────────────────────────┘
              ▼                         ▼
┌──────────────────────────┐  ┌──────────────────────────┐  ┌──────────────────┐
│ MySQL 8.4 (Aiven Cloud)  │  │ Backblaze B2 Private S3  │  │ External APIs    │
│ • Flyway V1–V20          │  │ (or Local storage/)      │  │ • Google OAuth2  │
│ • Users, Roster, Labs,   │  │ • Submission files       │  │ • Gmail REST API │
│   Weeks, Handins, Evals, │  │ • Week materials         │  │   (HTTPS 443) /  │
│   Email Batches, Clicks  │  │ • Workbooks              │  │   Gmail SMTP     │
└──────────────────────────┘  └──────────────────────────┘  └──────────────────┘
```

---

## 2. Layered Backend Design (`authportal/`)

### 2.1 Controllers (`com.selva.authportal.controller`)
Each controller is strictly thin, delegating business logic to services and enforcing method-level security (`@PreAuthorize`):

| Controller | Base Path | Responsibility |
| :--- | :--- | :--- |
| `AuthController` | `/api/auth` | Registration, login, OAuth2 exchange-code swap, `/me`, logout |
| `ProfileController` | `/api/profile` | Current user profile inspection, name updates, password changes |
| `AcademicAdminController` | `/api/admin/academics` | Branch/session/semester overviews, Excel student roster import, lab course/offering/faculty creation & assignment |
| `AcademicWorkController` | `/api/academics` | Teacher lab workspace, week CRUD (`Week 1..12+`), publish/unpublish, resource uploads/downloads, student workspaces, multi-file submissions, review/grading, ZIP streaming |
| `AcademicEmailVerificationController` | `/api/academics/student/email-verification` | Institutional OTP challenge verification for password-registered students accessing Google-verified academic labs |
| `StudentRosterController` | `/api/admin/students` | Admin student directory search/filter, creation, and version-checked updates |
| `SubmissionController` | `/api/submissions` | Legacy week/section C + PDF submissions, student history/deletion, teacher filtering, hierarchical ZIP streaming |
| `TeacherSubmissionController` | `/api/teacher` | Teacher workspace metadata & submission page views |
| `TeacherEvaluationController` | `/api/teacher/evaluations` | Evaluation JSON/ZIP ingestion, semester-aware grid, student reports/PDF rendering, scores, and manual feedback |
| `EmailReportController` | `/api/email` | Gmail OAuth connection, single/batch/ZIP email report dispatch, retry queues, and automation configuration |
| `CareerCompassController` | `/api/career-compass` | Click tracking and admin analytics with total/unique filtering |
| `CompilerController` | `/api/compiler` | Sandboxed C (GCC) and Java (OpenJDK) multi-file compilation & execution |
| `CodingAnalyticsController` | `/api/coding-analytics/sessions` | IDE telemetry ingestion & pause status probe |
| `AdminCodingAnalyticsController` | `/api/admin/coding-analytics` | Admin enable/disable toggle, session overview, snapshot diff viewer, JSON/JSONL audit exports |
| `AdminController` | `/api/admin` | Portal KPIs, user provisioning/role/status toggles, submission & feedback oversight |
| `HealthController` & `TestController` | `/health`, `/api/test` | Service liveness probe and role verification endpoints |

### 2.2 Security & Connection-Pool Performance Architecture
The backend runs with a bounded HikariCP pool (default `5` in production config for constrained free tiers; `15` in the `performance` diagnostic profile) against remote Aiven MySQL 8.4. Key optimizations prevent connection exhaustion:

1. **Transaction-Free JWT Authentication (`JwtAuthenticationFilter` + `CustomUserDetailsService` + `UserCacheService`)**:
   - `UserCacheService` stores `CustomUserDetails` in memory (2-minute TTL) and evicts entries immediately on role, status, password, or profile updates.
   - `CustomUserDetailsService.loadUserByUsername` checks the normalized cache **outside** any Spring `@Transactional` boundary, avoiding HikariCP connection checkout and `setReadOnly` round-trips on cache hits.
   - Only on a cache miss does it delegate to `UserDatabaseLookupService` (a separate Spring proxy bean with `@Transactional(readOnly = true)`).
2. **Short Lookup Transactions on Login (`AuthService`)**:
   - User lookup executes in an isolated read-only database transaction and returns the connection to HikariCP **before** CPU-heavy BCrypt password matching and JWT signing execute.
3. **Memory-Only Profile Path (`ProfileService` + `ProfileDatabaseLookupService`)**:
   - `GET /api/profile` maps fields from the authenticated `User` principal in memory without opening a DB connection; only mutations (`PATCH /api/profile`, `POST /api/profile/change-password`) or missing-principal fallbacks open a transaction.
4. **Zero-JWT in URL Google OAuth2 / OIDC (`OAuth2AuthenticationSuccessHandler` + `OAuth2ExchangeCodeStore`)**:
   - After Google verifies the identity and `EmailRoleResolver` resolves `STUDENT` / `TEACHER` / `ADMIN` privileges, the server stores a 60-second single-use exchange code in `OAuth2ExchangeCodeStore` and redirects to `/oauth2/callback?code=...`.
   - The SPA trades the code via `POST /api/auth/oauth2/exchange` to obtain the JWT over JSON, avoiding token leakage in browser history or server logs.

---

## 3. Domain Workflows

### 3.1 Academic Lab Lifecycle & Student Visibility
```text
[Admin] Assigns course + section + teacher(s)
   └─► AcademicAdminService auto-seeds Weeks 1..12 (Draft, published_ms = NULL)
         └─► [Teacher] /teacher/labs -> /teacher/labs/:labId -> /teacher/labs/:labId/weeks/:weekId
                ├─► + Create Week adds sequential Draft weeks (Week 13+)
                ├─► Edits Title + Uploads Lab Material (.pdf, .doc, .docx, .ppt, .pptx, code, .zip)
                ├─► Publish -> validates non-blank title + >=1 resource + enrolled section
                │              sets published_ms and populates academic_work_audience
                ├─► Unpublish -> sets published_ms = NULL (hides from students, preserves handins)
                └─► Delete -> permitted only when 0 student submissions exist
                       │
                       ▼ (only rows where published_ms IS NOT NULL)
         [Student] /student/labs -> /student/labs/:labId -> /student/labs/:labId/weeks/:weekId
                ├─► Multi-file code + PDF upload with revision tracking (academic_handins)
                └─► Draft / Unpublished weeks return 404 across lists, resources & downloads
```

### 3.2 Pluggable Streaming File Storage (`StorageService`)
- **`local` (`LocalStorageService`)**: Stores submission files, week manuals/materials, and workbooks under `STORAGE_PATH` (`storage/`).
- **`backblaze` (`BackblazeB2StorageService`)**: Connects to Backblaze B2 via AWS SDK v2 S3 API (`software.amazon.awssdk:s3`). Uploads and downloads stream through `InputStream` / `ResponseInputStream` without writing intermediate temp files to Render's ephemeral disk.
- **ZIP Streaming**: Both legacy submission ZIPs (`ZipArchiveService`) and academic week ZIPs stream directly into `ZipOutputStream` with `spring.mvc.async.request-timeout=-1`.
- **Upload Security**: Submissions and academic resources undergo magic-byte inspection blocking Windows PE (`MZ`) and ELF (`\x7FELF`) executables and validating `%PDF-` / `PK` headers.

### 3.3 Email Report Distribution & Automation
- Supports parsing evaluation JSONs and bulk evaluation ZIP archives (`EmailBatchService`, `ZipReportEmailService`, `ReportEmailService`, `EmailReportHtmlTransformer`).
- Connects to a teacher/admin Gmail account via OAuth2 authorization code exchange (`GET /api/email/oauth/connect-url`, `POST /api/email/oauth/exchange-code`) and dispatches reports over **Gmail REST API (HTTPS port 443)** when `GMAIL_REFRESH_TOKEN` or DB automation config is present, with SMTP fallback (`smtp.gmail.com:587`).
- Persists batch state and per-recipient delivery/retry status in `email_batches`, `email_batch_recipients`, and `email_automation_configs`.

### 3.4 Online Compiler Sandbox & Toggleable Coding Analytics
- **`CompilerService`**:
  - Supports multi-file workspaces in **C (GCC)** and **Java (OpenJDK)**.
  - Enforces path traversal rules (`^[A-Za-z0-9._/-]+$`, allowed extensions `.c`, `.h`, `.java`, `.txt`, `.md`), `256 KB` max total source, `64 KB` max STDIN/output, concurrency semaphore limits, and strict compile/run timeouts (`3s` C / `5s` Java).
- **`CodingAnalyticsService`**:
  - Stores behavioral event timelines (`.jsonl`) and code snapshots privately outside web roots under `app.coding-analytics.base-path`.
  - **Paused/Disabled by Default**: State is persisted in `settings.json` (default `false` unless toggled by an `ADMIN` via `PUT /api/admin/coding-analytics/status`). When disabled, both the IDE (`CodingTracker` / `OnlineCompilerPage`) and ingestion APIs bypass session creation, event buffering, and code snapshot capture.

---

## 4. Database Schema & Migrations (Flyway `V1`–`V20`)

Managed automatically on startup via `classpath:db/migration`:

| Migration | Primary Tables / Changes |
| :--- | :--- |
| **V1** | `users` (institutional accounts, role, auth provider, `google_id`, `enabled`) |
| **V2** | `submissions`, `submission_files` (legacy week/section C + PDF uploads) |
| **V3–V4, V7, V19** | `student_evaluations`, `teacher_feedback` (rubric scores, provider/model tracking, semester 1/2 support) |
| **V5–V6, V9, V13** | Extensions to `submissions` / `submission_files` (`drive_file_id`, `storage_key`, `branch`, `training_consent`) |
| **V8** | Adds `branch`, `year`, `section` fields to `users` |
| **V10–V12** | `email_batches`, `email_batch_recipients`, `email_automation_configs` (Gmail message IDs & OAuth refresh token) |
| **V14** | `career_compass_clicks` (audit timestamps & user click tracking) |
| **V15** | `student_roster` (authoritative institutional student directory) |
| **V16–V18** | `academic_sections`, `academic_enrollments`, `academic_lab_courses`, `academic_labs`, `academic_lab_faculty`, `academic_faculty`, `academic_lab_allocations`, `academic_work`, `academic_work_audience`, `academic_handins`, `academic_handin_files`, `academic_email_challenges` |
| **V20** | `academic_work_resources` (uploaded teacher week materials with CASCADE/SET NULL constraints) |

---

## 5. Frontend SPA Architecture (`frontend/`)

- **Router & Guards (`App.jsx`)**: Uses `React.lazy()` + `Suspense` route-level code splitting wrapped in `ProtectedRoute` checking JWT validity and `allowedRoles`:
  - Public: `/login`, `/register`, `/oauth2/callback`, `/oauth/gmail-callback`
  - Shared Authenticated: `/profile`, `/compiler`
  - Student: `/student/labs`, `/student/labs/:labId`, `/student/labs/:labId/weeks/:weekId`, `/cse-career-compass`
  - Teacher: `/teacher`, `/teacher/labs`, `/teacher/labs/:labId`, `/teacher/labs/:labId/weeks/:weekId`, `/teacher/feedback`, `/email-reports`, `/email-tests`
  - Admin: `/admin`, `/admin/students`, `/admin/academics`, `/admin/coding-analytics`, `/cse-career-compass/analytics` (plus shared access to `/teacher*`, `/email-reports`, `/email-tests`, `/cse-career-compass`)
- **IDE & Visualization Libraries**: `@monaco-editor/react` (100dvh IDE workspace with explorer, multi-tabs, split editor, terminal/STDIN), `pdfjs-dist` (client-side PDF preview), and `katex` (evaluation feedback rendering).

---

## 6. Deployment & Observability Topology

- **Production Profile (`application.properties`)**: Exposes only `/health` (and Actuator `health` without details) to minimize attack surface; tunes MySQL Connector/J statement/metadata caching and `AuthPortalHikariPool` for remote Aiven MySQL.
- **Performance Diagnostic Profile (`application-performance.properties`)**: Activated strictly for local benchmarking (`--spring.profiles.active=performance`) with Prometheus/Actuator metrics (`/actuator/prometheus`, HikariCP metrics, Hibernate stats) and `load-testing/` Grafana k6 scripts.
- **Container & PaaS (`authportal/Dockerfile`, `render.yaml`)**: Multi-stage build running Eclipse Temurin JRE with bounded SerialGC/heap/stack flags (`-XX:+UseSerialGC -Xms128m -Xmx256m`) suitable for 512 MB containers.
