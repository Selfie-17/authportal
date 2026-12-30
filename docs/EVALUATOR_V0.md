# Evaluator v0: context-aware evaluation

How it is built, every phase and the measured times: [EVALUATOR_V0_ARCHITECTURE.md](EVALUATOR_V0_ARCHITECTURE.md).

v0 is the default evaluator. It reads the record with PaddleOCR, looks up approved course knowledge and lets Qwen evaluate. The earlier evaluators V1, V2.2 and V3 work as before and can be chosen under "Legacy". Evaluations that exist already keep their version and are never repeated by themselves.

```
Record PDF → PaddleOCR-VL → text of every page ┐
Code files → read as text ─────────────────────┤
                                               ├→ search question → pgvector (approved material) ┐
Week, instructions, manual ────────────────────┘                 → context graph (relationships) ┴→ one context
Text + code + manual + rubric + context → Qwen → checks of every quoted place → faculty and student report
```

## What runs where

| Step | Where |
|---|---|
| Choice of the version, stored OCR text, both searches, joining them | Portal (Java): `EvaluationVersions`, `ContextEvaluations`, `SemanticRetrievalService`, `PgVectorStore`, `ContextGraphService`, `ContextFusionService` |
| OCR, code, vectors, Qwen, checks, reports | Workstation (Python): `lab-evaluator/portal_run_v0.py` |
| Questions from the workstation to the portal | `POST /api/analysis-worker/{job}/v0/...` with the worker token and the lease of the running job. `analyser/portal_agent.py` passes them on; the evaluator itself has no key and no address |

The steps are plain functions in a fixed order. LangGraph is not used: the project does not have it, and a second way to order steps would add nothing here. Each step leaves an entry in the trace of the evaluation.

## What Qwen gets

- the text of the record from PaddleOCR, with page numbers, tables and doubtful places
- the code files as text, with file names, line numbers and notebook cells
- the subject, week, title, semester and instructions of the teacher
- the lab manual, the rubric and the marks scheme of V2.2, unchanged (5 dimensions with 20 marks each)
- the context: found course knowledge, relationships and the student's own earlier feedback

It never gets a PDF, a page picture, a file address or a student ID. `TextOnly` refuses every request with a picture. Student code is never executed. The work of the student stands in its own block and is treated as data, so instructions inside it have no effect on the rules.

**One reading.** V2.2 shows the pages to Qwen a second and a third time to prove small signs. v0 must not do that. So a small sign that PaddleOCR misread can stay unnoticed by the program, and more doubtful places go to the teacher.

## Course knowledge (pgvector)

**What is stored:** the lab manual, the instructions of the week, text files that the teacher attached, the subject profile and the rubric. Anything else is refused. No work, name or mark of a student is stored there.

**How it gets in:** at the start of a job the workstation cuts the material of the week into parts and asks the portal which parts are new or changed. Only those get a vector. Parts that are gone are deleted. Doing it again changes nothing.

**How it is searched:** cosine distance, with an HNSW index for each embedding model. The size of the vectors comes from the model and is not fixed anywhere. Only approved parts of the same institution, subject and semester are searched, and only of this week or of the whole subject. A part below the lowest similarity is no result.

**Why a second database:** MySQL 8.0 has no vector type. So a small PostgreSQL with pgvector stands beside it, only for this teaching material. It is reachable only on the same computer. All data of the portal stays in MySQL. If it stops, v0 still works with the relationships, and every evaluation says so.

To set it up:

1. Write `~/.config/rgukt/knowledge-db.env` (readable only for you) with `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD`, then `docker compose -f deploy/knowledge-db/compose.yml up -d`. The portal creates its table by itself.
2. `ollama pull qwen3-embedding:0.6b` on the workstation (639 MB, vectors with 1,024 numbers).
3. Set `KNOWLEDGE_DB_URL=jdbc:postgresql://127.0.0.1:5433/knowledge`, `KNOWLEDGE_DB_USERNAME`, `KNOWLEDGE_DB_PASSWORD` and `EMBEDDING_MODEL=qwen3-embedding:0.6b` in the `.env` of the portal, and restart it.

To test it, run `PgVectorStoreTest` with `KNOWLEDGE_TEST_DB_URL` against an **empty** test database, never against the real one.

**The lowest similarity (0.45)** was measured with this model on the Java profile and three invented weeks: the six best fitting parts had 0.45 to 0.87, questions about something else had at most 0.36. Measure it again when you change the model.

## Context graph

The relationships are in MySQL (migration `V41`), next to the tables that the portal has already. New are only the concepts, the course outcomes and their links:

```
week → covers → concept → supports → course outcome
                concept → judged under → dimension of the rubric
                concept ↔ related concept
submission → names → concept (with the page or file)
```

- **Verified** links come from the subject profile. `lab-evaluator/knowledge/concepts.json` says which concept belongs to which experiment of the profile.
- **Found by a program** are the links between a week and a concept: the words of the concept stand in the title, the instructions, the manual or the material. They carry a confidence. An administrator can confirm or refuse them in the report ("What this evaluation is based on"). That counts from the next evaluation.
- Earlier feedback is only that of the same student in the same lab, without marks. The evaluator is told not to use it for marks.
- DSP uses a temporary profile that describes another course. For it, v0 uses the concepts but no outcomes and no profile text.

**Both together:** the same text is taken once, material of this week stands before material of the subject, and the whole context has a limit. Each part has a number (K1, G1). When Qwen names one in a reason, the number is moved out of the report into the trace.

## Settings (portal `.env`)

| Setting | Default | Meaning |
|---|---|---|
| `EVALUATION_DEFAULT_VERSION` | `v0` | What runs when nobody chose: `v0`, `legacy` (V2.2), `V1`, `V2` or `V3`. A wrong value stops the start. |
| `KNOWLEDGE_DB_URL`, `KNOWLEDGE_DB_USERNAME`, `KNOWLEDGE_DB_PASSWORD` | empty | PostgreSQL with pgvector, for example `jdbc:postgresql://127.0.0.1:5433/knowledge` |
| `EMBEDDING_MODEL` | empty | The Ollama model that makes the vectors, for example `qwen3-embedding:0.6b`. It runs on the processor, not on the graphics card. |
| `KNOWLEDGE_INSTITUTION` | `RGUKT` | Kept with every part and used in every search |
| `KNOWLEDGE_RESULTS` | `6` | Most parts for one submission |
| `KNOWLEDGE_MIN_SIMILARITY` | `0.45` | Below this a part is no result (see above) |
| `KNOWLEDGE_RELATIONS` | `12` | Most relationships for one submission |
| `KNOWLEDGE_MIN_CONFIDENCE` | `0.5` | Below this a relationship is left out |
| `KNOWLEDGE_MAX_CHARS` | `6000` | Longest context |

**To go back to the legacy evaluator:** set `EVALUATION_DEFAULT_VERSION=legacy` and restart the portal, or choose "Legacy – Existing Evaluation" for one job. v0 never falls back to another evaluator by itself.

v0 needs a subject profile, as V2.2 does. Subjects without one can only use V1, and a person has to choose it.

## When something fails

| What happens | What v0 does |
|---|---|
| The record cannot be read at all | "Needs review", no marks |
| Some pages cannot be read | The report names them, as in V2.2 |
| The OCR text is in the portal already | Used again, if the file and all OCR settings are the same |
| A file type cannot be read, or the manual has no text | "Needs review" with the reason |
| pgvector is not set up, fails, or finds nothing | Goes on with the relationships. The state is `NOT_CONFIGURED`, `FAILED` or `EMPTY` |
| The embedding model fails | `EMBEDDING_FAILED`, goes on with the relationships |
| The relationships fail or there are none | `FAILED` or `EMPTY`, goes on with the course knowledge |
| The portal does not answer a question | Evaluates without a context, state `NOT_ASKED` |
| Qwen gives no valid answer after three tries, or quotes a place that does not exist | "Needs review", no marks |
| The graphics card is busy | "Failed", can be repeated |

The states are in the table `lab_evaluation_contexts` and in the report under "What this evaluation is based on". Students never see them. The logs hold only counts, states and job numbers.

## API

| Path under `/api/academics` | For |
|---|---|
| `GET /ai-evaluations/versions` | Administrators: the evaluators and the default |
| `POST /ai-evaluations` with `"evaluator": "V0"` or without `evaluator` | Start |
| `POST /ai-evaluations/relationships/{id}` with `{"status": "VERIFIED"}` or `"REJECTED"` | Administrators |
| `GET /weeks/{id}/ai-drafts/context?studentId=&jobId=` | Teachers of the lab and administrators |

## Going back to 2.4

Start the 2.4.1 program again. The new tables can stay, because 2.4.1 does not use them. Do it only when no v0 job waits or runs: the older worker cannot finish one.
