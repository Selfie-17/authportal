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
    found = re.search(rf"<{tag}\b[^>]*>\n?(.*?)\n?</{tag}>", text, re.S)
    return found[1] if found else None


def units_in(user):
    code = section(user, "submission") or ""
    return ([(n, "source_file") for n in re.findall(r'^<file name="([^"]+)"', code, re.M)]
            + [(n, "code_cell") for n in re.findall(r'^<cell id="([^"]+)"', code, re.M)])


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


class FakeOllama:
    """script maps a stage to a list of functions(answer) -> answer or reply dict, used once each."""

    def __init__(self, model="fake:1b", script=None, vram=1.0, shrink=None, ratio=.85):
        self.ratio = ratio  # real tokens for each estimated token
        self.model, self.script, self.vram, self.shrink = model, script or {}, vram, shrink
        self.requests, self.active = [], None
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

    def chats(self):
        return [r for r in self.requests if r["messages"] and r["options"]["num_predict"] > 1]

    def answer(self, body):
        user = body["messages"][1]["content"]
        stage = "evaluator" if "<report_transcription>" in user else "code"
        value = evaluation(user) if stage == "evaluator" else code_analysis(user)
        reply = dict(done=True, done_reason="stop", eval_count=900,
                     prompt_eval_count=int(self.ratio * sum(estimate(m["content"]) for m in body["messages"])))
        if self.script.get(stage):
            changed = self.script[stage].pop(0)(value)
            if isinstance(changed, dict) and "_reply" in changed:
                reply.update(changed["_reply"])
            else:
                value = changed
        reply["message"] = dict(role="assistant", content=value if isinstance(value, str) else json.dumps(value))
        return reply
