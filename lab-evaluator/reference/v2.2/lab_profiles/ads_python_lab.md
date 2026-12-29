# Advanced Data Structures using Python Lab (26DA1181, M.Tech)

> Not the same course as the B.Tech Data Structures Lab (26CS1282, C).

## Course facts
- Programme: **M.Tech**. Expect postgraduate depth in D3 and D4: the student should justify design choices, analyse results (for example complexity, comparisons, error analysis) and connect them to theory. A correct implementation with only surface observations earns at most "good" in D3 and D4. Do not reward extra complexity that the manual does not ask for.
- Language: **Python 3**.
- Related theory: Advanced Data Structures using Python (26DA1102): OOP in Python, Python data structures and comprehensions, searching and sorting, linked lists, stacks, queues, graphs, trees, BST, AVL.
- Course outcomes: CO1 Python syntax, flow control and functions; CO2 core data structures like lists; CO3 dictionaries and regular expressions; CO4 OOP in Python; CO5 build a Python project with objects and classes.
- Assessment: MID 30%, Internal 10%, End-semester 60%.

## Experiments (syllabus list; the manual given at run time wins if different)
| Id | Experiment | What must be shown | COs |
|---|---|---|---|
| Exp 1 | Flower class | instance variables name (str), petals (int), price (float); constructor initializing them; set and get methods for each | CO4 |
| Exp 2 | Polygon hierarchy | abstract base Polygon with abstract area() and perimeter(); Triangle, Quadrilateral, Pentagon subclasses; program reading user dimensions and printing area and perimeter | CO4, CO5 |
| Exp 3 | Method overloading and overriding | both shown | CO4 |
| Exp 4 | Comprehensions | a) list; b) dictionary; c) set; d) generator | CO2, CO3 |
| Exp 5 | Combinations | all combinations of n distinct objects from a list (e.g. pairs from [1..9]) | CO2 |
| Exp 6 | Searching | linear search and binary search | CO1, CO2 |
| Exp 7 | Sorting I | bubble sort and selection sort | CO2 |
| Exp 8 | Sorting II | merge sort and quick sort | CO2 |
| Exp 9 | Stacks and Queues | stack and queue implementations with their operations | CO2, CO4 |
| Exp 10 | Singly linked list | node class, insert, delete, traverse | CO4 |
| Exp 11 | Doubly linked list | node class with prev/next, insert, delete, traverse both ways | CO4 |
| Exp 12 | Binary search tree | insert, search, traversals (delete if the manual asks) | CO4 |

## Correct implementation (D2 cues)
- Exp 1: types respected (str/int/float), all three setters and getters present.
- Exp 2: abc.ABC with @abstractmethod; Pentagon area uses a correct formula (regular pentagon assumed unless stated); triangle input checked for validity where reasonable.
- Exp 3: Python has no native overloading; accept default arguments, *args, or functools.singledispatchmethod, with the record explaining it. Overriding shows a subclass method replacing the parent's.
- Exp 5: combinations, not permutations; no duplicates.
- Exp 6: binary search on a sorted list, correct mid and bounds.
- Exp 7–8: the algorithms are implemented by hand, not sorted() or list.sort().
- Exp 9: operations with empty checks (pop/dequeue on empty); queue not using list.pop(0) without comment on cost (acceptable but note it).
- Exp 10–12: pointer updates correct for head/tail/middle; BST keeps the ordering property.

## Results and observations (D3 cues)
Sample runs with inputs and outputs, including edge cases (empty list, element not found); complexity of search and sort methods stated and compared.

## Concepts to look for (D4 cues)
Classes, constructors, encapsulation in Python, abstract classes, overloading vs overriding in Python, comprehensions vs loops, generator laziness, combinations vs permutations, O(n) vs O(log n) search, sort complexities, linked vs array-based structures, BST property.

## Organization (D5 cues)
One file or notebook section per experiment, a small driver/test at the end of each, docstrings on classes.

## Common mistakes to check
Using sorted()/list.sort() or itertools.combinations when the experiment asks to implement the method **[GUESS: itertools is accepted only if the manual allows it]**; a second def with the same name presented as overloading (it silently replaces the first); generator comprehension written with [] instead of (); binary search on unsorted data; linked list delete that loses the rest of the list; BST insert that allows breaking the ordering.

## Do not penalize
Recursive vs iterative solutions; using collections.deque for the queue; extra input validation; type hints or none.

## Viva focus
Why redefining a method does not overload it in Python; difference between their list comprehension and generator expression; why binary search needs sorted data; walk through a delete in their doubly linked list.
