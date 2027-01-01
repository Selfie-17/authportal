"""Invented programs, most of them right, for questions with a limit. Written after sure_goal() and run once with each version.
{name: (profile, question, files, file, right line, wrong line)}"""
W, J, C, P = "web_technologies_lab", "oop_java_lab", "data_structures_lab", "data_science_python_lab"


def page(body, script, head=""):
    return f"<!DOCTYPE html>\n<html>\n<head>\n<title>Lab</title>\n{head}</head>\n<body>\n{body}\n<script>\n{script}\n</script>\n</body>\n</html>"


AGE_TASK = "Write a page with a box for the age. An age that is empty or below 18 shows \"Not allowed\", otherwise the page shows \"Welcome\"."
AGE = {"age.html": page('<input type="number" id="age">\n<button onclick="check()">Check</button>\n<p id="out"></p>', """function check() {
  const text = document.getElementById("age").value;
  const out = document.getElementById("out");
  if (text === "" || Number(text) < 18) {
    out.textContent = "Not allowed";
  } else {
    out.textContent = "Welcome";
  }
}""")}
STOCK_TASK = "Write a page that shows the stock of a shop: 12 pens. Buy takes one pen away. When the stock is below 5, the number is red. At 0 the button Buy is disabled."
STOCK = {"stock.html": page('<p id="stock">12</p>\n<button id="buy">Buy</button>', """let stock = 12;
const label = document.getElementById("stock");
const buy = document.getElementById("buy");
buy.addEventListener("click", function () {
  stock--;
  label.textContent = stock;
  if (stock < 5) {
    label.style.color = "red";
  }
  if (stock === 0) {
    buy.disabled = true;
  }
});""")}
CHARS_TASK = "With jQuery, write a page with a text area that shows how many characters are typed. Above 50 characters the text \"Too long\" appears, otherwise it is hidden."
CHARS = {"chars.html": page('<textarea id="note"></textarea>\n<p id="size">0</p>\n<p id="warn" style="display:none">Too long</p>', """$(function () {
  $("#note").on("input", function () {
    const size = $(this).val().length;
    $("#size").text(size);
    if (size > 50) {
      $("#warn").show();
    } else {
      $("#warn").hide();
    }
  });
});""", '<script src="https://code.jquery.com/jquery-3.6.0.min.js"></script>\n')}
NAMES_TASK = "Write a page with two boxes for the first name and the last name. Show puts both names together with a space between them. When a box is empty it shows \"Type both names\"."
NAMES = {"names.html": page('<input id="first">\n<input id="last">\n<button id="show">Show</button>\n<p id="full"></p>', """document.getElementById("show").onclick = function () {
  const first = document.getElementById("first").value.trim();
  const last = document.getElementById("last").value.trim();
  const full = document.getElementById("full");
  if (first === "" || last === "") {
    full.textContent = "Type both names";
    return;
  }
  full.textContent = first + " " + last;
};""")}
TEMP_TASK = "Write a Node.js program with a function state(t) that returns \"ice\" for a temperature below 0, \"steam\" above 100 and \"water\" for all others. Print the result for -5, 0, 50, 100 and 120."
TEMP = {"state.js": """function state(t) {
  if (t < 0) {
    return "ice";
  }
  if (t > 100) {
    return "steam";
  }
  return "water";
}
for (const t of [-5, 0, 50, 100, 120]) {
  console.log(t, state(t));
}"""}
BANK_TASK = "Write a Java class Account with a balance of 500. withdraw(amount) prints \"Not enough money\" when the amount is more than the balance, otherwise it takes the amount away and prints the balance. Try 200, 300 and 50."
BANK = {"Main.java": """class Account {
    private int balance = 500;
    void withdraw(int amount) {
        if (amount > balance) {
            System.out.println("Not enough money");
            return;
        }
        balance = balance - amount;
        System.out.println("Balance: " + balance);
    }
}
public class Main {
    public static void main(String[] args) {
        Account a = new Account();
        a.withdraw(200);
        a.withdraw(300);
        a.withdraw(50);
    }
}"""}
PARK_TASK = "Write a C program for a parking fee: up to 2 hours 20 in total, every further hour 10 more. Print the fee for 1, 2, 3 and 5 hours."
PARK = {"park.c": """#include <stdio.h>

int fee(int hours) {
    if (hours <= 2) {
        return 20;
    }
    return 20 + (hours - 2) * 10;
}

int main() {
    int list[4] = {1, 2, 3, 5};
    for (int i = 0; i < 4; i++) {
        printf("%d hours: %d\\n", list[i], fee(list[i]));
    }
    return 0;
}"""}
WATER_TASK = "Write a Python program that prints the message for a water level: below 20 \"Low\", above 80 \"High\", otherwise \"Normal\". Use the levels 10, 20, 55, 80 and 95."
WATER = {"water.py": """for level in [10, 20, 55, 80, 95]:
    if level < 20:
        print(level, "Low")
    elif level > 80:
        print(level, "High")
    else:
        print(level, "Normal")"""}
CHECK = {
    "web age right": (W, AGE_TASK, AGE, None, None, None),
    "web age limit": (W, AGE_TASK, AGE, "age.html", '  if (text === "" || Number(text) < 18) {', '  if (text === "" || Number(text) <= 18) {'),
    "web stock right": (W, STOCK_TASK, STOCK, None, None, None),
    "web stock off": (W, STOCK_TASK, STOCK, "stock.html", "    buy.disabled = true;", "    buy.disabled = false;"),
    "web chars right": (W, CHARS_TASK, CHARS, None, None, None),
    "web chars length": (W, CHARS_TASK, CHARS, "chars.html", "    const size = $(this).val().length;", "    const size = $(this).length;"),
    "web names right": (W, NAMES_TASK, NAMES, None, None, None),
    "web names one": (W, NAMES_TASK, NAMES, "names.html", '  if (first === "" || last === "") {', '  if (first === "" && last === "") {'),
    "web state right": (W, TEMP_TASK, TEMP, None, None, None),
    "web state order": (W, TEMP_TASK, TEMP, "state.js", "  if (t > 100) {", "  if (t > 0) {"),
    "java bank right": (J, BANK_TASK, BANK, None, None, None),
    "java bank all": (J, BANK_TASK, BANK, "Main.java", "        if (amount > balance) {", "        if (amount >= balance) {"),
    "c park right": (C, PARK_TASK, PARK, None, None, None),
    "c park rest": (C, PARK_TASK, PARK, "park.c", "    return 20 + (hours - 2) * 10;", "    return 20 + hours * 10;"),
    "python water right": (P, WATER_TASK, WATER, None, None, None),
    "python water high": (P, WATER_TASK, WATER, "water.py", "    elif level > 80:", "    elif level >= 80:"),
}
