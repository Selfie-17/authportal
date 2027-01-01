"""A third set of invented web programs, written before the test of web programs was changed for the second one. Used only to measure, never to tune.

Half of the right programs are written the way beginners write them: old tags, inline styles, no semicolons. They have no mistake that a visitor sees."""
CALC_TASK = "Create a calculator page with two number boxes and the buttons Add, Subtract, Multiply and Divide. The result is shown below. Dividing by zero shows \"Cannot divide by zero\"."
CALC = {"calc.html": """<html>
<body>
<h2>Calculator</h2>
<input type="number" id="a">
<input type="number" id="b"><br>
<button onclick="calc('+')">Add</button>
<button onclick="calc('-')">Subtract</button>
<button onclick="calc('*')">Multiply</button>
<button onclick="calc('/')">Divide</button>
<p id="result"></p>
<script>
function calc(op) {
  var x = parseFloat(document.getElementById("a").value);
  var y = parseFloat(document.getElementById("b").value);
  var r;
  if (op == '+') r = x + y;
  else if (op == '-') r = x - y;
  else if (op == '*') r = x * y;
  else {
    if (y == 0) {
      document.getElementById("result").innerHTML = "Cannot divide by zero";
      return;
    }
    r = x / y;
  }
  document.getElementById("result").innerHTML = "Result: " + r;
}
</script>
</body>
</html>"""}
STORE_TASK = "Write a page that keeps notes with localStorage. Save stores the text of the box, Show displays the stored note also after the page was loaded again, and Delete removes it. Without a stored note the page shows \"No note\"."
STORE = {"notes.html": """<!DOCTYPE html>
<html>
<head><title>Notes</title></head>
<body>
<textarea id="note"></textarea><br>
<button id="save">Save</button>
<button id="show">Show</button>
<button id="del">Delete</button>
<div id="out"></div>
<script src="notes.js"></script>
</body>
</html>""", "notes.js": """const box = document.getElementById("note");
const out = document.getElementById("out");
document.getElementById("save").onclick = function () {
  localStorage.setItem("note", box.value);
  out.textContent = "Saved";
};
document.getElementById("show").onclick = function () {
  const note = localStorage.getItem("note");
  if (note === null) {
    out.textContent = "No note";
  } else {
    out.textContent = note;
  }
};
document.getElementById("del").onclick = function () {
  localStorage.removeItem("note");
  out.textContent = "No note";
};"""}
TABS_TASK = "With jQuery, make three tabs. A click on a tab shows its text and hides the other two. The first text is visible when the page opens. The tab that was clicked gets the class active."
TABS = {"tabs.html": """<!DOCTYPE html>
<html>
<head>
<script src="https://code.jquery.com/jquery-3.7.1.min.js"></script>
<style>
.active { background-color: yellow; }
.panel { border: 1px solid gray; }
</style>
</head>
<body>
<button class="tab active" data-panel="#one">HTML</button>
<button class="tab" data-panel="#two">CSS</button>
<button class="tab" data-panel="#three">JS</button>
<div class="panel" id="one">HTML makes the structure.</div>
<div class="panel" id="two">CSS makes the style.</div>
<div class="panel" id="three">JS makes the behaviour.</div>
<script>
$(document).ready(function () {
  $(".panel").hide();
  $("#one").show();
  $(".tab").click(function () {
    $(".tab").removeClass("active");
    $(this).addClass("active");
    $(".panel").hide();
    $($(this).data("panel")).show();
  });
});
</script>
</body>
</html>"""}
FILE_TASK = "Write a Node.js program that writes the text \"Hello Node\" into the file hello.txt, then reads the file and prints its text, and prints \"Error\" with the message when something fails. Use the fs module."
FILE = {"files.js": """const fs = require("fs");
fs.writeFile("hello.txt", "Hello Node", (err) => {
  if (err) {
    console.log("Error " + err.message);
    return;
  }
  fs.readFile("hello.txt", "utf8", (err, data) => {
    if (err) {
      console.log("Error " + err.message);
      return;
    }
    console.log(data);
  });
});"""}
OLD_TASK = "Create a page with a table of three subjects and their marks, a heading in blue in the centre, and an ordered list of two hobbies."
OLD = {"index.html": """<html>
<body bgcolor=white>
<center><h1 style="color:blue">My Marks</h1></center>
<table border=1>
<tr><th>Subject<th>Marks
<tr><td>Maths<td>81
<tr><td>Physics<td>77
<tr><td>English<td>90
</table>
<ol>
<li>Reading
<li>Cricket
</ol>
</body>
</html>"""}
EVEN_TASK = "Write JavaScript that asks for a number with prompt and shows with alert whether it is even or odd. A text that is not a number shows \"Not a number\"."
EVEN = {"even.html": """<html>
<head><title>Even or odd</title></head>
<body>
<script>
let n = prompt("Enter a number")
if (n === null || n.trim() === "" || isNaN(n)) {
  alert("Not a number")
} else if (Number(n) % 2 === 0) {
  alert("Even")
} else {
  alert("Odd")
}
</script>
</body>
</html>"""}
FRESH = {
    "calc right": (CALC_TASK, CALC, None, None, None),
    "calc join": (CALC_TASK, CALC, "calc.html", '  var x = parseFloat(document.getElementById("a").value);\n  var y = parseFloat(document.getElementById("b").value);',
                  '  var x = document.getElementById("a").value;\n  var y = document.getElementById("b").value;'),
    "calc zero": (CALC_TASK, CALC, "calc.html", "    if (y == 0) {", "    if (x == 0) {"),
    "calc minus": (CALC_TASK, CALC, "calc.html", "  else if (op == '-') r = x - y;", "  else if (op == '-') r = y - x;"),
    "notes right": (STORE_TASK, STORE, None, None, None),
    "notes key": (STORE_TASK, STORE, "notes.js", '  localStorage.setItem("note", box.value);', '  localStorage.setItem("notes", box.value);'),
    "notes element": (STORE_TASK, STORE, "notes.js", '  localStorage.setItem("note", box.value);', '  localStorage.setItem("note", box);'),
    "notes null": (STORE_TASK, STORE, "notes.js", "  if (note === null) {", "  if (note === undefined) {"),
    "tabs right": (TABS_TASK, TABS, None, None, None),
    "tabs first": (TABS_TASK, TABS, "tabs.html", '  $("#one").show();', '  $("#two").show();'),
    "tabs this": (TABS_TASK, TABS, "tabs.html", '    $(this).addClass("active");', '    $("this").addClass("active");'),
    "tabs others": (TABS_TASK, TABS, "tabs.html", '    $(".panel").hide();\n    $($(this)', '    $(".panel").show();\n    $($(this)'),
    "file right": (FILE_TASK, FILE, None, None, None),
    "file text": (FILE_TASK, FILE, "files.js", "    console.log(data);", "    console.log(err);"),
    "file name": (FILE_TASK, FILE, "files.js", '  fs.readFile("hello.txt", "utf8", (err, data) => {', '  fs.readFile("helo.txt", "utf8", (err, data) => {'),
    "table right": (OLD_TASK, OLD, None, None, None),
    "even right": (EVEN_TASK, EVEN, None, None, None),
    "even odd": (EVEN_TASK, EVEN, "even.html", "} else if (Number(n) % 2 === 0) {", "} else if (Number(n) % 2 === 1) {"),
}
