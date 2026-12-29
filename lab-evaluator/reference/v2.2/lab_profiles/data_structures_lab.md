# Data Structures Lab (26CS1282)

## Course facts
- Programme: **B.Tech**. Expect undergraduate depth: a correct, working implementation with clear observations can earn full marks. Do not expect research-level analysis.
- Language: **C**. Programs must be written in C; a C++ or Python solution does not meet the requirement.
- Related theory: Data Structures (26CS1202). Textbooks: Thareja, "Data Structures using C"; Weiss, "Data Structures and Algorithm Analysis in C".
- Lab assessment (internal 40%): Experiments 25%, Record 5%, Viva/Quiz/MCQ/Lab project 10%.
- Course outcomes: CO1 design and analyze the time and space efficiency of a data structure; CO2 identify the appropriate data structure for a problem; CO3 practical knowledge of applying data structures.

## Experiments (syllabus list; the manual given at run time adds details and wins if different)
| Id | Experiment | Required parts | COs |
|---|---|---|---|
| Exp 1 | Singly linked list using functions | a) create list of integers; b) delete a given integer; c) display after deletion | CO2, CO3 |
| Exp 2 | Doubly linked list using functions | a) create; b) delete a given integer; c) display after deletion | CO2, CO3 |
| Exp 3 | Stack ADT | using arrays **and** using linked list | CO2, CO3 |
| Exp 4 | Infix to postfix | conversion using stack operations | CO3 |
| Exp 5 | Postfix evaluation | evaluate a postfix expression | CO3 |
| Exp 6 | Queue ADT | using array **and** using doubly linked list | CO2, CO3 |
| Exp 7 | Priority and circular queues | a) priority queue ADT using array; b) circular queue ADT using array | CO2, CO3 |
| Exp 8 | Sorting I | a) insertion sort; b) merge sort | CO1 |
| Exp 9 | Sorting II | a) quick sort; b) selection sort | CO1 |
| Exp 10 | Heap sort | heap sort algorithm | CO1 |
| Exp 11 | BST I using functions | a) create BST; b) insert; c) recursive postorder traversal | CO2, CO3 |
| Exp 12 | BST II using functions | a) delete an element; b) **non-recursive** inorder traversal | CO2, CO3 |
| Exp 13 | Dictionary ADT using hashing | all dictionary functions (insert, search, delete, display) with collision handling | CO2, CO3 |
| Exp 14 | Graph traversals | depth-first and breadth-first traversal | CO2, CO3 |

## Correct implementation (D2 cues)
- "Uses functions" means separate functions per operation, not everything in main.
- Dynamic structures use malloc/free correctly; pointers updated in all cases (head, middle, tail, single node, empty list).
- Delete handles value-not-found and empty structure.
- Stack/queue: overflow and underflow checks; circular queue uses modulo wrap-around and a correct full/empty test.
- Infix to postfix: correct precedence and associativity, parentheses; postfix evaluation handles operand order for - and /.
- Sorting: the named algorithm is implemented (not qsort() from the library); merge and quick sort recursion is correct.
- Heap sort: builds a heap and heapifies down correctly with 0- or 1-based indexing used consistently.
- BST delete covers leaf, one child and two children (inorder successor or predecessor); Exp 12b uses an explicit stack, not recursion.
- Hashing: a stated hash function and a collision method (chaining or open addressing).
- Graphs: adjacency matrix or list; visited array; BFS uses a queue, DFS uses recursion or a stack.

## Results and observations (D3 cues)
Usually no saved outputs. Results come from sample runs written in the handwritten record: input, output, and at least one edge case (empty list, deleting a missing value, stack overflow). For sorting, the record should state the time complexity and ideally compare the methods.

## Concepts to look for (D4 cues)
Singly vs doubly linked lists, LIFO/FIFO, why a stack converts infix to postfix, stability and complexity of sorts, heap property, BST property and delete cases, collision resolution, BFS vs DFS order.

## Organization (D5 cues)
One program per experiment (or clearly separated functions), a menu-driven main where useful, comments on each function.

## Common mistakes to check
Lost nodes or dangling pointers on delete; no free(); not updating prev pointers in a doubly linked list; checking for overflow after pushing; circular queue full/empty confusion; wrong precedence for ^; partition bugs in quick sort; recursive inorder submitted for Exp 12b; hash table with no collision handling; graph traversal without a visited array; using gets().

## Do not penalize
Array-based vs pointer-based choices where the experiment allows either; recursive vs iterative except where the experiment specifies; menu-driven vs fixed test input.

## Viva focus
Walk through a deletion in their own list code; trace infix-to-postfix on a small expression; best/worst case of each sort they wrote; BST deletion with two children; why their hash function and collision method.
