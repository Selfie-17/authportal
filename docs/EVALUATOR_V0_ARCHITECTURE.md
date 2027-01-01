# Evaluator v0: architecture, phases and measured times

This document explains how v0 is built, what happens in each phase of an evaluation, how long each phase takes, and how it was made. Settings, errors and the way back are in [EVALUATOR_V0.md](EVALUATOR_V0.md).

**In short:** PaddleOCR turns the handwritten record into text. The portal adds what it knows about the week. Qwen judges the text, the code and the manual with that knowledge. The program checks every place that Qwen names. A teacher decides at the end.

## 1. What is connected

| Part | State |
|---|---|
| PaddleOCR-VL reads the record, its text is stored and used again | Works |
| Code files and notebooks as text | Works |
| Context graph in MySQL | Works |
| Evaluation with Qwen from text only | Works |
| Checks of quoted places, faculty and student report, trace | Works |
| v0 as default, V1, V2.2 and V3 as legacy | Works |
| Semantic search with pgvector 0.8.7 and `qwen3-embedding:0.6b` | Works |
| LangGraph: the steps of a job and of a student, saved after each step | Works since 0.4 |
| LangChain: search for notes of the teacher, tools of the second look at a mark | Works since 0.4. The search finds something only when a teacher has added approved notes |
| LangSmith | Only for an invented class, never for the work of students |

## 2. The parts

```mermaid
flowchart LR
    A[Administrator and teacher<br/>web page] --> P
    subgraph Server
        P[Portal<br/>Spring Boot]
        M[(MySQL<br/>labs, files, OCR text,<br/>context graph, results)]
        V[(PostgreSQL + pgvector<br/>course knowledge)]
        P --> M
        P --> V
    end
    subgraph Workstation
        W[Worker<br/>portal_agent.py]
        E[Evaluator<br/>portal_run_v0.py]
        O[PaddleOCR-VL 1.8]
        Q[Ollama<br/>Qwen 3.5 9B evaluates<br/>Qwen3-Embedding 0.6B searches]
        W --> E
        E --> O
        E --> Q
    end
    W -- "asks for work, sends results" --> P
```

- **The portal** keeps all data and makes all decisions about access. It never uses the graphics card.
- **The worker** asks the portal for work. The portal cannot reach the workstation, so no port is open there.
- **The evaluator** is a separate program for one job. It has no key and no address of the portal. When it needs something, it writes a question into its own folder, and the worker passes it on. Only six questions are allowed.
- **PaddleOCR and Qwen** share one graphics card (NVIDIA RTX A4000, 16 GB). They never run at the same time: first all records are read, then all are evaluated. The embedding model runs on the processor.

| Part | Files |
|---|---|
| Choice of the version | `EvaluationVersions.java` |
| Jobs, results, reports | `LabEvaluationService.java`, `LabEvaluationController.java` |
| Answers to the evaluator | `ContextEvaluations.java`, `AnalysisWorkerController.java` |
| Semantic search | `SemanticRetrievalService.java`, `KnowledgeStore.java`, `PgVectorStore.java` |
| Context graph | `ContextGraphService.java`, migration `V41__evaluator_v0.sql` |
| Joining both | `ContextFusionService.java` |
| Trace | `EvaluationContexts.java`, `ContextPanel.jsx` |
| Worker | `analyser/portal_agent.py` |
| Evaluator | `lab-evaluator/portal_run_v0.py` |
| Concepts, parts of the material, vectors | `lab-evaluator/pipeline/knowledge.py`, `lab-evaluator/knowledge/concepts.json` |
| Context for Qwen, evidence | `lab-evaluator/pipeline/context.py` |
| Steps as graphs, second look, notes of the teacher, hints (0.4) | `lab-evaluator/pipeline/flow.py`, `second_look.py`, `course_notes.py`, `hints.py` |
| Prompts, rubric, schemas | `lab-evaluator/reference/v2.2` (unchanged) |

## 3. One evaluation from start to end

```mermaid
sequenceDiagram
    participant T as Administrator, teacher
    participant P as Portal
    participant W as Worker
    participant E as Evaluator v0
    participant G as Graphics card
    T->>P: Start (no version chosen = v0)
    P->>P: Save the job and the list of submissions
    W->>P: Is there work?
    P-->>W: Job with a lease, then the files
    W->>E: Start for this job
    E->>P: prepare: concepts and material of the week
    P-->>E: Graph saved, parts that need a vector
    E->>P: vectors: the new parts with their numbers
    E->>P: find-record: is this text stored?
    alt not stored
        E->>G: PaddleOCR reads each page
        E->>P: save-record
    end
    E->>P: context: what fits this submission?
    P-->>E: Course knowledge and relationships
    E->>G: Qwen evaluates in small steps
    E->>E: Check every quoted place, write both reports
    W->>P: Results, times and trace
    T->>P: Teacher checks, changes and approves
```

### Phase 1: Start (portal)

1. An administrator chooses weeks and students. If no version is chosen, `EvaluationVersions` gives v0. A wrong setting stops the start of the portal and never becomes another evaluator in silence.
2. The portal refuses a subject without a profile, a week without exactly one manual PDF, and a submission that is being evaluated already.
3. It saves the job with the version, the list of submissions and their revisions. A repeated job keeps the version of the first one.

### Phase 2: Collect the files (worker)

1. The worker asks for work and gets the job with a lease. It renews the lease every 15 seconds. If the workstation stops, the portal gives the job out again after 10 minutes.
2. It downloads one ZIP with the manual, the record, the code and a checksum for each file.
3. It starts the evaluator without the key of the portal.

### Phase 3: Check the input

1. Every checksum, size and file type is compared. A file that is not in the list stops the job.
2. PDF, code and notebooks are sorted. A file that cannot be used is named in the report.
3. The manual is read as text. If it has no text, the result is "Needs review", because nobody can be judged against it.

### Phase 4: Course knowledge of the week

1. The words of the approved concept list are looked for in the title, the instructions, the manual and the material of the week. Only exact words count. The place and a confidence are kept.
2. The portal saves the graph: concept → course outcome, concept → dimension of the rubric, concept ↔ concept (all from the subject profile, "verified") and week → concept ("found by a program").
3. The material is cut into parts of about 1,100 characters. Only new or changed parts get a vector, on the processor. Material that is gone is deleted. If the knowledge database is off, the evaluation goes on without it and says so.

### Phase 5: Read the record (PaddleOCR)

1. The evaluator asks for stored text with the checksum of the file and of all OCR settings. If both are the same, the text is used again and the graphics card is not needed.
2. Otherwise it waits until the card is free. It never removes a model that somebody else loaded.
3. Each page is drawn from the PDF, cut to the paper, straightened and made smaller (longest side 1,800 points). This happens while the page before is read.
4. `PP-DocLayoutV4` finds the blocks of the page, `PaddleOCR-VL-1.8` reads each block. This runs in its own program with a limit of 60 seconds for each page (120 seconds with loading the model), so one bad page cannot stop the job. A page that is not finished is read in two halves, and after that with other images. When nothing helps, the teacher is told that this page was not read.
5. The text goes to the portal at once. A page that failed is named in the report and can be read again later. A page that was read is never changed.

### Phase 6: Context of the submission

1. **Code:** all files are read as text. Student code is never executed.
2. **Question for the search:** the title and concepts of the week, and the first 1,500 characters of the record.
3. **Semantic search:** up to 6 parts of the same college, subject and semester, from this week or from the whole subject, with a similarity of at least 0.45. The search uses the cosine distance and an HNSW index.
4. **Context graph:** up to 12 paths of this week, for example "Week 2 → covers → Arrays → supports → CO2; named in the submission: record page 1".
5. **Earlier feedback:** what teachers wrote about older weeks of the same student in the same lab. No marks, no other students.
6. **Joining:** the same text only once, this week first, at most 6,000 characters. Each part has a number (K1, G1).

### Phase 7: Evaluation (Qwen)

Qwen gets only text. `TextOnly` refuses a request that has a picture. The temperature is 0. An answer must fit its schema. Small faults are repaired by the program, for the rest Qwen gets the errors and tries again.

| Step | What it does | Who |
|---|---|---|
| `code_reader` | Describes the uploaded code | Qwen |
| `manual_match` | Does the work belong to the task of this week at all? | Qwen |
| `question_goal` | What does each question ask? It sees no student work and runs once for a week | Qwen |
| `record_finder`, `upload_finder` | Which part of the record, and of the code, belongs to which question? | Qwen |
| Own proofs | Missing signs, wrong conversions, what a simple Python program displays | Program |
| `line_repair`, `output_test`, `output_choice` | Python subjects only: a broken line, and whether the displayed result is right | Qwen, then program |
| Web facts | Web subjects only: tags, braces, scripts, ids, classes, forms, routes and linked files. Nothing is run | Program |
| `program_test` | One program against one question. Web pages have their own question without "inputs" | Qwen |
| `second_look` | All reported mistakes in one request, for web pages as two versions A and B without saying which one is the student's. A mistake that is not proven goes only to the teacher | Qwen, then program |
| `viva_task` | One small experiment for the student | Qwen |
| `evaluator` | Marks in five dimensions with 20 marks each, with reasons and quoted places. **The context goes only into this step**. When a mark has no place, one short question asks for it | Qwen |

The rules for the context: it is background, it is no evidence, what is missing there is no mistake of the student, and older feedback changes no mark.

### Phase 8: Checks and reports

1. Each quoted page, line and cell must exist. Sums and limits of the marks are calculated again.
2. The numbers K1 and G1 are moved out of the text into the trace, so no report shows them. A number that does not exist is counted and is no source.
3. The program writes the faculty page and the student page. Qwen writes no HTML.
4. The worker sends results, times and trace. The portal saves them as a draft. No email goes out.

### Phase 9: The teacher

The teacher sees the report, the original record and "What this evaluation is based on": which searches worked, what they found, which code was read and which place supports which mark. An administrator can confirm or refuse a relationship. **Marks count only after a teacher has approved them.**

## 4. What is stored

```mermaid
erDiagram
    knowledge_concepts ||--o{ knowledge_links : "starts at"
    knowledge_outcomes |o--o{ knowledge_links : "supports"
    academic_work |o--o{ knowledge_links : "covers"
    academic_handins |o--o{ knowledge_links : "names"
    lab_evaluation_jobs ||--o{ lab_evaluation_contexts : "one for each submission"
    lab_evaluation_jobs ||--o{ lab_evaluation_students : "result"
    lab_document_extractions ||--o{ lab_extraction_pages : "OCR text"
```

- **New tables (V41):** `knowledge_concepts`, `knowledge_outcomes`, `knowledge_links`, `lab_evaluation_contexts`. No older table was changed.
- **OCR text** uses the two tables of V3, with "PaddleOCR-VL" as provider.
- **pgvector** has one table `knowledge_chunks` in a small PostgreSQL on the same computer, with teaching material only. MySQL 8.0 has no vector type, so MySQL alone was not enough.

## 5. Measured times

**What was measured:** one complete v0 evaluation on 31 December 2026 on the workstation, with the real PaddleOCR, Qwen 3.5 9B, pgvector and context graph, in a separate portal with an empty database. The record was made at random by a program: week "Inheritance", 5 pages that look handwritten, 96 lines, two Java files and a manual. **It is no record of a real student**, because those must not be opened for a test. The times come from the time report of the portal.

### Each phase

| Phase | First evaluation | Same work again |
|---|---|---|
| 1 and 2. Start, files | 0.1 s | 0.1 s |
| 3. Check the input | under 0.1 s | under 0.1 s |
| 4. Course knowledge of the week | 3.5 s | 0.2 s (nothing had changed) |
| 5. Read the record | **307.8 s** | **255.9 s** |
| 6. Context: search question, search, graph, joining | 2.2 s | 2.2 s |
| 7. Evaluation with Qwen | **151.3 s** | **156.0 s** |
| 8. Checks, reports, sending, gaps between the steps | about 5 s | about 6 s |
| **Whole job** | **470 s (7 min 50 s)** | **420 s (7 min)** |

The graphics card used at most 8.7 of its 16 GB.

### Phase 5, page by page

| Page | Time | Result |
|---|---|---|
| 1 | 12.8 s (with loading the model) | read |
| 2 | 8.1 s | read |
| 3 | 5.8 s | read |
| 4 | 6.3 s | read |
| 5 | 120.2 + 60.4 + 60.3 s | **not read, all three attempts reached the time limit** |

- **Pages 1 to 4:** 3 of 1,482 letters were wrong. This writing is very clean. Real handwriting has more mistakes.
- **Page 5** has three clear lines and is empty below them. The model did not find an end there. The report says so in its first line and asks the teacher to read the page. No text was invented.
- **Same work again:** pages 1 to 4 came from the stored text in 0 s. Only page 5 was tried again.
- Without the attempts at page 5, the first evaluation would have taken about 229 s and the second about 179 s (calculated, not measured).

### Phase 7, step by step (first evaluation)

| Step | Calls | Time |
|---|---|---|
| `code_reader` | 1 | 11.7 s |
| `manual_match` | 1 | 1.8 s |
| `question_goal` | 3 (one was repeated) | 2.6 s |
| `record_finder` | 1 | 8.2 s |
| `upload_finder` | 1 | 4.6 s |
| `program_test` | 4 | 64.3 s |
| `viva_task` | 1 | 0.9 s |
| `evaluator` | 1 | 50.5 s |
| Own checks of the program | | 6.7 s |
| **Together** | **13** | **151.3 s** |

### What the two searches found

- **pgvector:** 6 parts with a similarity of 0.89, 0.64, 0.58, 0.53, 0.51 and 0.47. Two are the manual and the instructions of the week, four come from the subject profile.
- **Context graph:** 4 relationships, for example "Week 4 → covers → Inheritance → supports → CO4; named in the submission: PayDemo.java, ShapeDemo.java, record page 1".
- **Result:** a draft with 96 of 100 marks and the note about page 5. The second evaluation gave the same marks. One invented record says nothing about how good the marks are.

### Compared with real records

The portal has stored the times of 57 real submissions that V2.2 evaluated. Only the seconds were read, no names and no text. v0 reads the pages with the same program, so the reading times also count for v0. **v0 has not evaluated a real record yet.**

| Stored times of V2.2 | Middle value | Range |
|---|---|---|
| Pages in a record | 9 | 1 to 19 |
| Reading one page | 14 s | 6 to 52 s |
| Reading one record | 111 s | 6 to 876 s |
| Evaluation with Qwen | 505 s | 277 to 3,210 s |
| Second reading by Qwen with pictures | 49 s | 3 to 119 s. **v0 does not have this step** |

At the first attempt, 8 of about 500 real pages reached the time limit. They were in 6 of the 57 submissions.

## 6. How it was built

| Step | What was made | How it was proven |
|---|---|---|
| 1. Versions | One list of evaluators with one default. Job, result and report keep their version. The page reads the list from the portal | Default, legacy, wrong setting, repeated job |
| 2. Course knowledge | Interface `KnowledgeStore`, the pgvector version of it, the search and its states | 5 tests against a real pgvector database, and the rules with a list in memory |
| 3. Context graph | Migration V41, the checked concept list for each subject, paths, confirm and refuse | Real MySQL: paths, scope, repeated runs, decisions of an administrator |
| 4. Connection | Five questions through the worker, each one needs the lease of a running v0 job | Wrong key, wrong lease, foreign submission, portal without an answer |
| 5. Evaluator | `portal_run_v0.py` with the OCR of V2, the text-only client of V3 and the prompts of V2.2 | Stand-ins for both models: no picture, no file and no ID reaches Qwen |
| 6. Trace and page | What was searched, found and used, for teachers and administrators | Page tests, and students do not see it |
| 7. Whole chain | A separate portal with an empty database, the real worker, PaddleOCR and Qwen | Section 5 |

The Python tests write the questions of the evaluator into a file, and a Java test answers exactly this file. So the two programs cannot drift apart without a failing test.

## 7. Limits

- **One reading.** V2.2 also shows the pages to Qwen and compares. v0 must not do that. A sign that PaddleOCR misread can stay unnoticed, and more doubtful places go to the teacher.
- **Pages that are almost empty** can make PaddleOCR run into its time limit (section 5). It is then read in two halves. When that fails too, the page costs up to 5 minutes and a teacher must read it.
- **Exact words.** The graph finds a concept only when its words stand in the text. That is why a person confirms the relationships.
- **Subjects:** DSP, DS, OOPS and Web Technologies have a profile. DSP uses a temporary one, so v0 shows its concepts but no course outcomes. Other subjects can only use V1.
- **Marks are a draft.** Nothing here measures how close the marks are to those of a teacher.
