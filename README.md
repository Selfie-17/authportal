# RGUKT Lab Portal (AuthPortal)

A full-stack institutional authentication, academic lab management, submission evaluation, online compiler, and report distribution platform built with **Java 21**, **Spring Boot 4.0.8**, **Spring Security**, **Google OAuth 2.0 / OIDC**, **JWT**, **MySQL 8.4**, **Flyway**, and **React 19 + Vite 6**.

> For a deep dive into system internals, data flows, connection-pool design, and component responsibilities, see **[ARCHITECTURE.md](./ARCHITECTURE.md)**.

---

## Table of Contents

1. [Features & Modules](#features--modules)
2. [Frontend Pages & Routes](#frontend-pages--routes)
3. [Project Structure](#project-structure)
4. [Tech Stack](#tech-stack)
5. [Database Schema & Flyway Migrations](#database-schema--flyway-migrations)
6. [Environment Variables](#environment-variables)
7. [Running Locally](#running-locally)
8. [Automated Tests & Load Testing](#automated-tests--load-testing)
9. [Complete REST API Reference](#complete-rest-api-reference)
10. [Deployment](#deployment)

---

## Features & Modules

### 1. Institutional Authentication, RBAC & Profile
- **Dual Sign-In**: Email/password login (BCrypt + rate limiting via `LoginRateLimiter`; administrators create the accounts, there is no public registration) alongside Google OAuth 2.0 / OpenID Connect.
- **Multi-Campus Institutional Role Resolution**: Roles (`STUDENT`, `TEACHER`, `ADMIN`) are assigned server-side using institutional domains (`@rguktn.ac.in`, `@rguktrkv.ac.in`, `@rguktong.ac.in`, `@rguktsklm.ac.in`, `@rgukt.in`), student roll regex (`^[A-Za-z]\d{6}@...`), `TEACHER_ALLOWED_EMAILS`, and `GOOGLE_ADMIN_EMAILS`.
- **Zero-JWT in URL OAuth Callback**: Uses a 60-second single-use exchange code (`/oauth2/callback?code=...` $\rightarrow$ `POST /api/auth/oauth2/exchange`).
- **Profile Management**: View user metadata and branch/year/section details, update display name, and change local passwords.
- **Student Email Verification OTP**: Allows password-registered students to verify ownership of their institutional email before accessing assigned labs.

### 2. Academic Labs & Weekly Lab Management (3-Level Workspaces)
- **Admin Academics (`/admin/academics`)**:
  - Browse active branches, sessions, and semesters.
  - Bulk-import institutional student rosters via Excel (`.xlsx`) with server-side validation, preview, and transaction-safe confirmation.
  - Create lab courses, allocate offerings per section, and assign one or more faculty members.
- **Teacher Lab Management (`/teacher/labs` $\rightarrow$ `/teacher/labs/:labId` $\rightarrow$ `/teacher/labs/:labId/weeks/:weekId`)**:
  - **12 Default Draft Weeks**: Assigning a lab automatically seeds **Week 1 – Week 12** in `Draft` status without duplicates.
  - **Additional Weeks**: A lab holds at most 12 weeks; a deleted week can be created again with `+ Create Week`.
  - **Minimal Week Editor**: Focused `Title -> Upload Lab Material -> Publish` workflow supporting `.pdf`, `.doc`, `.docx`, `.ppt`, `.pptx`, `.xls`, `.xlsx`, source code, and `.zip` materials.
  - **Strict Publication Control**: `Draft` and `Unpublished` weeks are hidden from students across all backend queries and direct download URLs (`404`); unpublishing preserves existing student submissions; deletion is blocked once student submissions exist.
- **Student Assigned Labs (`/student/labs` $\rightarrow$ `/student/labs/:labId` $\rightarrow$ `/student/labs/:labId/weeks/:weekId`)**:
  - Dedicated pages for assigned courses, course weekly checklist, assignment instructions, reference materials download, and multi-file code + PDF submissions with revision history and teacher feedback.

### 3. Legacy Submission Engine, Evaluations & Feedback
- **Student Submissions (`/api/submissions`)**: Direct week/section multi-file `.c` + `.pdf` uploads with optional training consent, revision tracking, magic-byte executable blocking (`MZ` / `\x7FELF`), owner-only deletion, and file downloads.
- **Teacher Oversight (`/teacher`, `/teacher/feedback`)**: Teachers see only the students of the classes assigned to them now, read again every minute. Administrators see all labs and students. Dynamic cohort filtering (branch, year, section, semester 1/2), hierarchical ZIP batch downloads, evaluation JSON/ZIP ingestion, rubric evaluation grid, score editing, manual teacher comments, and PDF report viewing.

### 4. Reports by Mail (`/email-reports`, `/email-tests`)
- **Send reports** (`/email-reports`): teachers pick one of their assigned classes, administrators pick year, branch, class and subject; both then pick an evaluated week. Each student gets their own student report, in the mail and as a file. Only the newest report of the newest submission is sent, never one that a teacher rejected. The mail says whether a teacher has confirmed the marks.
- Older reports, ZIP files and the mail settings are on `/email-reports/more`:
- Connect faculty/admin Gmail via OAuth2 (`GMAIL_REFRESH_TOKEN` / Gmail REST API over HTTPS 443, with SMTP fallback).
- Parse evaluation JSONs or bulk `.zip` report archives, preview recipients, dispatch individual or batched emails, inspect delivery statistics/history, retry failed recipients, and configure automation.

### 5. Sandboxed Online Compiler & Toggleable Coding Analytics
- **Full-Page Online IDE (`/compiler`)**: Monaco Editor IDE supporting multi-file **C (GCC)** and **Java (OpenJDK)** projects, split editor, file explorer CRUD, STDIN, terminal/problems/output panels, and execution resource limits (`256 KB` source, `3s`/`5s` timeouts).
- **Admin Coding Behaviour Analytics (`/admin/coding-analytics`)**: Captures session timelines, compile/run diagnostics, and code evolution snapshots with diff playback. **Paused/Disabled by default** and controlled cleanly by an Admin **Enable / Disable Tracking** button persisted server-side.

### 6. Admin Console, Student Roster & CSE Career Compass
- **Admin Console (`/admin`)**: Portal KPIs, user provisioning, role/status management (protecting self & final admin), and global submission/feedback moderation.
- **Student Roster (`/admin/students`)**: Search, filter, create, and update canonical student records.
- **CSE Career Compass (`/cse-career-compass`, `/cse-career-compass/analytics`)**: Career hub launcher for students/admins with click tracking and admin click analytics (total vs unique student clicks).

---

## Frontend Pages & Routes

| Route | Allowed Roles | Page Component | Purpose |
| :--- | :--- | :--- | :--- |
| `/login` (`/register` redirects here) | Public | `LoginPage` | Institutional email/password & Google OAuth entry |
| `/oauth2/callback` | Public | `OAuthCallbackPage` | Exchanges 60s OAuth code for JWT |
| `/oauth/gmail-callback` | Public | `GmailOAuthCallbackPage` | Exchanges Gmail OAuth code for report mailing |
| `/profile` | Authenticated | `ProfilePage` | Account details, name update & password change |
| `/compiler` | Student, Teacher, Admin | `OnlineCompilerPage` | Full-viewport C & Java Monaco IDE + runner |
| `/student/labs` | Student | `StudentAcademicsPage` | Assigned lab courses dashboard |
| `/student/labs/:labId` | Student | `StudentAcademicsPage` | Weekly assignments list for a lab |
| `/student/labs/:labId/weeks/:weekId` | Student | `StudentAcademicsPage` | Assignment instructions, materials & multi-file upload |
| `/cse-career-compass` | Student, Admin | `CseCareerCompassPage` | Career Compass launcher & click tracker |
| `/cse-career-compass/analytics` | Admin | `CseCareerCompassAnalyticsPage` | Unique & total click analytics |
| `/teacher` | Teacher, Admin | `TeacherSubmissionsPage` | Submission review, ZIP download & evaluation grid |
| `/teacher/feedback` | Teacher, Admin | `TeacherFeedbackPage` | Student rubric feedback & uploaded PDF inspection |
| `/teacher/labs` | Teacher | `FacultyAcademicsPage` | Assigned lab courses list |
| `/teacher/labs/:labId` | Teacher | `FacultyAcademicsPage` | Compact weekly workspace (`Week 1..12+`, `+ Create Week`) |
| `/teacher/labs/:labId/weeks/:weekId` | Teacher | `FacultyAcademicsPage` | Minimal week editor (`Title`, `Material`, `Publish`) |
| `/email-reports` | Teacher, Admin | `SendReportsPage` | Student reports of one class and week by mail, and the sent mails |
| `/email-reports/more` | Teacher, Admin | `EmailReportsPage` | Older reports, ZIP files & mail settings |
| `/email-tests` | Teacher, Admin | `EmailTestsPage` | Gmail connection & test dispatch |
| `/admin` | Admin | `AdminDashboardPage` | Portal KPIs, user/submission/evaluation administration |
| `/admin/students` | Admin | `StudentRosterPage` | Student roster directory management |
| `/admin/academics` | Admin | `AdminAcademicsPage` | Branch/session/semester courses, imports & faculty assignment |
| `/admin/coding-analytics` | Admin | `AdminCodingAnalyticsPage` | Coding tracking Enable/Disable toggle & snapshot diffs |

---

## Project Structure

```text
authportal/
├── ARCHITECTURE.md                  # System architecture, security & data flow reference
├── RGUKTLABP0RTAL_DESIGN_SYSTEM.md  # Extracted frontend UI design tokens & patterns
├── README.md                        # Project overview, setup & REST API reference
├── docker-compose.yml               # Local MySQL 8 development container
├── render.yaml                      # Render Blueprint specification
├── authportal/                      # Spring Boot 4.0.8 / Java 21 Backend
│   ├── Dockerfile                   # Multi-stage container build
│   ├── pom.xml                      # Maven dependencies (Spring Boot 4.0.8, JJWT, Flyway, AWS S3)
│   └── src/
│       ├── main/java/com/selva/authportal/
│       │   ├── controller/          # 16 REST controllers (/api/auth, /api/academics, /api/admin, etc.)
│       │   ├── service/             # Domain services, storage backends, compiler & analytics
│       │   ├── security/            # JWT filter, cache-first UserCacheService, OAuth2 handlers
│       │   ├── model/ & repository/ # JPA entities & Spring Data repositories
│       │   ├── dto/ & exception/    # Validation DTOs & GlobalExceptionHandler
│       │   └── config/              # Security, CORS, Web & password encoder config
│       └── main/resources/
│           ├── application.properties
│           ├── application-performance.properties
│           └── db/migration/        # Flyway SQL scripts (V1 through V20)
├── frontend/                        # React 19 + Vite 6 SPA
│   ├── package.json
│   └── src/
│       ├── App.jsx                  # Lazy-loaded routes & role-based guards
│       ├── components/              # Navbar, Sidebar, academic UI primitives, PDF/HTML viewers
│       ├── pages/                   # 19 role-specific & shared pages
│       ├── services/                # REST API clients
│       └── styles/                  # Portal, Auth, Academics, Compiler & Roster CSS
└── load-testing/                    # Grafana k6 scripts & HikariCP/Prometheus monitoring
```

---

## Tech Stack

- **Backend**: Java 21, Spring Boot 4.0.8, Spring Security, Spring OAuth2 Client, JJWT 0.12.6, Spring Data JPA / Hibernate, `NamedParameterJdbcTemplate`, Spring Mail + Jsoup 1.18.3, Actuator + Micrometer Prometheus.
- **Database & Storage**: MySQL 8.4 (Aiven Cloud or local Docker), Flyway (`flyway-core`, `flyway-mysql`), Local Filesystem or Backblaze B2 S3 (`software.amazon.awssdk:s3` 2.29.50).
- **Frontend**: React 19, React Router DOM 7.1, Vite 6, `@monaco-editor/react` 4.7, `pdfjs-dist` 6.3, `katex` 0.18.7, Vanilla CSS.

---

## Database Schema & Flyway Migrations

Schema versioning lives in `authportal/src/main/resources/db/migration/`:

- **`V1`–`V2`**: `users`, `submissions`, `submission_files`
- **`V3`–`V4`, `V7`, `V19`**: `student_evaluations`, `teacher_feedback` (rubric scores, AI provider/model columns, Semester 1/2 support)
- **`V5`–`V6`, `V9`, `V13`**: `drive_file_id`, `storage_key`, `branch`, `training_consent` on submission tables
- **`V8`**: `branch`, `year`, `section` columns on `users`
- **`V10`–`V12`**: `email_batches`, `email_batch_recipients`, `email_automation_configs` (Gmail message ID & OAuth refresh token)
- **`V14`**: `career_compass_clicks`
- **`V15`**: `student_roster`
- **`V16`–`V18`**: `academic_sections`, `academic_enrollments`, `academic_lab_courses`, `academic_labs`, `academic_lab_faculty`, `academic_faculty`, `academic_lab_allocations`, `academic_work`, `academic_work_audience`, `academic_handins`, `academic_handin_files`, `academic_email_challenges`
- **`V20`**: `academic_work_resources`
- **`V24`, `V31`, `V34`, `V36`–`V41`**: AI evaluation jobs, students, reviews, reports and times. `V40` adds evaluator V3 ([docs/EVALUATOR_V3.md](docs/EVALUATOR_V3.md)), `V41` the context graph of evaluator v0 ([docs/EVALUATOR_V0.md](docs/EVALUATOR_V0.md))

---

## Environment Variables

Configure these in `.env` at the project root (or in `authportal/.env`) / your cloud environment:

| Variable | Required | Default / Example | Description |
| :--- | :---: | :--- | :--- |
| `PORT` | No | `8080` | Backend HTTP port |
| `DATABASE_URL` | Yes | `jdbc:mysql://localhost:3306/authportal?...` | MySQL JDBC URL |
| `DATABASE_USERNAME` | Yes | `root` | MySQL username |
| `DATABASE_PASSWORD` | Yes | *(empty)* | MySQL password |
| `JWT_SECRET` | **Yes** | *(256+ bit secret)* | HMAC-SHA256 signing key |
| `JWT_EXPIRATION` | No | `86400000` (24h) | JWT TTL in ms |
| `GOOGLE_CLIENT_ID` | Yes | `...apps.googleusercontent.com` | Google OAuth2 client ID |
| `GOOGLE_CLIENT_SECRET` | Yes | `GOCSPX-...` | Google OAuth2 client secret |
| `FRONTEND_URL` | No | `http://localhost:5173` | Allowed CORS origin & OAuth redirect target |
| `INSTITUTIONAL_DOMAINS` | No | `rguktn.ac.in,rguktrkv.ac.in,rguktong.ac.in,rguktsklm.ac.in,rgukt.in` | Approved institutional email domains |
| `TEACHER_ALLOWED_EMAILS` | No | *(comma-separated)* | Accounts that may become teachers, besides the faculty list |
| `GOOGLE_ADMIN_EMAILS` | No | *(comma-separated)* | Google accounts granted `ADMIN` role |
| `STORAGE_TYPE` | No | `local` | `local` or `backblaze` |
| `STORAGE_PATH` | No | `storage` | Local root path when `STORAGE_TYPE=local` |
| `CODING_ANALYTICS_PATH` | No | `coding-analytics` | Folder for coding activity records |
| `COMPILER_SANDBOX` | No | `auto` | `required` (recommended in production), `auto` or `off` |
| `EVALUATION_DEFAULT_VERSION` | No | `v0` | The evaluator that runs when nobody chose: `v0`, `legacy`, `V1`, `V2` or `V3` |
| `KNOWLEDGE_DB_URL`, `KNOWLEDGE_DB_USERNAME`, `KNOWLEDGE_DB_PASSWORD`, `EMBEDDING_MODEL` | No | *(empty)* | Semantic search of evaluator v0 (PostgreSQL with pgvector, `deploy/knowledge-db`). Off without them |
| `GEMINI_API_KEY`, `GEMINI_BILLING_CONFIRMED`, `GEMINI_OCR_MODEL` | No | *(empty)*, `false`, `gemini-3.5-flash-lite` | Evaluator V3. Student records are sent only after billing is confirmed |
| `FLYWAY_BASELINE_ON_MIGRATE` | No | `false` | Set to `true` once, after a backup, only to adopt a database without migration history |
| `B2_ENDPOINT`, `B2_BUCKET_NAME`, `B2_KEY_ID`, `B2_APPLICATION_KEY`, `B2_REGION` | When `backblaze` | `https://s3.us-east-005.backblazeb2.com` | Backblaze B2 S3-compatible credentials |
| `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_SENDER_NAME`, `MAIL_SENDER_EMAIL` | For email | `smtp.gmail.com` / `587` | SMTP fallback mail configuration |
| `RESTART_EMAIL_ENABLED` | No | `false` | `true` = every active administrator gets an email when the portal has started again, at most one in 10 minutes |
| `GMAIL_REFRESH_TOKEN` | Recommended | *(secret)* | Gmail REST API refresh token (HTTPS 443) |
| `app.coding-analytics.enabled` | No | `false` | Initial default for code tracking/snapshots (`false` = paused) |
| `DB_POOL_MAX_SIZE`, `DB_POOL_MIN_IDLE` | No | `5` / `2` | HikariCP pool bounds |
| `VITE_API_BASE_URL` | No | `http://localhost:8080` | Backend base URL used by Vite frontend |

---

## Running Locally

### 1. Start MySQL (Docker Compose)
```bash
docker compose up -d
```

### 2. Run Backend (`authportal/`)
```bash
cd authportal
./mvnw spring-boot:run
```
*(On Windows PowerShell: `.\mvnw.cmd spring-boot:run`)* — runs on `http://localhost:8080` and automatically applies Flyway migrations `V1`–`V20`.

### 3. Run Frontend (`frontend/`)
```bash
cd frontend
npm install
npm run dev
```
Runs on `http://localhost:5173`.

---

## Automated Tests & Load Testing

### Backend Maven Tests
```bash
cd authportal
./mvnw test
```
Or run a targeted suite:
```bash
./mvnw test -Dtest="AcademicLabAssignmentTest,AcademicWorkControllerTest,TeacherWeeklyLabManagementTest,CodingAnalyticsServiceTest"
```

### Frontend Tests

`npm test` in `frontend/` runs the regression tests; `npm run check` also makes the production build. Neither needs a server or a browser.

### Frontend Production Build
```bash
cd frontend
npm run build
```

### Grafana k6 Load Testing
See [load-testing/README.md](./load-testing/README.md) for local and Render progressive load-testing instructions (`BASE_URL` configurable).

---

## Complete REST API Reference

### Authentication & Profile (`/api/auth`, `/api/profile`)
| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/auth/login` | Public | Authenticate with email/password & return JWT |
| `POST` | `/api/auth/oauth2/exchange` | Public | Exchange 60s OAuth2 single-use code for JWT |
| `GET` | `/api/auth/me` | Authenticated | Get current authenticated user info |
| `POST` | `/api/auth/logout` | Authenticated | Stateless logout acknowledgement |
| `GET` | `/api/profile` | Authenticated | Fetch profile (in-memory mapped) |
| `PATCH` | `/api/profile` | Authenticated | Update display name |
| `POST` | `/api/profile/change-password` | Authenticated | Change local password |

### Academic Labs & Weekly Workflow (`/api/academics`, `/api/admin/academics`)
| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/academics/faculty/labs` | `TEACHER` | List labs assigned to current teacher |
| `GET` | `/api/academics/labs/{lab}` | `TEACHER`, `ADMIN` | Get lab metadata + weeks (auto-seeds 12 Draft weeks if empty) |
| `GET` | `/api/academics/faculty/labs/{lab}/weeks/{id}` | `TEACHER` | Get single week details, materials & submission count |
| `POST` | `/api/academics/faculty/labs/{lab}/weeks/next` | `TEACHER` | Create the next Draft week (at most 12 per lab) |
| `POST` | `/api/academics/faculty/labs/{lab}/weeks` | `TEACHER` | Create week (legacy full payload) |
| `PUT` | `/api/academics/faculty/labs/{lab}/weeks/{id}` | `TEACHER` | Update week (legacy full payload) |
| `PATCH` | `/api/academics/faculty/labs/{lab}/weeks/{id}` | `TEACHER` | Save Draft/Published week title |
| `PUT` | `/api/academics/faculty/labs/{lab}/weeks/{id}/publish` | `TEACHER` | Validate title + material, publish week & populate audience |
| `PUT` | `/api/academics/faculty/labs/{lab}/weeks/{id}/unpublish` | `TEACHER` | Unpublish week (hides from students, preserves submissions) |
| `DELETE` | `/api/academics/faculty/labs/{lab}/weeks/{id}` | `TEACHER` | Delete week (blocked if submissions exist) |
| `POST` | `/api/academics/faculty/weeks/{id}/copy/{lab}` | `TEACHER` | Copy week definition to another lab |
| `GET` | `/api/academics/weeks/{id}/tracker` | `TEACHER`, `ADMIN` | Fetch enrolled student handin tracker |
| `PUT` | `/api/academics/faculty/handins/{id}/review` | `TEACHER` | Save marks & feedback on a handin |
| `POST` | `/api/academics/faculty/weeks/{id}/resources` | `TEACHER` | Upload week lab materials (`.pdf`, `.doc(x)`, `.ppt(x)`, code, `.zip`) |
| `DELETE` | `/api/academics/faculty/resources/{resourceId}` | `TEACHER` | Remove a week material resource |
| `GET` | `/api/academics/student/labs` | `STUDENT` (verified) | List student's assigned labs & published progress |
| `GET` | `/api/academics/student/labs/{lab}/weeks` | `STUDENT` (verified) | List only `Published` weeks for a lab |
| `POST` | `/api/academics/student/weeks/{id}/submission` | `STUDENT` (verified) | Submit multi-file code + PDF solution for published week |
| `POST` | `/api/academics/student/email-verification` | `STUDENT` | Send OTP verification code to institutional email |
| `POST` | `/api/academics/student/email-verification/confirm` | `STUDENT` | Confirm OTP and upgrade JWT `verifiedEmail` claim |
| `GET` | `/api/academics/weeks/{id}/history` | `STUDENT`, `TEACHER`, `ADMIN` | Fetch handin revisions (published-enforced for students) |
| `GET` | `/api/academics/weeks/{id}/resources` | `STUDENT`, `TEACHER`, `ADMIN` | List week materials (published-enforced for students) |
| `GET` | `/api/academics/resources/{resourceId}/download` | `STUDENT`, `TEACHER`, `ADMIN` | Stream material download (published-enforced for students) |
| `GET` | `/api/academics/weeks/{id}/workbook` | `STUDENT`, `TEACHER`, `ADMIN` | Download reference Excel workbook |
| `GET` | `/api/academics/files/{id}` | `STUDENT`, `TEACHER`, `ADMIN` | Download submitted handin file |
| `GET` | `/api/academics/weeks/{id}/zip` | `TEACHER`, `ADMIN` | Stream all latest student submissions for a week as ZIP |
| `PATCH` | `/api/academics/lab-courses/{id}` | `TEACHER` (own subject), `ADMIN` | Change the name of a subject; the subject code stays |
| `GET` | `/api/academics/weeks/{id}/ai-drafts/page` | `TEACHER` (own lab), `ADMIN` | Faculty report, student report or OCR text of one AI result |
| `GET` | `/api/admin/academics/faculty` | `ADMIN` | List enabled teacher accounts |
| `GET` | `/api/admin/academics/branches` | `ADMIN` | List active branches with enrolled counts |
| `GET` | `/api/admin/academics/{session}/{semester}/{branch}` | `ADMIN` | Fetch branch overview, labs, courses & sections |
| `GET` | `/api/admin/academics/{session}/{semester}/{branch}/students` | `ADMIN` | List students in scope |
| `POST` | `/api/admin/academics/{session}/{semester}/{branch}/students` | `ADMIN` | Enroll/create single student in scope |
| `POST` | `/api/admin/academics/{session}/{semester}/{branch}/import` | `ADMIN` | Preview/apply branch Excel roster import |
| `POST` | `/api/admin/academics/student-import/{session}/{semester}` | `ADMIN` | Multi-branch Excel roster import |
| `POST` | `/api/admin/academics/{session}/{semester}/{branch}/labs` | `ADMIN` | Create a section lab |
| `POST` | `/api/admin/academics/{session}/{semester}/{branch}/lab-courses` | `ADMIN` | Create a branch lab course |
| `POST` | `/api/admin/academics/{session}/{semester}/{branch}/lab-assignments` | `ADMIN` | Assign course to sections & faculty (seeds 12 Draft weeks) |
| `PUT` | `/api/admin/academics/labs/{id}/faculty` | `ADMIN` | Update faculty assigned to a lab (seeds 12 Draft weeks if empty) |

### Legacy Submissions, Evaluations & Feedback (`/api/submissions`, `/api/teacher`)
| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/submissions/default-student-id` | `STUDENT`, `ADMIN` | Derive student ID from institutional email |
| `POST` | `/api/submissions` | `STUDENT`, `ADMIN` | Upload week/section `.c` + `.pdf` submission |
| `GET` | `/api/submissions/my`, `/api/submissions/my/{id}` | `STUDENT`, `ADMIN` | List or inspect own submissions |
| `DELETE` | `/api/submissions/{id}`, `/api/submissions/my/{id}` | Owner / `ADMIN` | Delete submission and stored files |
| `GET` | `/api/submissions/{submissionId}/files/{fileId}[/view]` | Authenticated | Stream or preview submission file |
| `GET` | `/api/submissions/teacher` | `TEACHER`, `ADMIN` | Filter submissions across cohorts |
| `GET` | `/api/submissions/teacher/download-zip` | `TEACHER`, `ADMIN` | Stream filtered submissions as ZIP |
| `GET` | `/api/teacher/submissions-page` | `TEACHER`, `ADMIN` | Fetch paginated teacher submissions + filter options |
| `POST` | `/api/teacher/evaluations/upload`, `/upload-json` | `ADMIN` | Ingest evaluation report file or JSON payload |
| `GET` | `/api/teacher/evaluations/grid` | `TEACHER`, `ADMIN` | Fetch multi-week, semester-scoped evaluation grid |
| `GET` | `/api/teacher/evaluations/report`, `/pdf` | `TEACHER`, `ADMIN` | Fetch evaluation report details or PDF |
| `POST` | `/api/teacher/evaluations/feedback` | `TEACHER`, `ADMIN` | Save teacher comments & review status |
| `PATCH` | `/api/teacher/evaluations/score` | `TEACHER`, `ADMIN` | Update evaluation score |
| `DELETE` | `/api/teacher/evaluations/report` | `TEACHER`, `ADMIN` | Remove evaluation report |

### Email Distribution & Automation (`/api/email`)
| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/email/lab-reports`, `/lab-reports/{workId}`, `/lab-reports/{workId}/{studentId}` | `TEACHER`, `ADMIN` | Classes with evaluated weeks, the students of one week, and one mail as the student would get it |
| `POST` | `/api/email/lab-reports/{workId}` | `TEACHER`, `ADMIN` | Send the student reports of one week (`studentIds`, `message`, `again`) |
| `GET` | `/api/email/status`, `/statistics` | `TEACHER`, `ADMIN` | Mail transport configuration & delivery statistics |
| `POST` | `/api/email/send`, `/send-student-report`, `/send-raw`, `/test-report` | `TEACHER`, `ADMIN` | Single / raw / test evaluation email dispatch |
| `POST` | `/api/email/send-custom-file` | `TEACHER`, `ADMIN` | Send custom HTML/file report |
| `POST` | `/api/email/batch/preview`, `/send-batch`, `/batch/send` | `TEACHER`, `ADMIN` | Preview and send evaluation email batches |
| `POST` | `/api/email/reports-zip/parse`, `/reports-zip/send` | `TEACHER`, `ADMIN` | Parse and distribute bulk ZIP report archives |
| `GET` | `/api/email/history`, `/batches`, `/batches/{batchId}` | `TEACHER`, `ADMIN` | Delivery history & batch status |
| `POST` | `/api/email/retry/{id}`, `/batches/{batchId}/retry` | `TEACHER`, `ADMIN` | Retry failed email deliveries |
| `GET`, `POST` | `/api/email/automation` | `TEACHER`, `ADMIN` | View or update automation settings |
| `GET`, `POST` | `/api/email/oauth/connect-url`, `/exchange-code`, `/status` | `TEACHER`, `ADMIN` | Gmail OAuth2 connection & status |

### Compiler, Coding Analytics, Career Compass & Admin (`/api/compiler`, `/api/coding-analytics`, `/api/career-compass`, `/api/admin`)
| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/compiler/run` | `STUDENT`, `TEACHER`, `ADMIN` | Compile & execute C (GCC) or Java (OpenJDK) workspace |
| `GET` | `/api/coding-analytics/sessions/status` | `STUDENT`, `TEACHER`, `ADMIN` | Check whether code tracking is currently enabled (`false` by default) |
| `POST` | `/api/coding-analytics/sessions/start`, `/{id}/events`, `/{id}/snapshots`, `/{id}/end` | `STUDENT`, `TEACHER`, `ADMIN` | Ingestion endpoints (no-op when tracking is paused) |
| `GET`, `PUT` | `/api/admin/coding-analytics/status` | `ADMIN` | Read or toggle code tracking & snapshot capture (`enabled: true/false`) |
| `GET` | `/api/admin/coding-analytics/overview`, `/sessions/{id}`, `/sessions/{id}/snapshots/{seq}`, `/sessions/{id}/export` | `ADMIN` | Inspect recorded coding analytics, diffs & export JSON/JSONL |
| `POST` | `/api/career-compass/clicks` | `STUDENT`, `ADMIN` | Record Career Compass visit |
| `GET` | `/api/career-compass/admin/overview`, `/admin/stats` | `ADMIN` | Total vs unique student click analytics |
| `GET`, `POST`, `PUT` | `/api/admin/students`, `/api/admin/students/{studentId}` | `ADMIN` | Student roster directory CRUD |
| `GET`, `POST`, `PATCH`, `DELETE` | `/api/admin/stats`, `/users/**`, `/submissions/**`, `/feedbacks/**` | `ADMIN` | Admin dashboard metrics, user & submission management |
| `GET` | `/health`, `/api/test/{authenticated,student,teacher,admin}` | Public / Role | Health probe & RBAC smoke checks |

---

## Deployment

- **HTTPS**: [`deploy/nginx/authportal-https.conf`](./deploy/nginx/authportal-https.conf) is a ready template with redirect, security headers, content policy and request limits. Fill in the host name and certificate, run `nginx -t`, then reload.
- **Files to keep**: uploads (`STORAGE_PATH`, when `STORAGE_TYPE=local`) and coding activity (`CODING_ANALYTICS_PATH`) must be on a persistent disk or volume. Back them up together with the database, at about the same time, because the database refers to the files. Try restoring a backup before relying on it.
- **Compiler image**: the default image has no compilers. `docker build --target portal-with-compilers ./authportal` adds them together with bubblewrap.
- **Self-hosting on a workstation** with NGINX, services that start by themselves and a public address through zrok2: [docs/SELF_HOSTING.md](docs/SELF_HOSTING.md)
- **Database**: all tables are created and changed only by the Flyway migrations. Never run files from `authportal/docs/sql` by hand.
- **Docker**: Build `./authportal/Dockerfile` (`docker build -t authportal-backend ./authportal`).
- **Render**: Blueprint defined in [`render.yaml`](./render.yaml) targeting `/health`, with tuned JVM memory flags and HikariCP environment variables.
- **Google Cloud OAuth2 Redirect URI**: Register `http://localhost:8080/login/oauth2/code/google` (local) and `https://<your-api-domain>/login/oauth2/code/google` (production) in Google Cloud Console.
