"""v0 0.4: LangGraph goes through the steps of a job and of each student. The steps themselves are the functions that 0.3 has already.

What this adds: after each step of a student the result is saved. When the computer stops in the middle, the next run continues with the step
that was open and not with the whole student. And the second look at a mark is a small agent (second_look.py), which is a graph too.

The packages (requirements-v04.txt) live in a folder of their own, because PaddleOCR needs its own versions of some of them. That folder comes last
in the search path, so nothing changes for the other evaluators. Without the folder v0 works as 0.3.
"""
import operator
import os
from pathlib import Path
import sqlite3
import sys
from typing import Annotated, TypedDict

PACKAGES = Path(os.getenv("RGUKT_V04_PACKAGES") or Path.home() / ".local/share/rgukt-v04/site")


def private():
    """LangSmith would send texts of students to a service on the internet. So its settings are taken away before the packages start."""
    for name in [n for n in os.environ if n.startswith(("LANGSMITH_", "LANGCHAIN_"))]:
        del os.environ[name]
    os.environ.update(LANGSMITH_TRACING="false", LANGCHAIN_TRACING_V2="false", LANGGRAPH_STRICT_MSGPACK="true")


def ready():
    """Whether the packages can be used."""
    private()
    if PACKAGES.is_dir() and str(PACKAGES) not in sys.path:
        sys.path.append(str(PACKAGES))
    try:
        import langchain_core.retrievers  # noqa: F401
        import langgraph.checkpoint.sqlite  # noqa: F401
        import langgraph.graph  # noqa: F401
    except ImportError:
        return False
    return True


def line(state, steps):
    """A graph in which the steps {name: function(state)} follow each other."""
    from langgraph.graph import END, START, StateGraph
    graph, before = StateGraph(state), START
    for name, step in steps.items():
        graph.add_node(name, step)
        graph.add_edge(before, name)
        before = name
    graph.add_edge(before, END)
    return graph


# ---- a job ----

class Job(TypedDict):
    done: str


def job(steps):
    """Go through {name: function()} for all students together. Every record is read before the first evaluation, because both need the graphics card."""
    def node(name, step):
        def go(_):
            step()
            return dict(done=name)
        return go
    line(Job, {name: node(name, step) for name, step in steps.items()}).compile().invoke(dict(done=""))


# ---- a student ----

class Progress(TypedDict, total=False):
    files: Annotated[dict, operator.or_]  # the results so far: {name: text}
    state: dict
    uses: list  # where the evaluator used the course knowledge


def steps_of(batch, run):
    return dict(read_files=batch.open, check_programs=batch.check, give_marks=batch.mark, add_hints=batch.advise, build_pages=batch.write)


def student(batch, run, file=None):
    """The steps of one student. file: where the progress is kept until the student is finished. Without it nothing is kept."""
    from langgraph.checkpoint.memory import InMemorySaver
    from langgraph.checkpoint.serde.jsonplus import JsonPlusSerializer
    from langgraph.checkpoint.sqlite import SqliteSaver
    steps, context = steps_of(batch, run), batch.contexts.get(run.sid)
    plain = JsonPlusSerializer(allowed_msgpack_modules=None)  # only plain values are read back, never an object

    def node(step):
        def go(_):
            step(run)
            files = {n: (run.out / n).read_text(encoding="utf-8") for n in batch.results if (run.out / n).is_file()}
            return dict(files=files, state=dict(run.state), uses=[context.left_out, context.uses, context.unknown] if context else [])
        return go
    graph = line(Progress, {name: node(step) for name, step in steps.items()})
    place, base = dict(configurable=dict(thread_id="student")), None
    try:
        if file:
            base = sqlite3.connect(file, check_same_thread=False)
            try:
                saver = SqliteSaver(base, serde=plain)
                app = graph.compile(checkpointer=saver)
                saved = app.get_state(place)
            except Exception:  # a file that is damaged or from another version of the package: start again
                base.close()
                forget(file)
                base = sqlite3.connect(file, check_same_thread=False)
                app = graph.compile(checkpointer=SqliteSaver(base, serde=plain))
                saved = app.get_state(place)
        else:
            app = graph.compile(checkpointer=InMemorySaver(serde=plain))
            saved = app.get_state(place)
        start = dict(files={}, state={}, uses=[])
        if saved.next and saved.values.get("state"):
            start = None
            for name, text in saved.values["files"].items():
                if name in batch.results:
                    (run.out / name).write_text(text, encoding="utf-8")
            run.state.clear()
            run.state.update(saved.values["state"])
            if context and saved.values["uses"]:
                context.left_out, context.uses, context.unknown = saved.values["uses"]
            for name, step in steps.items():
                if name == saved.next[0]:
                    break
                step(run)  # finds its stored result, and the model is not asked again
            batch.resumed(saved.next[0])
        app.invoke(start, place, durability="sync")
    finally:
        if base:
            base.close()


def forget(file):
    for end in ("", "-wal", "-shm", "-journal"):
        Path(f"{file}{end}").unlink(missing_ok=True)
