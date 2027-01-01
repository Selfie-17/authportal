"""Fresh invented Java, C and Python programs, written after the instructions for these languages were final. Used only to measure, never to tune.

{name: (profile, question, file, program, right line, wrong line)}. A program without a wrong line is right."""
BOOK_TASK = "Write a Java program with an interface Shape that has area(). Circle and Rectangle implement it. Put one circle of radius 2 and one rectangle of 3 by 4 into an array and print the total area with two decimals."
BOOK = """interface Shape {
    double area();
}
class Circle implements Shape {
    private double r;
    Circle(double r) {
        this.r = r;
    }
    public double area() {
        return Math.PI * r * r;
    }
}
class Rectangle implements Shape {
    private double w, h;
    Rectangle(double w, double h) {
        this.w = w;
        this.h = h;
    }
    public double area() {
        return w * h;
    }
}
public class Main {
    public static void main(String[] args) {
        Shape[] shapes = { new Circle(2), new Rectangle(3, 4) };
        double total = 0;
        for (Shape s : shapes) {
            total += s.area();
        }
        System.out.printf("Total area: %.2f%n", total);
    }
}"""
DIVIDE_TASK = ("Write a Java program with a method divide(int a, int b) that gives a / b. In main, call it with 10 and 2 and then with 5 and 0. Catch the ArithmeticException and "
               "print \"Cannot divide by zero\". Print \"Done\" at the end in every case.")
DIVIDE = """public class Main {
    static int divide(int a, int b) {
        return a / b;
    }
    public static void main(String[] args) {
        int[][] pairs = { {10, 2}, {5, 0} };
        for (int i = 0; i < pairs.length; i++) {
            try {
                System.out.println(divide(pairs[i][0], pairs[i][1]));
            } catch (ArithmeticException e) {
                System.out.println("Cannot divide by zero");
            }
        }
        System.out.println("Done");
    }
}"""
STACK_TASK = "Write a C program for a stack of at most 5 integers with push, pop and display. push shows \"Overflow\" when the stack is full and pop shows \"Underflow\" when it is empty. Show all three in main."
STACK = """#include <stdio.h>
#define MAX 5
int stack[MAX];
int top = -1;

void push(int x) {
    if (top == MAX - 1) {
        printf("Overflow\\n");
        return;
    }
    stack[++top] = x;
}

void pop() {
    if (top == -1) {
        printf("Underflow\\n");
        return;
    }
    printf("Popped %d\\n", stack[top--]);
}

void display() {
    int i;
    for (i = top; i >= 0; i--) {
        printf("%d ", stack[i]);
    }
    printf("\\n");
}

int main() {
    int i;
    pop();
    for (i = 1; i <= 6; i++) {
        push(i * 10);
    }
    display();
    pop();
    display();
    return 0;
}"""
SEARCH_TASK = "Write a C program with a function that finds a number in a sorted array with binary search and gives its index, or -1. Test it with a number that is there and one that is not."
SEARCH = """#include <stdio.h>

int find(int a[], int n, int key) {
    int low = 0, high = n - 1;
    while (low <= high) {
        int mid = (low + high) / 2;
        if (a[mid] == key) {
            return mid;
        }
        if (a[mid] < key) {
            low = mid + 1;
        } else {
            high = mid - 1;
        }
    }
    return -1;
}

int main() {
    int a[] = {3, 8, 12, 19, 25, 31};
    printf("%d\\n", find(a, 6, 31));
    printf("%d\\n", find(a, 6, 10));
    return 0;
}"""
COUNT_TASK = "Write a Python function count_words(text) that gives a dictionary with how often each word occurs. Capital and small letters count as the same word. Test it with a sentence."
COUNT = """def count_words(text):
    counts = {}
    for word in text.lower().split():
        if word in counts:
            counts[word] += 1
        else:
            counts[word] = 1
    return counts

print(count_words("The cat saw the dog and the bird"))"""
SECOND_TASK = "Write a Python program that finds the second largest different number in a list without sorting. Test it with [12, 45, 45, 7, 30]."
SECOND = """numbers = [12, 45, 45, 7, 30]
largest = second = float("-inf")
for n in numbers:
    if n > largest:
        second = largest
        largest = n
    elif n > second and n != largest:
        second = n
print("Second largest:", second)"""
BILL_TASK = ("Write a Python program that calculates an electricity bill. The first 100 units cost 2 rupees each, the next 100 units 3 rupees each, and all further units 5 rupees "
             "each. Print the bill for 250 units.")
BILL = """def bill(units):
    if units <= 100:
        return units * 2
    elif units <= 200:
        return 100 * 2 + (units - 100) * 3
    else:
        return 100 * 2 + 100 * 3 + (units - 200) * 5

print("Bill:", bill(250))"""
PANDAS_TASK = "Use pandas. Make a table of four students with a name and marks, one mark is missing. Fill the missing mark with the average of the others, and print the names of the students with more than 60 marks."
PANDAS = """import pandas as pd
import numpy as np

df = pd.DataFrame({"name": ["Asha", "Ravi", "Meena", "John"], "marks": [80, np.nan, 55, 90]})
df["marks"] = df["marks"].fillna(df["marks"].mean())
print(df)
print(df[df["marks"] > 60]["name"].tolist())"""
J, C, P, A = "oop_java_lab", "data_structures_lab", "data_science_python_lab", "ads_python_lab"
FRESH = {
    "java shapes right": (J, BOOK_TASK, "Main.java", BOOK, None, None),
    "java shapes field": (J, BOOK_TASK, "Main.java", BOOK, "        this.w = w;", "        w = w;"),
    "java shapes total": (J, BOOK_TASK, "Main.java", BOOK, "            total += s.area();", "            total = s.area();"),
    "java divide right": (J, DIVIDE_TASK, "Main.java", DIVIDE, None, None),
    "java divide loop": (J, DIVIDE_TASK, "Main.java", DIVIDE, "        for (int i = 0; i < pairs.length; i++) {", "        for (int i = 1; i < pairs.length; i++) {"),
    "java divide catch": (J, DIVIDE_TASK, "Main.java", DIVIDE, "            } catch (ArithmeticException e) {", "            } catch (NullPointerException e) {"),
    "c stack right": (C, STACK_TASK, "stack.c", STACK, None, None),
    "c stack full": (C, STACK_TASK, "stack.c", STACK, "    if (top == MAX - 1) {", "    if (top == MAX) {"),
    "c stack push": (C, STACK_TASK, "stack.c", STACK, "    stack[++top] = x;", "    stack[top++] = x;"),
    "c search right": (C, SEARCH_TASK, "search.c", SEARCH, None, None),
    "c search end": (C, SEARCH_TASK, "search.c", SEARCH, "    while (low <= high) {", "    while (low < high) {"),
    "c search side": (C, SEARCH_TASK, "search.c", SEARCH, "        if (a[mid] < key) {", "        if (a[mid] > key) {"),
    "python words right": (P, COUNT_TASK, "words.py", COUNT, None, None),
    "python words case": (P, COUNT_TASK, "words.py", COUNT, "    for word in text.lower().split():", "    for word in text.split():"),
    "python words start": (P, COUNT_TASK, "words.py", COUNT, "            counts[word] = 1", "            counts[word] = 0"),
    "python second right": (P, SECOND_TASK, "second.py", SECOND, None, None),
    "python second moves": (P, SECOND_TASK, "second.py", SECOND, "        second = largest\n", ""),
    "python second same": (P, SECOND_TASK, "second.py", SECOND, "    elif n > second and n != largest:", "    elif n > second:"),
    "python bill right": (P, BILL_TASK, "bill.py", BILL, None, None),
    "python bill middle": (P, BILL_TASK, "bill.py", BILL, "        return 100 * 2 + (units - 100) * 3", "        return units * 3"),
    "python bill last": (P, BILL_TASK, "bill.py", BILL, "        return 100 * 2 + 100 * 3 + (units - 200) * 5", "        return 100 * 2 + 100 * 3 + units * 5"),
    "pandas right": (A, PANDAS_TASK, "marks.py", PANDAS, None, None),
    "pandas limit": (A, PANDAS_TASK, "marks.py", PANDAS, 'print(df[df["marks"] > 60]["name"].tolist())', 'print(df[df["marks"] < 60]["name"].tolist())'),
    "pandas fill": (A, PANDAS_TASK, "marks.py", PANDAS, 'df["marks"] = df["marks"].fillna(df["marks"].mean())', 'df["marks"].fillna(df["marks"].mean())'),
}
