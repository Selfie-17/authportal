# Web Technologies Lab (23CS2283)

## Course facts
- Programme: **B.Tech**. Expect undergraduate depth: a correct, working implementation with clear observations can earn full marks. Do not expect research-level analysis.
- Stack: **HTML, CSS, JavaScript, jQuery, Bootstrap, Node.js (npm, core modules)**; Servlets appear in the objectives and CO10.
- Lab assessment (internal 40%): Experiments 25%, Report/Viva/Quiz/MCQ/Lab project 15%.
- Code is not run by the system; screenshots and the record are the result evidence.

## Experiments (syllabus list; the manual given at run time wins if different)
| Id | Experiment | What must be shown | CO |
|---|---|---|---|
| Exp 1 | Install and configure the IDE | evidence of setup (screenshots/record); little or no code expected | CO1 |
| Exp 2 | JavaScript in HTML | inline/internal script **and** linking an external .js file | CO2 |
| Exp 3 | JavaScript vs jQuery | the same tasks done in plain JS and in jQuery, compared | CO3 |
| Exp 4 | jQuery methods and events | selectors, DOM manipulation, event handlers, effects | CO4 |
| Exp 5 | Plugins and local data storage | a jQuery plugin used; localStorage/sessionStorage read and write | CO5 |
| Exp 6 | Bootstrap in existing sites | Bootstrap added to an existing page; grid/responsive layout | CO6 |
| Exp 7 | Bootstrap components and themes | common components (navbar, cards, forms, modals, etc.) and a theme | CO7 |
| Exp 8 | Node.js project with npm | package.json, dependencies installed, a script that runs | CO8 |
| Exp 9 | Node.js core modules | use of core modules such as fs, http, path, events, os | CO9 |
| (CO10) | Servlets | **[GUESS]** no servlet experiment is listed; evaluate only if the manual includes one | CO10 |

## Correct implementation (D2 cues)
- HTML well formed; script and stylesheet paths resolve inside the submitted folder.
- jQuery loaded before code that uses it; code runs after DOM ready.
- Exp 3 shows equivalent behaviour in both versions.
- localStorage values stored as strings/JSON and read back correctly.
- Bootstrap CSS/JS included (CDN or local) and classes used as intended; layout responsive.
- Node: package.json valid; require/import of modules correct; http server listens and responds; fs calls handle errors.

## Results and observations (D3 cues)
Screenshots of pages and of each state (before/after an event, responsive view on small screen), terminal output for npm/Node, with a short explanation. Screenshots should match the code.

## Concepts to look for (D4 cues)
DOM and event model, JS vs jQuery trade-offs, client-side storage limits, responsive grid, npm and package.json, asynchronous I/O and callbacks in Node, client vs server.

## Organization (D5 cues)
Separate HTML/CSS/JS files where asked; one folder per experiment; indented markup.

## Common mistakes to check
Broken relative paths; jQuery used before it is loaded; duplicate IDs; Bootstrap JS components without the Bootstrap JS bundle; node_modules submitted but package.json missing; synchronous fs calls inside a server without explanation; unhandled errors in callbacks.

## Do not penalize
Visual design choices; CDN vs local libraries; ES modules vs CommonJS in Node; a different IDE.

## Viva focus
How the external .js file gets loaded; why jQuery code is wrapped in document ready; where localStorage data lives and how long; what npm install did; how their Node server handles a request.
