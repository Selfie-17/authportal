"""Invented programs written after the last change of the 0.2 rules, and run once with each version. No rule was changed because of them.
{name: (profile, question, files, file, right line, wrong line)}"""
from tests.planted_check import C, J, P, W, page

CITY_TASK = "Write a page with a list of five cities and a search box. While the user types, only the cities that contain the typed text are shown. Big and small letters do not matter."
CITY = {"cities.html": page('<input id="search" placeholder="Search">\n<ul id="cities">\n<li>Delhi</li>\n<li>Mumbai</li>\n<li>Chennai</li>\n<li>Kolkata</li>\n<li>Nagpur</li>\n</ul>', """const box = document.getElementById("search");
box.addEventListener("input", function () {
  const text = box.value.toLowerCase();
  const items = document.querySelectorAll("#cities li");
  items.forEach(function (item) {
    const name = item.textContent.toLowerCase();
    if (name.includes(text)) {
      item.style.display = "";
    } else {
      item.style.display = "none";
    }
  });
});""")}
PASS_TASK = "Write a page with a password box and a checkbox \"Show password\". The password can be read only while the checkbox is ticked."
PASS = {"login.html": page('<input type="password" id="pass">\n<label><input type="checkbox" id="see"> Show password</label>', """const pass = document.getElementById("pass");
const see = document.getElementById("see");
see.addEventListener("change", function () {
  pass.type = see.checked ? "text" : "password";
});""")}
MARKS_TASK = "Write a page with a table of three subjects and their marks (70, 80 and 90). Under the table the script shows the total and the average of the marks."
MARKS = {"marks.html": page('<table border="1">\n<tr><th>Subject</th><th>Marks</th></tr>\n<tr><td>Maths</td><td class="mark">70</td></tr>\n<tr><td>Physics</td><td class="mark">80</td></tr>\n<tr><td>English</td><td class="mark">90</td></tr>\n</table>\n<p id="total"></p>\n<p id="average"></p>', """const cells = document.querySelectorAll(".mark");
let total = 0;
for (let i = 0; i < cells.length; i++) {
  total += Number(cells[i].textContent);
}
document.getElementById("total").textContent = "Total: " + total;
document.getElementById("average").textContent = "Average: " + total / cells.length;""")}
GRID_TASK = "Write a page with six cards in a grid of three columns. On screens up to 700 pixels wide the cards stand in one column."
GRID = {"grid.html": '<!DOCTYPE html>\n<html>\n<head>\n<title>Cards</title>\n<meta name="viewport" content="width=device-width, initial-scale=1">\n<link rel="stylesheet" href="grid.css">\n</head>\n<body>\n<div class="cards">\n' + "".join(f'<div class="card">Card {i}</div>\n' for i in range(1, 7)) + "</div>\n</body>\n</html>",
        "grid.css": ".cards {\n  display: grid;\n  grid-template-columns: repeat(3, 1fr);\n  gap: 12px;\n}\n.card {\n  padding: 20px;\n  background: lightblue;\n}\n@media (max-width: 700px) {\n  .cards {\n    grid-template-columns: 1fr;\n  }\n}"}
FAQ_TASK = "With jQuery, write a page with three questions. All answers are hidden at first. A click on a question opens its own answer and closes the other answers."
FAQ = {"faq.html": page('<h3 class="ask">What is HTML?</h3>\n<p class="answer">A markup language.</p>\n<h3 class="ask">What is CSS?</h3>\n<p class="answer">A style language.</p>\n<h3 class="ask">What is jQuery?</h3>\n<p class="answer">A JavaScript library.</p>', """$(document).ready(function () {
  $(".answer").hide();
  $(".ask").click(function () {
    $(".answer").slideUp();
    $(this).next(".answer").slideDown();
  });
});""", '<script src="https://code.jquery.com/jquery-3.6.0.min.js"></script>\n')}
SITE_TASK = "Write a Node.js server on port 3000 without a framework. / answers \"Home\", /about answers \"About us\", and every other address answers \"Page not found\" with the status 404."
SITE = {"server.js": """const http = require("http");
const server = http.createServer(function (req, res) {
  if (req.url === "/") {
    res.writeHead(200, { "Content-Type": "text/plain" });
    res.end("Home");
  } else if (req.url === "/about") {
    res.writeHead(200, { "Content-Type": "text/plain" });
    res.end("About us");
  } else {
    res.writeHead(404, { "Content-Type": "text/plain" });
    res.end("Page not found");
  }
});
server.listen(3000);"""}
JSON_TASK = "Write a Node.js program that reads students.json with the fs module and prints the names of all students with more than 60 marks."
JSON = {"students.json": '[\n  { "name": "Tara", "marks": 75 },\n  { "name": "Ravi", "marks": 60 },\n  { "name": "Nila", "marks": 82 }\n]', "pass.js": """const fs = require("fs");
fs.readFile("students.json", "utf8", function (err, data) {
  if (err) {
    console.log("The file cannot be read");
    return;
  }
  const students = JSON.parse(data);
  for (const s of students) {
    if (s.marks > 60) {
      console.log(s.name);
    }
  }
});"""}
RADIO_TASK = "Write a form with a name box and two radio buttons Male and Female, of which only one can be chosen. Submit shows an alert \"Choose a gender\" when none is chosen and does not send the form."
RADIO = {"join.html": page('<form id="join" action="done.html">\n<input name="user">\n<input type="radio" name="gender" value="m"> Male\n<input type="radio" name="gender" value="f"> Female\n<button>Submit</button>\n</form>', """document.getElementById("join").addEventListener("submit", function (event) {
  const chosen = document.querySelector('input[name="gender"]:checked');
  if (chosen === null) {
    alert("Choose a gender");
    event.preventDefault();
  }
});""")}
STACK_TASK = "Write a Java class Stack for three whole numbers in an array with push and pop. push prints \"Stack is full\" and pop prints \"Stack is empty\" when needed. Push 1, 2, 3 and 4, then pop four times and print each number."
STACK = {"Main.java": """class Stack {
    private int[] data = new int[3];
    private int top = -1;
    void push(int value) {
        if (top == data.length - 1) {
            System.out.println("Stack is full");
            return;
        }
        data[++top] = value;
    }
    void pop() {
        if (top == -1) {
            System.out.println("Stack is empty");
            return;
        }
        System.out.println(data[top--]);
    }
}
public class Main {
    public static void main(String[] args) {
        Stack s = new Stack();
        for (int i = 1; i <= 4; i++) {
            s.push(i);
        }
        for (int i = 1; i <= 4; i++) {
            s.pop();
        }
    }
}"""}
SHAPE_TASK = "Write a Java interface Shape with area() and perimeter(). The classes Square and Rectangle implement it. Print the area and the perimeter of a square with side 4 and of a rectangle 3 by 5."
SHAPE = {"Main.java": """interface Shape {
    int area();
    int perimeter();
}
class Square implements Shape {
    int side;
    Square(int side) { this.side = side; }
    public int area() { return side * side; }
    public int perimeter() { return 4 * side; }
}
class Rectangle implements Shape {
    int a, b;
    Rectangle(int a, int b) { this.a = a; this.b = b; }
    public int area() { return a * b; }
    public int perimeter() { return 2 * (a + b); }
}
public class Main {
    public static void main(String[] args) {
        Shape[] shapes = { new Square(4), new Rectangle(3, 5) };
        for (Shape s : shapes) {
            System.out.println(s.area() + " " + s.perimeter());
        }
    }
}"""}
TURN_TASK = "Write a C program that reverses a word in its own array, without a second array, and prints it. Use the word \"stream\"."
TURN = {"turn.c": """#include <stdio.h>
#include <string.h>

int main() {
    char word[] = "stream";
    int i = 0;
    int j = strlen(word) - 1;
    while (i < j) {
        char t = word[i];
        word[i] = word[j];
        word[j] = t;
        i++;
        j--;
    }
    printf("%s\\n", word);
    return 0;
}"""}
SWAP_TASK = "Write a Python function transpose(m) that returns the transpose of a matrix. Print it for [[1, 2, 3], [4, 5, 6]]."
SWAP = {"transpose.py": """def transpose(m):
    result = []
    for j in range(len(m[0])):
        row = []
        for i in range(len(m)):
            row.append(m[i][j])
        result.append(row)
    return result


print(transpose([[1, 2, 3], [4, 5, 6]]))"""}
NEW = {
    "web city right": (W, CITY_TASK, CITY, None, None, None),
    "web city letters": (W, CITY_TASK, CITY, "cities.html", "    const name = item.textContent.toLowerCase();", "    const name = item.textContent;"),
    "web city turned": (W, CITY_TASK, CITY, "cities.html", "    if (name.includes(text)) {", "    if (!name.includes(text)) {"),
    "web pass right": (W, PASS_TASK, PASS, None, None, None),
    "web pass turned": (W, PASS_TASK, PASS, "login.html", '  pass.type = see.checked ? "text" : "password";', '  pass.type = see.checked ? "password" : "text";'),
    "web marks right": (W, MARKS_TASK, MARKS, None, None, None),
    "web marks join": (W, MARKS_TASK, MARKS, "marks.html", "  total += Number(cells[i].textContent);", "  total += cells[i].textContent;"),
    "web marks start": (W, MARKS_TASK, MARKS, "marks.html", "for (let i = 0; i < cells.length; i++) {", "for (let i = 1; i < cells.length; i++) {"),
    "web grid right": (W, GRID_TASK, GRID, None, None, None),
    "web grid wide": (W, GRID_TASK, GRID, "grid.css", "@media (max-width: 700px) {", "@media (min-width: 700px) {"),
    "web faq right": (W, FAQ_TASK, FAQ, None, None, None),
    "web faq all": (W, FAQ_TASK, FAQ, "faq.html", '    $(this).next(".answer").slideDown();', '    $(".answer").slideDown();'),
    "web site right": (W, SITE_TASK, SITE, None, None, None),
    "web site slash": (W, SITE_TASK, SITE, "server.js", '  } else if (req.url === "/about") {', '  } else if (req.url === "about") {'),
    "web json right": (W, JSON_TASK, JSON, None, None, None),
    "web json text": (W, JSON_TASK, JSON, "pass.js", "  const students = JSON.parse(data);", "  const students = data;"),
    "web radio right": (W, RADIO_TASK, RADIO, None, None, None),
    "web radio name": (W, RADIO_TASK, RADIO, "join.html", '<input type="radio" name="gender" value="f"> Female', '<input type="radio" name="gender2" value="f"> Female'),
    "java stack right": (J, STACK_TASK, STACK, None, None, None),
    "java stack full": (J, STACK_TASK, STACK, "Main.java", "        if (top == data.length - 1) {", "        if (top == data.length) {"),
    "java shape right": (J, SHAPE_TASK, SHAPE, None, None, None),
    "java shape edge": (J, SHAPE_TASK, SHAPE, "Main.java", "    public int perimeter() { return 2 * (a + b); }", "    public int perimeter() { return a + b; }"),
    "c turn right": (C, TURN_TASK, TURN, None, None, None),
    "c turn end": (C, TURN_TASK, TURN, "turn.c", "    int j = strlen(word) - 1;", "    int j = strlen(word);"),
    "python swap right": (P, SWAP_TASK, SWAP, None, None, None),
    "python swap index": (P, SWAP_TASK, SWAP, "transpose.py", "            row.append(m[i][j])", "            row.append(m[j][i])"),
}
