"""Invented programs, written after the rules about values (web_values.py) and run once with each version. {name: (profile, question, files, file, right line, wrong line)}"""
W, J, C, P = "web_technologies_lab", "oop_java_lab", "data_structures_lab", "data_science_python_lab"
TIP_TASK = "Write a page that works out a tip in plain JavaScript. The visitor types the bill and chooses 5, 10 or 20 percent. The page shows the tip and the total with two decimals. A bill that is empty or below 0 shows \"Enter a valid bill\"."
TIP = {"tip.html": """<!DOCTYPE html>
<html>
<head><title>Tip</title></head>
<body>
<input type="text" id="bill" placeholder="Bill">
<select id="percent">
<option value="5">5%</option>
<option value="10">10%</option>
<option value="20">20%</option>
</select>
<button id="go">Work out</button>
<p id="out"></p>
<script>
document.getElementById("go").addEventListener("click", function () {
  const bill = parseFloat(document.getElementById("bill").value);
  const percent = Number(document.getElementById("percent").value);
  const out = document.getElementById("out");
  if (isNaN(bill) || bill < 0) {
    out.textContent = "Enter a valid bill";
    return;
  }
  const tip = bill * percent / 100;
  const total = bill + tip;
  out.textContent = "Tip: " + tip.toFixed(2) + " Total: " + total.toFixed(2);
});
</script>
</body>
</html>"""}
QUIZ_TASK = "With jQuery, write a quiz page with one question and three radio buttons. Check shows \"Right\" in green for the answer Paris and \"Wrong\" in red for another one. Without a choice it shows \"Choose an answer\"."
QUIZ = {"quiz.html": """<!DOCTYPE html>
<html>
<head>
<title>Quiz</title>
<style>
.good { color: green; }
.bad { color: red; }
</style>
<script src="https://code.jquery.com/jquery-3.6.0.min.js"></script>
</head>
<body>
<p>What is the capital of France?</p>
<label><input type="radio" name="city" value="Rome"> Rome</label>
<label><input type="radio" name="city" value="Paris"> Paris</label>
<label><input type="radio" name="city" value="Berlin"> Berlin</label>
<button id="check">Check</button>
<p id="result"></p>
<script>
$(function () {
  $("#check").click(function () {
    const chosen = $("input[name='city']:checked").val();
    $("#result").removeClass("good bad");
    if (!chosen) {
      $("#result").text("Choose an answer");
    } else if (chosen === "Paris") {
      $("#result").text("Right").addClass("good");
    } else {
      $("#result").text("Wrong").addClass("bad");
    }
  });
});
</script>
</body>
</html>"""}
MENU_TASK = "Write a page with a menu bar of four links. On a screen up to 600 pixels the links stand below each other, on a larger screen beside each other. The link under the mouse gets a dark background."
MENU = {"menu.html": """<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="stylesheet" href="menu.css">
</head>
<body>
<nav class="bar">
<a href="#home">Home</a>
<a href="#news">News</a>
<a href="#team">Team</a>
<a href="#contact">Contact</a>
</nav>
</body>
</html>""", "menu.css": """.bar {
  display: flex;
  flex-direction: row;
  background-color: #eeeeee;
}
.bar a {
  padding: 12px;
  color: black;
  text-decoration: none;
}
.bar a:hover {
  background-color: #333333;
  color: white;
}
@media (max-width: 600px) {
  .bar {
    flex-direction: column;
  }
}"""}
VISIT_TASK = "Write an Express server on port 4000. GET /visits adds 1 to a counter and answers with JSON like {\"visits\": 3}. POST /reset sets the counter to 0 and answers with the text \"done\"."
VISIT = {"app.js": """const express = require("express");
const app = express();
let visits = 0;
app.get("/visits", (req, res) => {
  visits++;
  res.json({ visits: visits });
});
app.post("/reset", (req, res) => {
  visits = 0;
  res.send("done");
});
app.listen(4000, () => console.log("Ready"));"""}
MATRIX_TASK = "Write a Java program that adds two 2x3 matrices and prints the result row by row. Use [[1,2,3],[4,5,6]] and [[10,20,30],[40,50,60]]."
MATRIX = {"Main.java": """public class Main {
    static int[][] add(int[][] a, int[][] b) {
        int[][] sum = new int[a.length][a[0].length];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < a[0].length; j++) {
                sum[i][j] = a[i][j] + b[i][j];
            }
        }
        return sum;
    }
    public static void main(String[] args) {
        int[][] a = {{1, 2, 3}, {4, 5, 6}};
        int[][] b = {{10, 20, 30}, {40, 50, 60}};
        int[][] c = add(a, b);
        for (int i = 0; i < c.length; i++) {
            for (int j = 0; j < c[i].length; j++) {
                System.out.print(c[i][j] + " ");
            }
            System.out.println();
        }
    }
}"""}
LIST_TASK = "Write a C program with a singly linked list. Add 10, 20 and 30 at the end, print the list, delete the first node and print the list again."
LINKED = {"list.c": """#include <stdio.h>
#include <stdlib.h>
struct node {
    int data;
    struct node *next;
};
struct node *head = NULL;

void add(int x) {
    struct node *n = malloc(sizeof(struct node));
    n->data = x;
    n->next = NULL;
    if (head == NULL) {
        head = n;
        return;
    }
    struct node *p = head;
    while (p->next != NULL) {
        p = p->next;
    }
    p->next = n;
}

void removeFirst() {
    if (head == NULL) {
        return;
    }
    struct node *old = head;
    head = head->next;
    free(old);
}

void show() {
    struct node *p = head;
    while (p != NULL) {
        printf("%d ", p->data);
        p = p->next;
    }
    printf("\\n");
}

int main() {
    add(10);
    add(20);
    add(30);
    show();
    removeFirst();
    show();
    return 0;
}"""}
VOWEL_TASK = "Write a Python function that counts the vowels in a text, capital and small ones. Print the result for \"Open AirPort\" and for \"rhythm\"."
VOWEL = {"vowels.py": """def vowels(text):
    count = 0
    for letter in text.lower():
        if letter in "aeiou":
            count += 1
    return count

print(vowels("Open AirPort"))
print(vowels("rhythm"))"""}
SALES_TASK = "Write a Python program with a dictionary of daily sales {\"Mon\": 120, \"Tue\": 80, \"Wed\": 200, \"Thu\": 150}. Print the total, the average and the day with the highest sales."
SALES = {"sales.py": """sales = {"Mon": 120, "Tue": 80, "Wed": 200, "Thu": 150}
total = 0
best = None
for day in sales:
    total += sales[day]
    if best is None or sales[day] > sales[best]:
        best = day
print("Total:", total)
print("Average:", total / len(sales))
print("Best day:", best)"""}
LAST = {
    "web tip right": (W, TIP_TASK, TIP, None, None, None),
    "web tip percent": (W, TIP_TASK, TIP, "tip.html", "  const tip = bill * percent / 100;", "  const tip = bill * percent;"),
    "web tip number": (W, TIP_TASK, TIP, "tip.html", '  const bill = parseFloat(document.getElementById("bill").value);', '  const bill = document.getElementById("bill").value;'),
    "web tip empty": (W, TIP_TASK, TIP, "tip.html", "  if (isNaN(bill) || bill < 0) {", "  if (isNaN(bill) && bill < 0) {"),
    "web quiz right": (W, QUIZ_TASK, QUIZ, None, None, None),
    "web quiz checked": (W, QUIZ_TASK, QUIZ, "quiz.html", "    const chosen = $(\"input[name='city']:checked\").val();", "    const chosen = $(\"input[name='city']\").val();"),
    "web quiz none": (W, QUIZ_TASK, QUIZ, "quiz.html", "    if (!chosen) {", "    if (chosen) {"),
    "web quiz class": (W, QUIZ_TASK, QUIZ, "quiz.html", '      $("#result").text("Wrong").addClass("bad");', '      $("#result").text("Wrong").addClass(".bad");'),
    "web menu right": (W, MENU_TASK, MENU, None, None, None),
    "web menu small": (W, MENU_TASK, MENU, "menu.css", "@media (max-width: 600px) {", "@media (min-width: 600px) {"),
    "web menu column": (W, MENU_TASK, MENU, "menu.css", "    flex-direction: column;", "    flex-direction: row;"),
    "web visits right": (W, VISIT_TASK, VISIT, None, None, None),
    "web visits reset": (W, VISIT_TASK, VISIT, "app.js", "  visits = 0;\n  res.send", "  visits == 0;\n  res.send"),
    "web visits method": (W, VISIT_TASK, VISIT, "app.js", 'app.post("/reset", (req, res) => {', 'app.get("/reset", (req, res) => {'),
    "java matrix right": (J, MATRIX_TASK, MATRIX, None, None, None),
    "java matrix sum": (J, MATRIX_TASK, MATRIX, "Main.java", "                sum[i][j] = a[i][j] + b[i][j];", "                sum[i][j] = a[i][j] + a[i][j];"),
    "java matrix size": (J, MATRIX_TASK, MATRIX, "Main.java", "            for (int j = 0; j < a[0].length; j++) {", "            for (int j = 0; j < a.length; j++) {"),
    "c list right": (C, LIST_TASK, LINKED, None, None, None),
    "c list end": (C, LIST_TASK, LINKED, "list.c", "    while (p->next != NULL) {", "    while (p != NULL) {"),
    "c list first": (C, LIST_TASK, LINKED, "list.c", "    head = head->next;", "    old = head->next;"),
    "python vowels right": (P, VOWEL_TASK, VOWEL, None, None, None),
    "python vowels case": (P, VOWEL_TASK, VOWEL, "vowels.py", "    for letter in text.lower():", "    for letter in text:"),
    "python vowels return": (P, VOWEL_TASK, VOWEL, "vowels.py", "            count += 1\n    return count", "            count += 1\n        return count"),
    "python sales right": (P, SALES_TASK, SALES, None, None, None),
    "python sales best": (P, SALES_TASK, SALES, "sales.py", "    if best is None or sales[day] > sales[best]:", "    if best is None or sales[day] < sales[best]:"),
    "python sales average": (P, SALES_TASK, SALES, "sales.py", 'print("Average:", total / len(sales))', 'print("Average:", total / len(sales) - 1)'),
}
