"""The last set of invented programs for v0 0.2: used once, after everything else was final. {name: (profile, question, files, file, right line, wrong line)}"""
W, J, C, P = "web_technologies_lab", "oop_java_lab", "data_structures_lab", "data_science_python_lab"
COUNTER_TASK = "Write a page with a counter in plain JavaScript. Plus adds 1, Minus subtracts 1 but never goes below 0, and Reset sets it back to 0. The number is red when it is above 10."
COUNTER = {"counter.html": """<!DOCTYPE html>
<html>
<head>
<title>Counter</title>
<style>
.high { color: red; }
</style>
</head>
<body>
<p id="count">0</p>
<button id="plus">Plus</button>
<button id="minus">Minus</button>
<button id="reset">Reset</button>
<script>
let count = 0;
const label = document.getElementById("count");
function draw() {
  label.textContent = count;
  if (count > 10) {
    label.classList.add("high");
  } else {
    label.classList.remove("high");
  }
}
document.getElementById("plus").addEventListener("click", function () {
  count++;
  draw();
});
document.getElementById("minus").addEventListener("click", function () {
  if (count > 0) {
    count--;
  }
  draw();
});
document.getElementById("reset").addEventListener("click", function () {
  count = 0;
  draw();
});
</script>
</body>
</html>"""}
FILTER_TASK = "With jQuery, write a page with a list of five fruits and a text box. While the visitor types, only the fruits that contain the typed text stay visible. Capital and small letters make no difference."
FILTER = {"fruits.html": """<html>
<head>
<title>Fruits</title>
<script src="https://code.jquery.com/jquery-3.6.0.min.js"></script>
</head>
<body>
<input type="text" id="search" placeholder="Search">
<ul id="fruits">
<li>Apple</li>
<li>Banana</li>
<li>Grapes</li>
<li>Mango</li>
<li>Orange</li>
</ul>
<script>
$(function () {
  $("#search").on("keyup", function () {
    var typed = $(this).val().toLowerCase();
    $("#fruits li").each(function () {
      var name = $(this).text().toLowerCase();
      if (name.indexOf(typed) > -1) {
        $(this).show();
      } else {
        $(this).hide();
      }
    });
  });
});
</script>
</body>
</html>"""}
API_TASK = "Write an Express server on port 5000 that keeps a list of books. GET /books gives all books as JSON. GET /books/:id gives one book, or status 404 with the text \"Not found\"."
API = {"index.js": """const express = require("express");
const app = express();
const books = [
  { id: 1, title: "Clean Code" },
  { id: 2, title: "JavaScript Basics" },
  { id: 3, title: "Learning Node" }
];
app.get("/books", (req, res) => {
  res.json(books);
});
app.get("/books/:id", (req, res) => {
  const id = Number(req.params.id);
  const book = books.find((b) => b.id === id);
  if (!book) {
    return res.status(404).send("Not found");
  }
  res.json(book);
});
app.listen(5000, () => {
  console.log("Server on port 5000");
});"""}
GRID_TASK = "Use Bootstrap. Make a page with three cards in one row on a large screen and one card in a row on a phone. Each card has a title, a text and a button."
GRID = {"cards.html": """<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<link href="https://cdn.jsdelivr.net/npm/bootstrap@5.3.0/dist/css/bootstrap.min.css" rel="stylesheet">
</head>
<body>
<div class="container">
<div class="row">
<div class="col-12 col-lg-4"><div class="card"><div class="card-body"><h5 class="card-title">HTML</h5><p class="card-text">Structure</p><a href="#" class="btn btn-primary">Open</a></div></div></div>
<div class="col-12 col-lg-4"><div class="card"><div class="card-body"><h5 class="card-title">CSS</h5><p class="card-text">Style</p><a href="#" class="btn btn-primary">Open</a></div></div></div>
<div class="col-12 col-lg-4"><div class="card"><div class="card-body"><h5 class="card-title">JS</h5><p class="card-text">Behaviour</p><a href="#" class="btn btn-primary">Open</a></div></div></div>
</div>
</div>
</body>
</html>"""}
STUDENT_TASK = "Write a Java program with an abstract class Employee that has a name and an abstract method pay(). Manager gets 50000, Worker gets hours times 200. Print the name and the pay of one manager and of one worker with 40 hours."
STUDENT = {"Main.java": """abstract class Employee {
    protected String name;
    Employee(String name) {
        this.name = name;
    }
    abstract double pay();
}
class Manager extends Employee {
    Manager(String name) {
        super(name);
    }
    double pay() {
        return 50000;
    }
}
class Worker extends Employee {
    private int hours;
    Worker(String name, int hours) {
        super(name);
        this.hours = hours;
    }
    double pay() {
        return hours * 200;
    }
}
public class Main {
    public static void main(String[] args) {
        Employee[] list = { new Manager("Tara"), new Worker("Omar", 40) };
        for (Employee e : list) {
            System.out.println(e.name + " " + e.pay());
        }
    }
}"""}
QUEUE_TASK = "Write a C program for a linear queue of at most 4 integers with insert, delete and display. Insert shows \"Queue full\" and delete shows \"Queue empty\" when nothing can be done. Show it in main."
QUEUE = {"queue.c": """#include <stdio.h>
#define SIZE 4
int q[SIZE], front = 0, rear = 0;

void insert(int x) {
    if (rear == SIZE) {
        printf("Queue full\\n");
        return;
    }
    q[rear++] = x;
}

void delete() {
    if (front == rear) {
        printf("Queue empty\\n");
        return;
    }
    printf("Deleted %d\\n", q[front++]);
}

void display() {
    for (int i = front; i < rear; i++) {
        printf("%d ", q[i]);
    }
    printf("\\n");
}

int main() {
    delete();
    for (int i = 1; i <= 5; i++) {
        insert(i);
    }
    display();
    delete();
    display();
    return 0;
}"""}
GRADE_TASK = "Write a Python program that reads marks from a list and prints for each mark the grade: A from 90, B from 75, C from 50, otherwise F. Then print how many students passed (grade A, B or C). Use [95, 75, 49, 50, 88]."
GRADE = {"grades.py": """marks = [95, 75, 49, 50, 88]
passed = 0
for m in marks:
    if m >= 90:
        grade = "A"
    elif m >= 75:
        grade = "B"
    elif m >= 50:
        grade = "C"
    else:
        grade = "F"
    if grade != "F":
        passed += 1
    print(m, grade)
print("Passed:", passed)"""}
PALINDROME_TASK = "Write a Python function that says whether a text is a palindrome. Spaces and capital letters do not count. Test it with \"Never odd or even\" and \"Hello\"."
PALINDROME = {"pal.py": """def is_palindrome(text):
    clean = text.replace(" ", "").lower()
    return clean == clean[::-1]

print(is_palindrome("Never odd or even"))
print(is_palindrome("Hello"))"""}
FINAL = {
    "web counter right": (W, COUNTER_TASK, COUNTER, None, None, None),
    "web counter limit": (W, COUNTER_TASK, COUNTER, "counter.html", "  if (count > 0) {", "  if (count >= 0) {"),
    "web counter red": (W, COUNTER_TASK, COUNTER, "counter.html", "  if (count > 10) {", "  if (count < 10) {"),
    "web counter reset": (W, COUNTER_TASK, COUNTER, "counter.html", "  count = 0;\n  draw();", "  count == 0;\n  draw();"),
    "web filter right": (W, FILTER_TASK, FILTER, None, None, None),
    "web filter found": (W, FILTER_TASK, FILTER, "fruits.html", "      if (name.indexOf(typed) > -1) {", "      if (name.indexOf(typed) > 0) {"),
    "web filter value": (W, FILTER_TASK, FILTER, "fruits.html", "    var typed = $(this).val().toLowerCase();", "    var typed = $(this).text().toLowerCase();"),
    "web filter case": (W, FILTER_TASK, FILTER, "fruits.html", "      var name = $(this).text().toLowerCase();", "      var name = $(this).text();"),
    "web books right": (W, API_TASK, API, None, None, None),
    "web books number": (W, API_TASK, API, "index.js", "  const id = Number(req.params.id);", "  const id = req.params.id;"),
    "web books missing": (W, API_TASK, API, "index.js", "  if (!book) {", "  if (book) {"),
    "web books find": (W, API_TASK, API, "index.js", "  const book = books.find((b) => b.id === id);", "  const book = books.filter((b) => b.id === id);"),
    "web cards right": (W, GRID_TASK, GRID, None, None, None),
    "java pay right": (J, STUDENT_TASK, STUDENT, None, None, None),
    "java pay hours": (J, STUDENT_TASK, STUDENT, "Main.java", "        this.hours = hours;", "        hours = hours;"),
    "java pay rate": (J, STUDENT_TASK, STUDENT, "Main.java", "        return hours * 200;", "        return hours + 200;"),
    "java pay super": (J, STUDENT_TASK, STUDENT, "Main.java", "        this.name = name;", "        name = this.name;"),
    "c queue right": (C, QUEUE_TASK, QUEUE, None, None, None),
    "c queue full": (C, QUEUE_TASK, QUEUE, "queue.c", "    if (rear == SIZE) {", "    if (rear == SIZE - 1) {"),
    "c queue delete": (C, QUEUE_TASK, QUEUE, "queue.c", '    printf("Deleted %d\\n", q[front++]);', '    printf("Deleted %d\\n", q[--rear]);'),
    "c queue show": (C, QUEUE_TASK, QUEUE, "queue.c", "    for (int i = front; i < rear; i++) {", "    for (int i = 0; i < rear; i++) {"),
    "python grades right": (P, GRADE_TASK, GRADE, None, None, None),
    "python grades edge": (P, GRADE_TASK, GRADE, "grades.py", "    elif m >= 75:", "    elif m > 75:"),
    "python grades count": (P, GRADE_TASK, GRADE, "grades.py", '    if grade != "F":', '    if grade == "F":'),
    "python palindrome right": (P, PALINDROME_TASK, PALINDROME, None, None, None),
    "python palindrome case": (P, PALINDROME_TASK, PALINDROME, "pal.py", '    clean = text.replace(" ", "").lower()', '    clean = text.replace(" ", "")'),
    "python palindrome turn": (P, PALINDROME_TASK, PALINDROME, "pal.py", "    return clean == clean[::-1]", "    return clean == clean[::1]"),
}
