"""Invented web, Java and Python programs with known mistakes, to compare the program tests of v0 0.1 and 0.2 on the real model.

    python -m tests.planted_web old|new OUTPUT.json [case ...]      needs the GPU and Ollama

Every case is one program. A right program must stay without a mistake, and a planted mistake must be found.
"""
import json
from pathlib import Path
import sys
import time

TASK = ("Create a web page with a to-do list. A text box and an Add button add an item to the list. An empty text must show the message "
        "\"Enter a task\". A Clear button removes all items. Use jQuery and an external style sheet that shows the message in red.")
HTML = """<!DOCTYPE html>
<html>
<head>
  <title>My tasks</title>
  <link rel="stylesheet" href="style.css">
  <script src="https://code.jquery.com/jquery-3.7.1.min.js"></script>
</head>
<body>
  <h1>My tasks</h1>
  <div id="box">
    <input type="text" id="task">
    <button id="add">Add</button>
    <button id="clear">Clear</button>
    <p id="msg"></p>
    <ul id="list"></ul>
  </div>
  <script src="app.js"></script>
</body>
</html>"""
CSS = """body { font-family: Arial; background-color: #f4f4f4; }
#box { width: 300px; margin: auto; }
#msg { color: red; }"""
JS = """$(document).ready(function () {
  $("#add").click(function () {
    var text = $("#task").val().trim();
    if (text === "") {
      $("#msg").text("Enter a task");
      return;
    }
    $("#msg").text("");
    $("#list").append("<li>" + text + "</li>");
    $("#task").val("");
  });
  $("#clear").click(function () {
    $("#list").empty();
  });
});"""
FORM_TASK = ("Create a registration form with name, e-mail, password and age. Validate it with JavaScript when it is submitted: no field may be empty, the "
             "password has at least 6 characters, and the age is at least 18. Show an alert for each problem, and do not submit a wrong form.")
FORM = """<html>
<body>
<h2>Register</h2>
<form name="reg" action="done.html" onsubmit="return check()">
Name: <input type="text" name="uname"><br>
Email: <input type="email" name="mail"><br>
Password: <input type="password" name="pass"><br>
Age: <input type="number" name="age"><br>
<input type="submit" value="Register">
</form>
<script>
function check() {
  var f = document.forms["reg"];
  if (f.uname.value == "" || f.mail.value == "" || f.pass.value == "" || f.age.value == "") {
    alert("Please fill all fields");
    return false;
  }
  if (f.pass.value.length < 6) {
    alert("Password is too short");
    return false;
  }
  if (Number(f.age.value) < 18) {
    alert("You must be 18 or older");
    return false;
  }
  return true;
}
</script>
</body>
</html>"""
NODE_TASK = ("Write a Node.js program with the http module that listens on port 3000. The address / answers with \"Welcome\", /about answers with "
             "\"About us\", and every other address answers with the status 404 and the text \"Page not found\".")
NODE = """const http = require("http");
const server = http.createServer((req, res) => {
  res.setHeader("Content-Type", "text/plain");
  if (req.url === "/") {
    res.end("Welcome");
  } else if (req.url === "/about") {
    res.end("About us");
  } else {
    res.statusCode = 404;
    res.end("Page not found");
  }
});
server.listen(3000, () => console.log("Running on port 3000"));"""
LIST, REGISTER, SERVER = {"index.html": HTML, "style.css": CSS, "app.js": JS}, {"form.html": FORM}, {"server.js": NODE}
# name: (question, files, file with the mistake, right line, wrong line). None: the program is right
WEB = {
    "list right": (TASK, LIST, None, None, None),
    "list selector": (TASK, LIST, "app.js", '    $("#list").append("<li>" + text + "</li>");', '    $("#lists").append("<li>" + text + "</li>");'),
    "list no jquery": (TASK, LIST, "index.html", '  <script src="https://code.jquery.com/jquery-3.7.1.min.js"></script>', "  <script></script>"),
    "list condition": (TASK, LIST, "app.js", '    if (text === "") {', '    if (text !== "") {'),
    "list brace": (TASK, LIST, "app.js", '    $("#list").empty();\n  });', '    $("#list").empty();\n  }'),
    "list color": (TASK, LIST, "style.css", "#msg { color: red; }", ".msg { color: red; }"),
    "form right": (FORM_TASK, REGISTER, None, None, None),
    "form no return": (FORM_TASK, REGISTER, "form.html", '<form name="reg" action="done.html" onsubmit="return check()">',
                       '<form name="reg" action="done.html" onsubmit="check()">'),
    "form age": (FORM_TASK, REGISTER, "form.html", "  if (Number(f.age.value) < 18) {", "  if (Number(f.age.value) > 18) {"),
    "form length": (FORM_TASK, REGISTER, "form.html", "  if (f.pass.value.length < 6) {", "  if (f.pass.length < 6) {"),
    "form name": (FORM_TASK, REGISTER, "form.html", '  var f = document.forms["reg"];', '  var f = document.forms["register"];'),
    "server right": (NODE_TASK, SERVER, None, None, None),
    "server status": (NODE_TASK, SERVER, "server.js", "    res.statusCode = 404;", "    res.statusCode = 200;"),
    "server route": (NODE_TASK, SERVER, "server.js", '  } else if (req.url === "/about") {', '  } else if (req.url === "about") {'),
}

# A second set, written before the prompts were changed for the first one and used only at the end.
SLIDE_TASK = ("Create an image slider with plain JavaScript. The page shows one of four pictures. The buttons Next and Previous change the picture, after the "
              "last picture comes the first one again, and the picture also changes by itself every 3 seconds.")
SLIDE_HTML = """<!DOCTYPE html>
<html>
<head><title>Slider</title></head>
<body>
<img id="pic" src="img1.jpg" width="400">
<br>
<button id="prev">Previous</button>
<button id="next">Next</button>
<script src="slider.js"></script>
</body>
</html>"""
SLIDE_JS = """const pics = ["img1.jpg", "img2.jpg", "img3.jpg", "img4.jpg"];
let i = 0;
const pic = document.getElementById("pic");
function show() {
  pic.src = pics[i];
}
function next() {
  i++;
  if (i >= pics.length) {
    i = 0;
  }
  show();
}
function prev() {
  i--;
  if (i < 0) {
    i = pics.length - 1;
  }
  show();
}
document.getElementById("next").addEventListener("click", next);
document.getElementById("prev").addEventListener("click", prev);
setInterval(next, 3000);"""
MENU_TASK = ("Create a page with a horizontal navigation bar of four links with HTML and CSS only. A link gets another background colour when the mouse is over "
             "it. On a screen of at most 600 pixels the links stand below each other.")
MENU_HTML = """<!DOCTYPE html>
<html>
<head>
<link rel="stylesheet" href="menu.css">
</head>
<body>
<ul class="menu">
<li><a href="home.html">Home</a></li>
<li><a href="notes.html">Notes</a></li>
<li><a href="labs.html">Labs</a></li>
<li><a href="contact.html">Contact</a></li>
</ul>
</body>
</html>"""
MENU_CSS = """.menu {
  display: flex;
  list-style: none;
  background-color: navy;
}
.menu a {
  display: block;
  padding: 12px;
  color: white;
}
.menu a:hover {
  background-color: orange;
}
@media (max-width: 600px) {
  .menu {
    flex-direction: column;
  }
}"""
POST_TASK = ("Write an Express server on port 4000. GET / shows a form with a field for a name. The form is sent with POST to /greet, and the answer is "
             "\"Hello\" followed by the name.")
POST = """const express = require("express");
const app = express();
app.use(express.urlencoded({ extended: true }));
app.get("/", (req, res) => {
  res.send('<form method="post" action="/greet"><input name="user"><button>Send</button></form>');
});
app.post("/greet", (req, res) => {
  res.send("Hello " + req.body.user);
});
app.listen(4000);"""
SLIDER, MENU, SERVE = {"slider.html": SLIDE_HTML, "slider.js": SLIDE_JS}, {"menu.html": MENU_HTML, "menu.css": MENU_CSS}, {"app.js": POST}
HELD = {
    "slider right": (SLIDE_TASK, SLIDER, None, None, None),
    "slider end": (SLIDE_TASK, SLIDER, "slider.js", "  if (i >= pics.length) {", "  if (i > pics.length) {"),
    "slider event": (SLIDE_TASK, SLIDER, "slider.js", 'document.getElementById("next").addEventListener("click", next);',
                     'document.getElementById("next").addEventListener("onclick", next);'),
    "slider timer": (SLIDE_TASK, SLIDER, "slider.js", "setInterval(next, 3000);", "setInterval(next(), 3000);"),
    "slider id": (SLIDE_TASK, SLIDER, "slider.js", 'const pic = document.getElementById("pic");', 'const pic = document.getElementById("#pic");'),
    "menu right": (MENU_TASK, MENU, None, None, None),
    "menu hover": (MENU_TASK, MENU, "menu.css", ".menu a:hover {", ".menu a.hover {"),
    "menu width": (MENU_TASK, MENU, "menu.css", "@media (max-width: 600px) {", "@media (min-width: 600px) {"),
    "menu tag": (MENU_TASK, MENU, "menu.html", "</ul>", ""),
    "post right": (POST_TASK, SERVE, None, None, None),
    "post body": (POST_TASK, SERVE, "app.js", "app.use(express.urlencoded({ extended: true }));", "app.use(express.static(\"public\"));"),
    "post field": (POST_TASK, SERVE, "app.js", '  res.send("Hello " + req.body.user);', '  res.send("Hello " + req.body.name);'),
    "post method": (POST_TASK, SERVE, "app.js", 'app.post("/greet", (req, res) => {', 'app.get("/greet", (req, res) => {'),
}


def cases():
    """{name: (profile, question, files or record text, place, wrong line or None, right line)}"""
    from tests import planted as P
    from tests.planted_fresh import FRESH
    found = {}
    for name, (task, files, file, right, wrong) in {**{"web " + n: c for n, c in WEB.items()}, **{"held " + n: c for n, c in HELD.items()}, **{"fresh " + n: c for n, c in FRESH.items()}}.items():
        files = dict(files)
        if file:
            assert files[file].count(right) == 1, name
            files[file] = files[file].replace(right, wrong)
        found[name] = ("web_technologies_lab", task, files, "upload", (wrong or right) if right else None, right)  # a line that is gone is a mistake too
    from tests.planted_fresh_more import FRESH as MORE
    from tests.planted_final import FINAL
    from tests.planted_check import CHECK
    from tests.planted_last import LAST
    from tests.planted_new import NEW
    for name, (profile, task, files, file, right, wrong) in {**{"final " + n: c for n, c in FINAL.items()}, **{"last " + n: c for n, c in LAST.items()}, **{"check " + n: c for n, c in CHECK.items()}, **{"new " + n: c for n, c in NEW.items()}}.items():
        assert not right or files[file].count(right) == 1, name
        found[name] = (profile, task, {n: t.replace(right, wrong) if n == file else t for n, t in files.items()}, "upload", wrong, right)
    for name, (profile, task, file, code, right, wrong) in MORE.items():
        assert not right or code.count(right) == 1, name
        found["more " + name] = (profile, task, {file: code.replace(right, wrong) if right else code}, "upload", (wrong or right) if right else None, right)
    for name, right, wrong in (("right", None, None), *((n, p[2], p[3]) for n, p in P.JAVA.items()), (
            "withdraw does not check", "        if (amount <= balance) {", "        if (amount >= 0) {")):
        code = "\n".join(P.JAVA_WORK[1][1])
        found["java " + name] = ("oop_java_lab", P.JAVA_TEXT, {"Main.java": code.replace(right, wrong) if right else code}, "upload", wrong, right)
    for work, plan in ((P.WORK, P.SEVEN), (P.WORK, P.OTHER), (P.FRESH_WORK, P.FRESH)):
        for name, planted_ in plan.items():
            planted_ = planted_ if len(planted_) == 6 else ("record", *planted_)
            _, n, right, wrong, *_ = planted_
            if "word" in name or "SyntaxError" in str(planted_[-1]):
                continue  # Python itself finds these, without a model
            found["python " + name] = ("data_science_python_lab", work[n][0], "\n".join(wrong if r == right else r for r in work[n][1]), "record", wrong, right)
    for n in (5, 9, 11):
        found[f"python right {n}"] = ("data_science_python_lab", P.WORK[n][0], "\n".join(P.WORK[n][1]), "record", None, None)
    for n in (6, 8, 10):
        found[f"python right week 2 {n}"] = ("data_science_python_lab", P.FRESH_WORK[n][0], "\n".join(P.FRESH_WORK[n][1]), "record", None, None)
    return found


def run(which, client, names=None, progress=print):
    """[one row for each case]. The goal of a question is worked out once, as in a real week."""
    from pipeline import feedback as F, one_look
    from pipeline.ingest import V21, V22, kit_folder, load_json, read
    from pipeline.submission import Submission
    kit = kit_folder("v2.2")
    schemas = {f"{n}_schema": load_json(read(kit / f"{n}_schema.json")) for n in (*V21, *V22)}
    tester, goals, rows = {"old": F.test_program, "new": one_look.tester}[which], {}, []
    for name, (profile, task, work, place, wrong, right) in cases().items():
        if names and name not in names:
            continue
        prompts = {n: read(kit / "prompts" / profile / f"{n}.md").decode() for n in (*V21, *V22)}
        submission = Submission()
        for file, text in (work.items() if place == "upload" else ()):
            submission.add_file(file, text)
        transcription = dict(sections=[dict(section_id="R1", pages=[1], text=work if place == "record" else "Aim: see the file.")])
        sources = F.Sources(submission, transcription, profile)
        question = dict(id="Q1", number="1", text=task, about=[])
        calls, start = [], time.monotonic()

        def log(stage):
            return lambda entry: calls.append(dict(entry, stage=stage))

        def guard(client, first=False):
            return None
        if task not in goals:
            goals.update({task: F.goals_for(client, prompts, schemas, [task], [question], {}, log, guard)["Q1"]})
            if which == "new":
                goals[task] = one_look.sure_goal(goals[task], task)
        calls.clear()
        q = dict(question="Q1", record_pages=[1], cells=[], files=list(submission.files))
        start = time.monotonic()
        mistakes, held, unclear = tester(client, prompts, schemas, question, goals[task], place, q, sources, "python" in profile, log, guard)
        proven = [m for m in mistakes if m.get("real") is not False and not m.get("unproven") and m["kind"] != "spelling"]
        hit = [m for m in proven if wrong and any(F.squeezed(r) in F.squeezed(wrong) or F.squeezed(wrong) in F.squeezed(r) for r in F.quoted(m["wrote"]))]
        rows.append(dict(name=name, planted=bool(wrong), found=bool(hit), elsewhere=len(proven) - len(hit), unclear=bool(unclear), claimed=len(mistakes) + len(held),
                         calls=len(calls), repeats=sum(c["attempt"] > 0 for c in calls), seconds=round(time.monotonic() - start, 1),
                         tokens=sum(c.get("eval_count") or 0 for c in calls),
                         proven=[[m["wrote"], m["correct"]] for m in proven], refuted=[[m["wrote"], m["correct"]] for m in mistakes if m not in proven]))
        progress(which, *(f"{k}={v}" for k, v in rows[-1].items() if k not in ("proven", "refuted")), flush=True)
    return rows


if __name__ == "__main__":
    from pipeline.ingest import options
    from pipeline.llm import Ollama
    rows_ = run(sys.argv[1], Ollama(options()["model"], *([url] if (url := next((a for a in sys.argv if a.startswith("http")), None)) else [])),
                [a for a in sys.argv[3:] if not a.startswith("http")])
    Path(sys.argv[2]).write_text(json.dumps(rows_, indent=1))
