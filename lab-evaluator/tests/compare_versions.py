"""Two versions of v0 with the same invented class: marks, found and wrongly reported mistakes, requests and seconds.

Run by hand on the computer with the model, when no evaluation of the portal runs:
    python -m tests.compare_versions 0.3 0.4
    LANGSMITH_API_KEY=... python -m tests.compare_versions 0.3 0.4 --langsmith     also shows the results in LangSmith

LangSmith is a service on the internet. Only this invented class is ever sent there: the results are made first, with LangSmith switched off as in
every evaluation, and then the rows of this file are sent.
"""
import collections
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import zipfile

from tests.planted_lists import PROGRAMS
from tests.test_code_reader import text_pdf
from tests.test_portal_run import Engine, FIXTURE

WORK = 42
# DEMO001 wrote everything right. DEMO002 has a mistake in every second program, DEMO003 in the others.
CLASS = {"DEMO001": lambda n: False, "DEMO002": lambda n: n % 2 == 1, "DEMO003": lambda n: n % 2 == 0}


def program(number, planted):
    _, right, (line, wrong) = PROGRAMS[number - 1]
    return right.replace(line, wrong) if planted else right


def export(target):
    """The package of the portal with the invented week and class."""
    with zipfile.ZipFile(FIXTURE) as old:
        files = {n: old.read(n) for n in old.namelist() if "W57" not in n}
    base = next(n for n in files if n.endswith("batch.json")).removesuffix("batch.json")
    batch, manifest, meta = (json.loads(files[n]) for n in (base + "batch.json", "manifest.json", base + "submissions/DEMO001/metadata.json"))
    report = files[base + "submissions/DEMO001/" + meta["report_files"][0]["path"]]
    manual = text_pdf([["Aim: lists and loops in Python", *(f"{n}. {question}" for n, (question, _, _) in enumerate(PROGRAMS, 1))]])
    described = lambda data: dict(size_bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
    batch["manuals"] = [dict(batch["manuals"][0], **described(manual))]
    batch.update(instructions="", week_title="Lists and loops")
    new, row = {base + batch["manuals"][0]["path"]: manual}, batch["students"][0]
    batch["students"] = []
    for place, (sid, planted) in enumerate(CLASS.items()):
        own = dict(json.loads(json.dumps(meta).replace("DEMO001", sid)), handin_id=900 + place)
        own["report_files"], own["code_files"], one = [dict(own["report_files"][0], file_id=5000 + place)], [], meta["code_files"][0]
        new[f"{base}submissions/{sid}/{own['report_files'][0]['path']}"] = report
        for n in range(1, len(PROGRAMS) + 1):
            data = program(n, planted(n)).encode()
            own["code_files"].append(dict(one, file_id=6000 + 100 * place + n, original_filename=f"q{n}.py", path=f"code/q{n}.py", order=n, **described(data)))
            new[f"{base}submissions/{sid}/code/q{n}.py"] = data
        new[f"{base}submissions/{sid}/metadata.json"] = json.dumps(own).encode()
        batch["students"].append(dict(json.loads(json.dumps(row).replace("DEMO001", sid)), **(dict(handin_id=own["handin_id"]) if "handin_id" in row else {})))
    new[base + "batch.json"] = json.dumps(batch).encode()
    manifest["batches"] = [b for b in manifest["batches"] if b["work_id"] == WORK]
    manifest.update(batch_count=1)
    manifest["counts"].update(distinct_students=len(CLASS), submitted=len(CLASS), missing=0, files=1 + len(CLASS) * (len(PROGRAMS) + 1))
    manifest["applied_filters"].update(work_ids=[WORK])
    new["manifest.json"] = json.dumps(manifest).encode()
    with zipfile.ZipFile(target, "w") as out:
        for name, data in new.items():
            out.writestr(name, data)


class Record(Engine):
    settings = {"model": "invented-record"}
    answer = "Aim: To write programs with lists and loops.\nDescription: A for loop visits each element of a list. append() adds an element at the end.\nOutput: shown for three inputs each."


def results(version, client=None, guard=None):
    """[dict(student, marks, found, missed, wrong, requests, seconds, hints)] of one version."""
    import portal_run
    import portal_run_v0 as v0
    from pipeline.ingest import kit_folder, options
    from tests.test_portal_run_v0 import Portal
    portal_run.KIT = kit_folder(v0.KIT)
    portal_run.PROMPTS = portal_run.KIT / "prompts"
    v0.VERSION, rows = version, []
    from pipeline import follow
    follow.use(False)
    with tempfile.TemporaryDirectory() as folder:
        job = Path(folder)
        export(job / "input.zip")
        (job / "config.json").write_text(json.dumps(dict(evaluator="V0", assignments=[dict(workId=WORK, profile="basic_python", manual="", experimentIds=["Week 1"])])))
        v0.run(job, Record, client or v0.OneWindow(options()["model"]), guard or v0.gpu_guard, (lambda: None) if guard else portal_run.wait_for_gpu, Portal(model=""))
        made, times = json.loads((job / "result.json").read_text()), json.loads((job / "timing.json").read_text())
    for result in made["results"]:
        sid, planted = result["studentId"], CLASS[result["studentId"]]
        events = next(s["events"] for s in times["students"] if s["studentId"] == sid)
        row = dict(version=version, student=sid, status=result["status"], seconds=round(sum(e["seconds"] for e in events if e["step"] == "evaluation")),
                   requests=sum(e["step"] == "model" for e in events))
        if result["evaluation"]:
            view = result["evaluation"]["student_view"]
            blamed = {int(q["number"]) for q in view["questions"] if any(m["question"] == q["question"] and m["kind"] != "spelling" for m in view["mistakes"])}
            wrong = {n for n in range(1, len(PROGRAMS) + 1) if planted(n)}
            row.update(marks=view["marks"][0]["total"], found=len(blamed & wrong), missed=len(wrong - blamed), wrong=len(blamed - wrong), hints=result.get("context", {}).get("hints", []))
        rows.append(row)
    return rows


def send(rows, client=None):
    """The results of the invented class to LangSmith, one project for each version."""
    from pipeline.flow import ready
    assert ready() and all(r["student"] in CLASS for r in rows)
    from datetime import datetime, timedelta, timezone
    from langsmith import Client
    client = client or Client()
    for row in rows:
        end = datetime.now(timezone.utc)
        client.create_run(name=row["student"], run_type="chain", project_name=f"rgukt-v{row['version']}-invented", start_time=end - timedelta(seconds=row["seconds"]), end_time=end,
                          inputs=dict(student=row["student"], planted=[n for n in range(1, len(PROGRAMS) + 1) if CLASS[row["student"]](n)]),
                          outputs={k: v for k, v in row.items() if k not in ("student", "version")})
    client.flush()


def main(arguments):
    key, versions = os.environ.get("LANGSMITH_API_KEY"), [a for a in arguments if not a.startswith("-")] or ["0.3", "0.4"]
    if "--langsmith" in arguments and not key:
        sys.exit("Set LANGSMITH_API_KEY first.")
    rows = []
    for version in versions:
        start = time.monotonic()
        rows += results(version)
        for row in rows[-len(CLASS):]:
            print(json.dumps(row))
        print(version, {k: sum(r.get(k, 0) for r in rows[-len(CLASS):]) for k in ("found", "missed", "wrong", "requests")}, round(time.monotonic() - start), "s", flush=True)
    if "--langsmith" in arguments:
        from pipeline.flow import ready
        ready()
        from langsmith import Client
        send(rows, Client(api_key=key, api_url=os.environ.get("LANGSMITH_ENDPOINT") or None))
    return collections.Counter(r["status"] for r in rows)["DRAFT"] != len(rows)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
