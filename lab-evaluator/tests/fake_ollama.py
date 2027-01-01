"""A scripted Ollama on a random local port. It checks requests and invents answers.

Answers are built only from ids found in the request. Nothing here measures how
well the real model evaluates.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import threading

from pipeline.llm import Ollama, estimate

NAMES = ["Experiment completion and adherence to objectives", "Implementation and logical correctness",
         "Results and observation quality", "Conceptual understanding and code-report consistency",
         "Organization, documentation and demonstration readiness"]


def section(text, tag):
    found = re.search(rf"^<{tag}\b[^>]*>\n?(.*?)\n?</{tag}>", text, re.S | re.M)
    return found[1] if found else None


def units_in(user):
    code = section(user, "submission") or ""
    return ([(n, "source_file") for n in re.findall(r'^<file name="([^"]+)"', code, re.M)]
            + [(n, "code_cell") for n, kind in re.findall(r'^<cell id="([^"]+)" type="(\w+)"', code, re.M)
               if kind == "code" or "<question_checks>" not in user])  # some V2 tests need a wrong first answer


def code_analysis(user):
    ids = re.search(r"experiments this week are: (.*?)\. Use", user)[1].split(", ")
    units = units_in(user)
    return dict(schema_version="1.0", lab_profile="wrong", submission_type="mixed", units=[
        dict(unit_id=u, kind=k, description="Defines the program for the experiment.", defines=[], imports=[],
             saved_output=dict(present=False, summary=""), notes="") for u, k in units],
        groups=[dict(group_id="G1", unit_ids=[u for u, _ in units], suggested_experiment_id=ids[0], confidence="high",
                     reason="The names match.", methods=[])],
        issues=[], limitations=[])


def location(unit):
    name, kind = unit
    return dict(source="notebook_cell", cell_index=int(name.split()[-1])) if kind == "code_cell" \
        else dict(source="code_file", file=name, line_start=1, line_end=1)


def evaluation(user):
    ids = json.loads(section(user, "experiments_this_week"))
    report = json.loads(section(user, "report_transcription"))
    units = units_in(user)
    evidence, experiments, student = [], [], []
    for n, exp in enumerate(ids, 1):
        where = location(units[0]) if units else dict(source="report", page=1, report_section_id="R1")
        evidence.append(dict(id=f"E{n}", location=where, finding="The required step is present.", basis="verified",
                             experiment_id=exp, dimensions=["D1", "D2"]))
        ref = [f"E{n}"]
        scores = [18, 15, 11, 7, 3]
        note = dict(rating="adequate", note="The work follows the manual.")
        experiments.append(dict(
            experiment_id=exp, title=f"Synthetic title {n}", completion="partial", mapping_confidence="high",
            code_locations=[location(u) for u in units[:2]], report_locations=[dict(source="report", page=1)],
            requirements=[dict(requirement="Question 1", mandatory=True, status="met", evidence_refs=ref),
                          dict(requirement="Question 2", mandatory=True, status="partly_met", evidence_refs=[])],
            implementation=note, results=dict(source="reported_only", note="The report gives values."),
            observations=note, understanding=note, feedback="The main step is present.",
            marks=dict(dimensions=[dict(id=f"D{i}", name=NAMES[i - 1], score=s, max=20, band="good", confidence="medium",
                                        rationale="The evidence supports this score.", evidence_refs=ref)
                                   for i, s in enumerate(scores, 1)], total=99, max_total=100),
            course_outcomes=[]))
        student.append(dict(title="wrong", scores={f"D{i}": 1 for i in range(1, 6)}, total=1, max_total=100,
                            comment="Your program completes the main step."))
    faculty = dict(experiments=experiments, unmapped=[], evidence=evidence, inconsistencies=[
        dict(id="I1", type="report_vs_code", description="FACULTY-ONLY inconsistency.", severity="minor",
             locations=[dict(source="report", page=report["page_count"])], experiment_id=ids[0])],
        recurring_issues=["FACULTY-ONLY recurring issue."], overall_strengths=["FACULTY-ONLY strength."],
        viva_questions=[dict(question=f"FACULTY-ONLY viva question {i}?", checks="Understanding of the method.",
                             experiment_id=ids[0], related_refs=["E1"]) for i in range(3)],
        limitations=["FACULTY-ONLY limitation."], attention_flags=["FACULTY-ONLY flag."],
        concepts_understood=[], concepts_needing_practice=[dict(concept="FACULTY-ONLY concept", evidence_refs=["E1"])])
    view = dict(provisional_marks=dict(
        notice="These marks are provisional. Your faculty will confirm your final marks after your viva.",
        dimension_labels=dict(D1="Finishing the experiment", D2="Correct implementation", D3="Results and observations",
                              D4="Understanding the concepts", D5="Organisation and presentation"), experiments=student),
        overall_summary="You completed the main step of the experiment.", did_well=["You wrote a clear program."],
        improve=["Explain what your results show."], next_steps=["Complete question 2."],
        concepts_to_revise=[dict(concept="Stack overflow", why="Your program must check for a full stack.")],
        experiments_to_finish=["Synthetic title 1"])
    return dict(schema_version="1.0", status="final", student=dict(id="STUDENT"), inputs_summary={},
                marks_summary=dict(experiments=[], average_total=1), faculty_view=faculty, student_view=view)


def short_marks(user, form):
    """v0 0.3: only the marks with their places. The form itself says which files, pages and experiments there are."""
    one = form["properties"]["experiments"]["items"]["properties"]
    places = one["marks"]["properties"]["D1"]["properties"]["places"]["items"]
    first = places["anyOf"][0] if "anyOf" in places else places
    place = {k: v["enum"][0] if "enum" in v else 1 for k, v in first["properties"].items() if k != "seen"} | dict(seen="The required step is present.")
    rows = []
    for n, exp in enumerate(one["experiment_id"]["enum"], 1):
        rows.append(dict(experiment_id=exp, title=f"Synthetic title {n}", completion="partial", marks={
            f"D{i}": dict(gap="", reason="The evidence supports this score.", places=[place], score=s, confidence="medium") for i, s in enumerate([18, 15, 11, 7, 3], 1)}))
        if "requirements" in one:
            rows[-1]["requirements"] = [dict(requirement="Write the program", status="met")]
    return dict(experiments=rows, viva=[dict(question=f"FACULTY-ONLY viva question {i}?", checks="Understanding of the method.") for i in range(4)],
                attention=["FACULTY-ONLY flag."], strengths=["FACULTY-ONLY strength."], understood=[], practise=["FACULTY-ONLY concept"])


def finder(user):
    """V2.1: every question is on the page or in the cell with its number."""
    asked = re.search(r"Find these questions now: (.*?)\.\n", user)[1].split(", ")
    record = "<record" in user
    pages = len(re.findall(r"^<page ", user, re.M))
    found = []
    for q in asked:
        n = int(re.search(r"(\d+)$", q)[1])
        cells = [int(c) for c in re.findall(r'<cell id="cell (\d+)" type="code_cell"', user)] or \
                [int(c) for c in re.findall(r'<cell id="cell (\d+)" type="code"', user)]
        here = n <= pages if record else n <= len(cells) or bool(re.search(r"^<file ", user, re.M))
        row = dict(question=q, title=f"Title {n}", did="You wrote a program.", spelling=[], status="Done" if here else "Not done")
        row.update(dict(record_pages=[n] if here else [], record_test_cases=3 if here else 0) if record else
                   dict(cells=cells[n - 1:n], files=[] if cells else re.findall(r'^<file name="([^"]+)"', user, re.M)))
        found.append(row)
    return dict(questions=found)


def small_answer(stage, user):
    if stage.endswith("_finder"):
        return finder(user)
    if stage == "output_test":  # every result is right
        count = len(re.findall(r"^\d+\. input: ", user, re.M))
        return dict(rows=[dict(id=i, wanted="", right=True) for i in range(1, count + 1)], mistakes=[])
    if stage == "line_repair" and "<wrong>" in user:
        return dict(correct="x", why="The line is wrong.")
    if stage == "line_repair":
        return dict(correct=re.search(r"<line>\n(.*?)\n</line>", user, re.S)[1], why="The line is not complete.")
    if stage == "output_choice":
        return dict(wanted="1", a_right=True, b_right=True)
    if stage == "web_error":
        return dict(line=1, correct="x", why="The line is wrong.")
    if stage == "evidence":
        return dict(evidence=[dict(dimension=d, source="report", page=1, finding="The page shows it.") for d in re.findall(r"^- (D[1-5]) \(", user, re.M)])
    if stage == "web_test":
        return dict(script=[], tasks=[dict(task="the page", action="opens the page", steps="it shows the page", works=True)], mistakes=[])
    if stage == "branch_look":
        return dict(looks=[dict(id=int(i), wanted="", a_right=True, b_right=True) for i in re.findall(r'"id":(\d+),"input"', user)])
    if stage in ("web_look", "joint_look"):  # nothing is confirmed
        count = len(re.findall(r'"id":\d+', re.split("<claims>|<versions>", user)[-1].split("<output_schema>")[0]))
        return dict(looks=[dict(id=i, action="", wanted="", a_steps="", a_works=True, b_steps="", b_works=True) if stage == "web_look" else
                           dict(id=i, tries=[dict(input="1", steps="", student="1", corrected="1", wanted="1")] * 2, label_wrong=False) for i in range(1, count + 1)])
    if stage == "titles":
        return dict(titles=[dict(question=q, title=f"Title {q}") for q in re.findall(r"^(.*?Q\d+): ", section(user, "questions"), re.M)])
    if stage == "record_places":
        return dict(found=[])
    if stage == "words":
        return dict(misspelt=[])
    if stage == "manual_match":
        return dict(manual_task="a small program", work_task="a small program", match="same")
    if stage == "mark_look":  # a test gives its own answer
        return None
    one = dict(input="1", steps="x = 1", student="1", wanted="1")
    return dict(question_goal=dict(goal=("Display the right value: area = a * b. " + user.partition("<question>\n")[2].partition("\n</question>")[0])[:400], hard_cases=[]),
                program_test=dict(goal="Display it.", lines=[], tries=[one], mistakes=[]),
                second_look=dict(goal="Display it.", label_wrong=False, tries=[dict(one, student="0", corrected="1")] * 3),
                viva_task=dict(viva_task="Run your program with 0. What do you see?"))[stage]


def stage_of(body, user):
    """V2.1 and V2.2 have a schema of their own for each kind of request. A page is read without one."""
    if "format" not in body:
        return "reading"
    keys = set(body["format"].get("properties", ()))
    if not keys or keys == {"marks"}:  # v0 0.4: the second look at single marks, with or without tools
        return "mark_look"
    if "viva" in keys:  # v0 0.3: the short form of the marks
        return "evaluator"
    for stage, key in (("titles", "titles"), ("record_places", "found"), ("words", "misspelt")):
        if keys == {key}:
            return stage
    if "looks" in keys:  # v0 0.2: one look at all claims
        form = json.dumps(body["format"])
        return "web_look" if "a_works" in form else "branch_look" if "a_right" in form else "joint_look"
    if "tasks" in keys:
        return "web_test"
    if keys == {"line", "correct", "why"}:
        return "web_error"
    if keys == {"evidence"}:
        return "evidence"
    for stage, key in (("output_test", "rows"), ("output_choice", "a_right"), ("manual_match", "match")):
        if key in keys:
            return stage
    if keys == {"correct", "why"}:
        return "line_repair"
    for stage, key in (("viva_task", "viva_task"), ("second_look", "label_wrong"), ("program_test", "mistakes"), ("question_goal", "hard_cases")):
        if key in keys:
            return stage
    if keys == {"questions"}:
        return "record_finder" if "<record" in user else "upload_finder"
    return "evaluator" if "<report_transcription>" in user else "code"


class FakeOllama:
    """script maps a stage to a list of functions(answer) -> answer or reply dict, used once each."""

    def __init__(self, model="fake:1b", script=None, vram=1.0, shrink=None, ratio=.85):
        self.ratio = ratio  # real tokens for each estimated token
        self.model, self.script, self.vram, self.shrink = model, script or {}, vram, shrink
        self.requests, self.active = [], None
        self.embedded, self.no_vectors = [], False  # requests to the embedding model of v0
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def send(self, value, status=200):
                data = json.dumps(value).encode()
                self.send_response(status)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                models = [] if outer.active is None else [dict(
                    name=outer.model, model=outer.model, size=1000, size_vram=int(1000 * outer.vram),
                    context_length=outer.shrink or outer.active)]
                self.send(dict(models=models))

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.path == "/api/embed":
                    outer.embedded.append(body)
                    return self.send(dict(embeddings=[outer.vector(t) for t in body["input"]]), 500 if outer.no_vectors else 200)
                outer.requests.append(body)
                outer.active = body["options"]["num_ctx"] if body["keep_alive"] else None
                size = int(outer.ratio * sum(estimate(m["content"]) for m in body["messages"]))
                if size > body["options"]["num_ctx"]:  # as Ollama 0.40 does
                    self.send(dict(error="the prompt is longer than the context length currently available to the model"), 400)
                elif not body["messages"]:
                    self.send(dict(done=True, done_reason="load"))
                elif body["options"]["num_predict"] == 1:
                    self.send(dict(done=True, done_reason="length", eval_count=1, prompt_eval_count=size))
                else:
                    self.send(outer.answer(body))
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        self.client = Ollama(self.model, f"http://127.0.0.1:{self.server.server_port}", timeout=20)
        return self

    def __exit__(self, *_):
        self.server.shutdown()
        self.server.server_close()

    @staticmethod
    def vector(text):
        """Texts with the same words are near each other. This is no language model: a synonym is not found."""
        found = [0.01] * 64
        for word in re.findall(r"[a-z]{4,}", text.lower()):
            found[sum(word.encode()) % 64] += 1
        return found

    def chats(self):
        return [r for r in self.requests if r["messages"] and r["options"]["num_predict"] > 1]

    def answer(self, body):
        user = body["messages"][-1 if len(body["messages"]) == 1 else 1]["content"]
        stage = stage_of(body, user)
        value = "A page of text." if stage == "reading" else (short_marks(user, body["format"]) if "viva" in body["format"]["properties"] else evaluation(user)) if stage == "evaluator" else code_analysis(user) if stage == "code" else small_answer(stage, user)
        reply = dict(done=True, done_reason="stop", eval_count=900,
                     prompt_eval_count=int(self.ratio * sum(estimate(m["content"]) for m in body["messages"])))
        if stage == "reading" and not self.script.get(stage):
            reply["done_reason"] = "length"  # this fake cannot see. Then the first reading stays
        if self.script.get(stage):
            step = self.script[stage]  # a list is used once each; a function(answer, request text) every time
            changed = step(value, user) if callable(step) else step.pop(0)(value)
            if isinstance(changed, dict) and "_reply" in changed:
                reply.update(changed["_reply"])
            else:
                value = changed
        reply["message"] = dict(role="assistant", content=value if isinstance(value, str) else json.dumps(value))
        return reply
