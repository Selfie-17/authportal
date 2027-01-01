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

Since 0.4 the steps are a LangGraph graph, and the progress of a student is saved after each step (see "Version 0.4"). Each step leaves an entry in the trace of the evaluation.

## What Qwen gets

- the text of the record from PaddleOCR, with page numbers, tables and doubtful places
- the code files as text, with file names, line numbers and notebook cells
- the subject, week, title, semester and instructions of the teacher
- the lab manual, the rubric and the marks scheme of V2.2, unchanged (5 dimensions with 20 marks each)
- the context: found course knowledge, relationships and the student's own earlier feedback

It never gets a PDF, a page picture, a file address or a student ID. `TextOnly` refuses every request with a picture. Student code is never executed. The work of the student stands in its own block and is treated as data, so instructions inside it have no effect on the rules.

**One reading.** V2.2 shows the pages to Qwen a second and a third time to prove small signs. v0 must not do that. So a small sign that PaddleOCR misread can stay unnoticed by the program, and more doubtful places go to the teacher.

## Version 0.4: the same marking as steps of LangGraph, with a second look and hints

0.4 marks like 0.3. As long as no mark needs a second look, Qwen gets exactly the same requests, and a test compares them one by one. What is new:

| Part | What it does | File |
|---|---|---|
| LangGraph | The steps of a job (store the course text, read the records, search the course text, evaluate the students) and of a student (read the files, check the programs, give the marks, add hints, build the pages) are two graphs. After each step of a student the progress is saved in a private file on the workstation. When a job stops in the middle, "Retry failed" continues at the open step. The file is deleted when the student is finished, and after one day in any case | `flow.py` |
| Agentic calls | 0.3 asked for the whole answer about the marks again when a mark was lowered for something that is not the student's fault. Now a small agent looks at these marks only. Qwen chooses at most two tools: follow a program with other inputs (nothing is executed), or read the notes of the teacher. It sees only the work of this student. When its answer is not usable, the first marks stand and the teacher is told | `second_look.py` |
| LangChain and RAG | A LangChain retriever asks pgvector, once for each week, which approved notes of the teacher fit each question. Without such notes there is no search | `course_notes.py`, action `search` of the portal |
| Hints for the student | "Before the next lab", at most three lines: the topic of the proven mistakes in the programs, a question with the same topic that was right, the same advice of the teacher in an earlier week, and a fitting note of the teacher. Python writes them from the concept list of the subject. No request to the model, no effect on the marks. Without a proven mistake and without notes the page is the page of 0.3 | `hints.py` |
| LangSmith | Only for an invented class. `python -m tests.compare_versions 0.3 0.4` evaluates three invented students with both versions and prints marks, found mistakes, requests and seconds. With `--langsmith` and a key it also shows these rows in LangSmith | `tests/compare_versions.py` |

**LangSmith never gets the work of a student.** It is a service on the internet. In every evaluation its settings are removed and its recording is switched off before the packages are loaded, and a test checks that no connection is opened.

**Packages.** They are in a folder of their own, `~/.local/share/rgukt-v04/site`, because PaddleOCR needs its own versions of some packages. `lab-evaluator/requirements-v04.txt` has the versions and the command. Without this folder every evaluation runs as 0.3, and the portal shows 0.3 for it.

**Going back:** write `"v0": "0.3"` into `lab-evaluator/settings.json`. It counts from the next evaluation on, without a restart.

## Version 0.3: Python works out the results, the model writes only the marks

A Python week with 15 questions took 20 minutes for one student with 0.2, and one of four students got no report. Three things were the reason, and 0.3 (1 January 2027) changes them. The five parts with 20 marks each, the instructions for the marks and the kit of V2.2 stay as they are.

| Part | 0.2 | 0.3 |
|---|---|---|
| The result of a Python program | `trace.py` followed simple programs only, 369 of 703 real ones of that week. For the others the model calculated every step by hand, up to three times: 37 requests for one student, and often a wrong result for a right program | `follow.py` also knows lists, tuples, sets, dictionaries, functions, sorting with a key, comprehensions and `match`, and gives each `input()` a fitting value. It follows 701 of the 703. Nothing is executed: it is a reader with limits for steps, size and depth |
| Which file belongs to which question | Six requests to the model | The number in the file name, when every file has its own number (47 of 48 students). Otherwise the finders of V2.2 |
| "What you did" on the student's page | A description by the model | The result of the student's own program for one input |
| The answer about the marks | The complete form of V2.2, 6,700 to 10,000 tokens. Most fields never reach a page. Sometimes the answer ran into its limit three times, and no report was left | A short form (`short_report.py`) with a limit for every list and text, about 1,000 tokens. Each mark carries its own places, and only places that exist can be named. Python writes the rest |
| A description of every file by the model | One request | Left out. Nothing of it is shown in a report |
| A program in the record when the same program was uploaded | Both were tested, and reading errors of the handwriting looked like mistakes | Only the uploaded copy is tested, because its text is exact |
| A test that was not certain and proved nothing | "Check with faculty" on the student's page, 13 of 15 questions for one student whose programs were right | The student's page says "Right", because no mistake was found. The teacher gets a note to run the program once |
| "No screenshots", "the script may run too early", "typing errors in the record" | Could stand in a reason | The instructions forbid it, and Python removes the sentence when it still comes: the model never sees a picture, code reads when each script runs, and a wrong letter of the record can come from the reading. When such a reason lowered a mark, the model judges that mark once more, and the teacher is told when it insists |
| How a score is found | Reason, then score | The biggest gap first, then the reason, then the score. The scale is the same |
| A wrong picture address | Could be blamed, for example a backslash, which a browser accepts | Proves nothing, because the pictures are not uploaded |
| The same values in another order | A mistake | Right, when the question does not speak about an order |
| The small task before the viva | Written by the model. It often copied an example that did not fit | Made by Python from a program of this student, when Python can follow one |
| "Record and code do not agree" | Written by the model | Left out. In the checked reports it compared runs with different values, or reading errors |

For other languages than Python the program test of 0.2 stays, with at most two rounds and without the last look with time to think.

**Going back:** write `"v0": "0.2"` (or `"0.1"`) into `lab-evaluator/settings.json`. It counts from the next evaluation on, without a restart. The name in the selection of the portal stays then, but every finished evaluation shows the version that made it.

## Version 0.2: the same evaluation with less waiting

Version 0.1 needed 12 minutes for a submission on average. Three quarters of the model's time went into one loop: it tested a program, looked at every reported mistake alone, corrected a copy and tested that again. Version 0.2 (31 December 2026) changes the way to the answer, not the marks scheme:

| Part | 0.1 | 0.2 |
|---|---|---|
| Program test | Up to 4 rounds, one second look for each reported mistake, one more test for each correction | One test and **one joint second look** at all reported mistakes. Only programs with a result to compare (Java, C, Python) are tested again, at most 3 times |
| Web pages | "Try three new inputs", which a web page does not have | Own question. The model first writes what each script line really does, then it goes through the program with real values. Code reads the files before that (`web_facts.py`): tags, braces, scripts, ids, classes, boxes, forms, routes, style names. A fault that code is certain of and that the model did not name gets one small question for the line, and code checks the answer. For the rest the model compares two versions of the line and is not told which one the student wrote |
| A report that the second look refutes | The same question again, up to three times | When the test did see something fail: **one last look**, for which the model gets time to think (at most 3,456 tokens). A page with more than 13,000 characters does not get it, because the thoughts about it never came to an end: 7 of 7 were cut off. When the line is wrong but its correction is wrong too, one small question brings a better correction. Without a proof nothing is shown, and the teacher is told |
| A corrected condition | The model works out what both versions do | Python works out for which inputs the two versions take another branch. The model only says which branch the question wants, and is not told which version the student wrote |
| Two mistakes in one program | Each one was looked at alone, so a right line of a failing program could be blamed as well | A second mistake must still be needed when the first correction is in place. On a web page each one must pass two looks, the second with the versions the other way round |
| Tables of the record | HTML for the marks, lines without cells for the program tests | Text with a bar between the cells, one row in each line. An empty cell stays visible, and it is a third of the text. The stored page text does not change |
| A misspelt word of the handwriting | Shown when the page has it twice. But the reader repeats its own errors | Shown only when the student typed it like that too. Otherwise faculty looks |
| A quoted line that is not in the text | Asked again | Found or dropped by code |
| Wrong ids in the report (C2, R3, I1 in place of E1) | The whole report was written again | Code adds the evidence for the place (`marks_repair.py`). A mark without any place costs one short question |
| Size of the context | Starts at 40,960, loads the model again when that is too small | Starts at 65,536 and stays loaded |
| A library that was uploaded (jQuery, packed files), or a picture written into a page as text | Read completely. One page had 134,000 signs of a picture | Named, not read. The teacher is told |
| A page on which the reader gets stuck | Up to four images, 5 minutes | After 60 seconds it is read in **two halves**, cut between two lines. This read all six pages that got stuck in the first week, three of them for the first time. Only when this fails too, the images of 0.1 are tried. A page that stays unread goes to the teacher, as before |
| Next page | Prepared after the last one was read | Prepared meanwhile |
| What kind of value a name holds (a text from a box, a number, a list, nothing) | The model had to remember it | Code works it out for JavaScript (`web_values.py`) and tells the model: two texts are joined and not added, the browser answers `null` and not `undefined`, an empty list counts as true. None of 373 real hand-ins gave a false alarm |
| An uploaded web program in which the web test proves nothing | - | The program test of V2.2 is asked **once** as a second opinion. Its claims count only when a test saw the program fail, or when code proves them, and they need the same look. When only the web test saw the failure, it must have named this very line, and the claim needs the look from both sides. In 49 real submissions all wrong claims came from tests whose tries had all gone well, and none of them is left. Each question finds mistakes that the other one overlooks: of 57 planted ones 40 and 30 alone, 49 together |
| The second opinion names the same correction as the web test, but the look tried a case in which both versions work | - | The look decided nothing, and two tests agree, so the mistake is shown |
| A look that calls both branches of one condition right, or both wrong | The claim was refuted | This cannot be, so the answer counts as no answer, and the values are tested |
| A closing tag without an opening one | The model was asked, and it once made `<html>` out of `</html>` | Code writes the remark itself, without a question. All tags of one kind get one remark |
| A correction that only changes a number into one that the question never names | Could reach the student ("10% must be 5%", seen twice in real pages) | It is dropped. One step up or down, seconds as milliseconds and per cent are allowed |
| A tag without its `>` | The model had to see it | Code sees it. 1 of 423 real pages has it, and there the next title is really lost |
| A state that was written as a class (`a.hover`) | Left to the model | Code tells the model that no page has this class. 0 of 373 real submissions have it, so it blames nobody wrongly |
| A test case that contradicts the question ("empty or below 0" became "0 is wrong") | Used for the whole class | Code finds the contradiction and corrects the case (`sure_goal`) |
| Two lines that stand in each other's place | Two mistakes | One mistake with both lines. Alone neither correction helps, so a look at one line refuted both |
| A field that Python writes and that does not fit the form | The model was asked twice to correct what it never wrote, and the complete report was lost | Python makes its own fields fit: an empty correction becomes "(delete this line)". A request that would be the same word for word is not sent again |
| A job that stops half-way | Starts from the beginning | Finished submissions are used again. They stay in the private folder `~/.cache/rgukt-evaluator` until the job is done, at most one day. A forced re-run never uses them |

The instructions for the marks, the five parts with 20 marks each and the sections of the reports are the same as in 0.1. The rules for what a student sees did not change either: a mistake is shown only when a second look or the corrected program confirms it, and everything from handwriting that could be a reading error goes to the teacher.

**Going back to 0.1:** write `"v0": "0.1"` into `lab-evaluator/settings.json`. It counts from the next evaluation on, without a restart. The tests run every job with both versions.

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

## Pause, continue and cancel

An administrator can pause, continue or cancel their own evaluations of V0, V1 and V2 on the page with the evaluation reports, one by one or all together. `POST /api/academics/ai-evaluations/control` takes `{"action": "PAUSE" | "CONTINUE" | "CANCEL", "ids": [...]}`.

- **Pause:** the portal refuses the next sign of life of the worker, which comes every 15 seconds, and the worker ends the evaluation. The job keeps its place in the queue, and its students stay taken. Results that are on their way at this moment are still saved. A pause does not count as a failed start.
- **Continue:** finished students are not evaluated again. The worker keeps them for one day, also for a forced re-run. 0.4 goes on with the open step of the student in the middle. After a change of the version everyone is evaluated again.
- **Cancel:** the job ends as `CANCELLED`, nothing is delivered, no email is sent, and the students are free again. Earlier reports and marks stay.
- After a pause the model stays on the graphics card for a few minutes, so the next page reading can wait up to about two minutes.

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
| Qwen gives no valid answer after three tries (two for a program test), or quotes a place that does not exist | "Needs review", no marks. A program test without an answer only sends its question to the teacher |
| The computer stops during a job | The portal gives the job out again. Finished submissions are not evaluated a second time |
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
