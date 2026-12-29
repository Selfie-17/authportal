# Object Oriented Programming through Java Lab (26CS2181)

## Course facts
- Programme: **B.Tech**. Expect undergraduate depth: a correct, working implementation with clear observations can earn full marks. Do not expect research-level analysis.
- Language: **Java**. GUI work uses AWT (Swing accepted where the manual allows).
- Related theory: OOP through Java (26CS1201). Textbooks: Schildt, "The Complete Reference Java"; Horstmann, "Big Java".
- Lab assessment (internal 40%): Experiments 25%, Record 5%, Viva/Quiz/MCQ/Lab project 10%.

## Experiments (syllabus list; the manual given at run time adds the actual programming assignments and wins if different)
| Id | Experiment | What must be shown | COs |
|---|---|---|---|
| Lab 1 | Basic programs in Java | variables, operators, conditionals, loops | CO1 |
| Lab 2 | Arrays and Strings | arrays, String/StringBuffer methods | CO2 |
| Lab 3 | Classes, Objects and Encapsulation | private fields, getters/setters, constructors | CO3 |
| Lab 4 | Inheritance and Array Objects | subclassing, super, array of objects | CO4 |
| Lab 5 | Abstract classes, Interfaces and Polymorphism | abstract classes, interfaces, dynamic method dispatch, multiple inheritance via interfaces | CO5 |
| Lab 6 | File Handling | FileReader/FileWriter/Buffered streams, reading and processing data from files | CO6 |
| Lab 7 | Exception Handling | try/catch/finally, throw/throws, custom exception subclasses | CO7 |
| Lab 8 | List Operations | ArrayList operations and a user-defined linked list with dynamic objects | CO8 |
| Lab 9 | Multi-Threading | Thread/Runnable, synchronization, inter-thread communication | CO9 |
| Lab 10 | Event Handling | AWT components, listeners/adapters, a working GUI | CO10 |

## Correct implementation (D2 cues)
- Code compiles: public class name matches the filename, a main method where the program is run.
- The concept of the lab is actually exercised, not just declared (e.g. an overridden method called through a superclass reference; a custom exception actually thrown and caught).
- Encapsulation: fields private, access through methods.
- Files: streams closed (try-with-resources or finally); missing-file case handled.
- Threads: shared data protected with synchronized; wait/notify used inside synchronized blocks for inter-thread communication.
- GUI: listeners registered and responding to events; window closes properly.

## Results and observations (D3 cues)
Sample runs in the record (input and output); for GUI labs a sketch or screenshot of the window and what happens on each event; for threads, the interleaved output and an explanation that it can vary between runs.

## Concepts to look for (D4 cues)
Class vs object, encapsulation, overloading vs overriding, static vs dynamic dispatch, abstract class vs interface, checked vs unchecked exceptions, process vs thread, thread life cycle, AWT event delegation model.

## Organization (D5 cues)
One public class per file, packages where the lab asks, meaningful class names, a short comment per class.

## Common mistakes to check
== used to compare Strings; public fields in the encapsulation lab; "inheritance" with no overridden or reused behaviour; empty catch blocks; catching Exception everywhere; streams never closed; calling run() instead of start(); wait/notify outside synchronized; GUI with no listener registered; filename/class mismatch.

## Do not penalize
Scanner vs BufferedReader; Swing instead of AWT unless the manual says AWT only; extra helper classes; lambda listeners instead of anonymous classes.

## Viva focus
Why their class hierarchy; what prints when an overridden method is called through a parent reference; what happens if their custom exception is not caught; why output order changes between runs in their thread program.
