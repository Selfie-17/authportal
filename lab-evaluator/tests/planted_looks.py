"""Claims about invented web programs, for the second look alone: python -m tests.planted_looks [URL]. A true claim must be confirmed, a false one refuted."""
import sys

from tests.planted_web import CSS, FORM, FORM_TASK, HTML, JS, LIST, NODE, NODE_TASK, REGISTER, SERVER, TASK

GOALS = {TASK: "A to-do list: Add adds the text, an empty text shows a red message, Clear removes all items.",
         FORM_TASK: "A form that is checked before it is sent: nothing empty, password of 6 or more, age of 18 or more.",
         NODE_TASK: "A server on port 3000: / gives Welcome, /about gives About us, everything else 404."}
# (question, files, file, line of the student, line of the checker). TRUE: the student's line was planted. FALSE: the student's line is right
FALSE = [
    (TASK, LIST, "app.js", '    $("#list").empty();', '    $("#list").html("");'), (TASK, LIST, "app.js", '    $("#msg").text("");', '    $("#msg").hide();'),
    (TASK, LIST, "app.js", '    if (text === "") {', "    if (text.length === 0) {"), (TASK, LIST, "app.js", '    $("#list").append("<li>" + text + "</li>");', '    $("#list").prepend("<li>" + text + "</li>");'),
    (TASK, LIST, "style.css", "#box { width: 300px; margin: auto; }", "#box { width: 400px; margin: 0 auto; }"), (TASK, LIST, "index.html", '    <input type="text" id="task">', '    <input type="text" id="task" required>'),
    (TASK, LIST, "app.js", "$(document).ready(function () {", "$(function () {"), (TASK, LIST, "app.js", '    $("#task").val("");', '    $("#task").val("").focus();'),
    (FORM_TASK, REGISTER, "form.html", "  if (Number(f.age.value) < 18) {", "  if (parseInt(f.age.value) <= 17) {"), (FORM_TASK, REGISTER, "form.html", '    alert("Password is too short");', '    alert("Password must have at least 6 characters");'),
    (FORM_TASK, REGISTER, "form.html", '  var f = document.forms["reg"];', "  var f = document.reg;"), (FORM_TASK, REGISTER, "form.html", '<input type="submit" value="Register">', '<button type="submit">Register</button>'),
    (NODE_TASK, SERVER, "server.js", '  res.setHeader("Content-Type", "text/plain");', '  res.writeHead(200, { "Content-Type": "text/html" });'), (NODE_TASK, SERVER, "server.js", '    res.end("Welcome");', '    res.write("Welcome"); res.end();'),
]
TRUE = [
    (TASK, LIST, "app.js", '    if (text !== "") {', '    if (text === "") {'), (TASK, LIST, "app.js", '    $("#list").hide();', '    $("#list").empty();'),
    (TASK, LIST, "app.js", "    var text = $(\"#task\").text().trim();", "    var text = $(\"#task\").val().trim();"), (TASK, LIST, "style.css", "#msg { colour: red; }", "#msg { color: red; }"),
    (TASK, LIST, "app.js", '  $("#clear").change(function () {', '  $("#clear").click(function () {'), (TASK, LIST, "app.js", '    $("#list").append("<li>" + task + "</li>");', '    $("#list").append("<li>" + text + "</li>");'),
    (FORM_TASK, REGISTER, "form.html", "  if (Number(f.age.value) > 18) {", "  if (Number(f.age.value) < 18) {"), (FORM_TASK, REGISTER, "form.html", "  if (f.pass.length < 6) {", "  if (f.pass.value.length < 6) {"),
    (FORM_TASK, REGISTER, "form.html", "  if (f.pass.value.length < 8) {", "  if (f.pass.value.length < 6) {"), (NODE_TASK, SERVER, "server.js", "    res.statusCode = 200;", "    res.statusCode = 404;"),
    (NODE_TASK, SERVER, "server.js", '  } else if (req.url === "about") {', '  } else if (req.url === "/about") {'), (NODE_TASK, SERVER, "server.js", "server.listen(8080, () => console.log(\"Running on port 3000\"));", "server.listen(3000, () => console.log(\"Running on port 3000\"));"),
]


def main():
    from pipeline import one_look as O, web_facts as W
    from pipeline.feedback import squeezed
    from pipeline.ingest import options
    from pipeline.llm import Ollama
    client, right = Ollama(options()["model"], *sys.argv[1:2]), {True: 0, False: 0}
    for true, claims in ((True, TRUE), (False, FALSE)):
        for n, (task, files, file, wrote, correct) in enumerate(claims):
            files, line = dict(files), correct if true else wrote
            assert files[file].count(line) == 1, (file, line)
            files[file] = files[file].replace(line, wrote)
            text = "\n\n".join(f"{k}\n{v}" for k, v in files.items())
            hidden, listed, mine = O.versions([dict(wrote=wrote, correct=correct)], text)
            looks = O.joint(client, "web_look", dict(text=task), dict(goal=GOALS[task], hard_cases=[]), hidden, listed, "\n".join(W.facts(files)), lambda s: lambda e: None,
                            lambda c, first=False: None, "versions")
            other = "b" if mine[1] == "a" else "a"
            said = bool(looks) and not looks[1][f"{mine[1]}_works"] and looks[1][f"{other}_works"]
            right[true] += said == true
            if said != true:
                print("wrong", "true claim refuted" if true else "false claim confirmed", n, squeezed(wrote)[:50], "|", {k: v for k, v in (looks or {}).get(1, {}).items() if k != "id"}, flush=True)
    print(f"true claims confirmed {right[True]} of {len(TRUE)}, false claims refuted {right[False]} of {len(FALSE)}")


if __name__ == "__main__":
    main()
