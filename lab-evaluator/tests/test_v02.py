"""v0 0.2: one test and one joint second look, answers repaired by code, one context, two images of a page, finished students. Invented data only."""
import contextlib
import itertools
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import jsonschema

import portal_run_v0 as V
from pipeline import feedback as F, marks_repair as R, one_look as O, web_facts as W, web_values as V_
from pipeline.ahead import Ahead, with_halves
from pipeline.crop_short import half_render
from pipeline.ingest import V21, V22, kit_folder, load_json, options, read
from pipeline.llm import Review, ask
from pipeline.ocr import extract, images, render
from pipeline.page_tables import as_text
from pipeline.submission import Submission
from tests import planted
from tests.fake_ollama import FakeOllama
from tests.planted_web import CSS, FORM, HTML, JS, LIST, TASK
from tests.test_code_reader import text_pdf

KIT = kit_folder("v2.2")
SCHEMAS = {f"{n}_schema": load_json(read(KIT / f"{n}_schema.json")) for n in (*V21, *V22)}


def prompts(profile):
    return {n: read(KIT / "prompts" / profile / f"{n}.md").decode() for n in (*V21, *V22)}


class Facts(unittest.TestCase):
    def test_a_right_page_has_no_errors(self):
        self.assertEqual([W.errors("a.html", HTML), W.errors("a.html", FORM), W.errors("a.css", CSS), W.errors("a.js", JS)], [[], [], [], []])
        self.assertEqual(W.errors("a.html", "<ul><li>a<li>b</ul><p>x<p>y<br/><img src=a><table><tr><td>1</table>"), [])  # HTML allows this
        self.assertEqual(W.errors("a.html", "<script type='text/template'><div></script><!-- <b> --><p>1 < 2</p>"), [])

    def test_what_a_browser_stumbles_over(self):
        self.assertEqual(W.errors("a.html", "<div>\n<span>x\n</div>"), [(2, "<span> is not closed before </div>")])
        self.assertEqual(W.errors("a.html", "<div>x</div>\n</section>"), [(2, "</section> closes nothing")])
        self.assertEqual(W.errors("a.css", "a { color: red;\nb { }"), [(1, "a brace of the style sheet has no partner")])
        self.assertEqual(W.errors("a.css", "/* { */ a::after { content: '}'; }"), [])
        line, what = W.errors("a.html", HTML.replace("</body>", "<script>\nlet a = ;\n</script></body>"))[0]
        self.assertEqual((HTML.count("\n", 0, HTML.index("</body>")) + 2, True), (line, what.startswith("the script cannot be read")))

    def test_names_that_do_not_fit(self):
        said = "\n".join(W.facts(LIST))
        self.assertNotIn("NO page", said)
        self.assertIn('id "add": a page has it', said)
        wrong = dict(LIST, **{"app.js": JS.replace('$("#list").append', '$("#lists").append')})
        self.assertIn('id "lists": NO page has it', "\n".join(W.facts(wrong)))
        made = dict(LIST, **{"app.js": JS + '\n$("body").append(\'<p id="late"></p>\'); $("#late").hide();'})
        self.assertNotIn("NO page", "\n".join(W.facts(made)))
        self.assertIn("NO page loads it", "\n".join(W.facts(dict(LIST, **{"index.html": HTML.replace("https://code.jquery.com/jquery-3.7.1.min.js", "x.js")}))))
        self.assertIn("was not uploaded", "\n".join(W.facts({"index.html": HTML})))

    def test_a_library_is_named_and_not_read(self):
        s = Submission()
        s.add_file("app.js", JS)
        s.add_file("jquery.min.js", "a" * 20000)
        s.add_file("lib.js", "var x=1;\n" * 3000)  # long, but typed in normal lines
        W.leave_out_what_nobody_typed(s)
        self.assertLess(len(s.texts["jquery.min.js"]), 200)
        self.assertNotIn("aaaa", s.text)
        self.assertIn("jquery.min.js", s.text)
        self.assertIn(JS.splitlines()[1], s.text)
        self.assertEqual((len(s.texts["lib.js"]), len(s.notes), s.files["jquery.min.js"]), (27000, 1, 1))


    def test_a_picture_inside_a_page_is_left_out(self):
        s, picture = Submission(), "iVBORw0KGgo" * 3000
        s.add_file("index.html", HTML.replace("<h1>", f'<img src="data:image/png;base64,{picture}" alt="a">\n<h1>'))
        before = s.files["index.html"]
        W.leave_out_what_nobody_typed(s)
        self.assertLess(len(s.text), 2500)
        self.assertIn('base64,[33000 signs]" alt="a">', s.text)
        self.assertEqual((s.files["index.html"], s.texts["index.html"].count("\n") + 1, len(s.notes), W.errors("index.html", s.texts["index.html"])), (before, before, 1, []))


class Tests(unittest.TestCase):
    """The program tests with a model that answers what the test wants."""

    def run_test(self, profile, files, script, place="upload", record="Aim: a page", second=False):
        """second: with the second opinion. The other tests are about the web test itself."""
        submission, calls = Submission(), []
        for name, text in files.items():
            submission.add_file(name, text)
        sources = F.Sources(submission, dict(sections=[dict(section_id="R1", pages=[1], text=record)]), profile)
        q = dict(question="Q1", record_pages=[1], cells=[], files=list(files))
        with FakeOllama(script=script) as fake, (contextlib.nullcontext() if second else patch.object(O, "second_opinion", lambda *a: [])):
            found = O.tester(fake.client, prompts(profile), SCHEMAS, dict(id="Q1", number="1", text=TASK, about=[]), dict(goal="A list.", hard_cases=[]),
                             place, q, sources, False, lambda stage: lambda entry: calls.append((stage, entry["attempt"], entry["result"])),
                             lambda client, first=False: None)
            return found, calls, fake.chats()

    @staticmethod
    def claim(wrote, correct, **more):
        return dict(dict(kind="code", wrote=wrote, correct=correct, why="You wrote another name.", ocr_doubt=False), **more)

    WRONG = dict(LIST, **{"app.js": JS.replace('$("#list").append', '$("#lists").append')})
    LINE = '$("#lists").append("<li>" + text + "</li>");'

    def web(self, claims, looks=None, files=None, works=True, **more):
        test = lambda value, user: dict(script=[], tasks=[dict(task="add", action="types a", steps="the line appends", works=works)], mistakes=[dict(c) for c in claims])

        def look(value, user):
            """looks: whether the student's line works and whether the corrected one does."""
            rows, mine = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<")), []
            for row in rows:
                student = "A" if any(F.squeezed(row["A"]) == F.squeezed(c["wrote"]) for c in claims) else "B"
                a, b = looks if student == "A" else looks[::-1]
                mine.append(dict(id=row["id"], action="", wanted="", a_steps="", a_works=a, b_steps="", b_works=b))
                self.assertIn(f"[LINE {row['id']}]", user)
                self.assertNotIn("claims", user)
            return dict(looks=mine)
        return self.run_test("web_technologies_lab", files or self.WRONG, {"web_test": test, **({"web_look": look} if looks is not None else {})}, **more)

    TURNED = dict(LIST, **{"app.js": JS.replace('if (text === "") {', 'if (text !== "") {')})
    TURN = ('if (text !== "") {', 'if (text === "") {')

    def test_a_web_mistake_costs_two_requests(self):
        (found, held, unclear), calls, _ = self.web([self.claim(*self.TURN)], (False, True), works=False, files=self.TURNED)
        self.assertEqual([(m["real"], m["file"], m["place"]) for m in found], [(True, "app.js", "file")])
        self.assertEqual((held, unclear, len(calls)), ([], False, 2))

    def test_the_second_opinion(self):
        """Only for uploaded files, only when the web test proves nothing, and never without a look at its claims."""
        speed = self.claim('$("#msg").text("");', '$("#msg").hide();')

        def run(first, second, *looks, place="upload", sees="an empty item", works=True, steps="s"):
            looks, seen = list(looks), []

            def look(value, user):
                rows, good = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<")), looks.pop(0)
                seen.append([F.squeezed(r["A"]) in (F.squeezed(self.TURN[0]), F.squeezed(speed["wrote"])) for r in rows])
                return dict(looks=[dict(id=r["id"], action="", wanted="", a_steps="", a_works=not mine or not wrong, b_steps="", b_works=mine or not wrong)
                                   for r, mine, wrong in zip(rows, seen[-1], good)])
            (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", self.TURNED, {
                "web_test": lambda value, user: dict(script=[], tasks=[dict(task="t", action="a", steps=steps, works=works)], mistakes=first),
                "program_test": lambda value, user: dict(goal="g", lines=[], tries=[dict(input="a", steps="s", student=sees, wanted="a")], mistakes=second), "web_look": look},
                second=True, place=place, record="if (text !== \"\") {")
            self.assertTrue(all("seen_once" not in m for m in found))
            return [(m["wrote"].strip()[:4], m["real"]) for m in found], unclear, [c[0] for c in calls], seen
        turn = self.claim(*self.TURN)
        self.assertEqual(run([], [turn], [True])[:3], ([("if (", True)], False, ["program_test", "program_test", "second_look"]))
        self.assertEqual(run([], [turn], sees=" a")[:3], ([], False, ["program_test"] * 2))  # its own tries all went well: it has seen no mistake, and no look is needed
        # Seen with `if (book)`: its tries went well, but the web test had seen the page fail. Then the claim must pass the look from both sides
        named = dict(sees=" a", works=False, steps='The condition if (text !== "") is true, which is wrong.')
        self.assertEqual(run([], [turn], [True], [True], **named)[:3], ([("if (", True)], False, ["program_test"] * 2 + ["second_look"] * 2))
        self.assertEqual(run([], [turn], [True], [False], **named)[:3], ([], True, ["program_test"] * 2 + ["second_look"] * 2))
        self.assertEqual(run([], [turn], sees=" a", works=False)[:3], ([], True, ["program_test"] * 2))  # the page failed for another reason
        self.assertEqual(run([], [turn], [False])[:3], ([], False, ["program_test", "program_test", "second_look"]))  # the look refutes it
        self.assertEqual(run([], [])[:3], ([], False, ["program_test"] * 2))  # a right page costs one more request
        self.assertEqual(run([turn], [], [True])[2], ["program_test", "second_look"])  # a proven mistake: nobody else is asked
        self.assertEqual(run([], [turn], place="record")[2], ["program_test"])
        # Both tests name the same correction, and the look tried a case in which both versions work: the look decided nothing, and two tests agree
        self.assertEqual(run([turn], [turn], [False], [False])[::2], ([("if (", True)], ["program_test", "second_look"] * 2))  # and no third look
        other = self.claim(self.TURN[0], 'if (text.length === 0) {')
        self.assertEqual(run([turn], [other], [False], [False])[0], [("if (", False)])  # another correction is no agreement
        found, _, calls, seen = run([], [turn, speed], [True, True], [True, False])  # two mistakes: each one from both sides
        self.assertEqual((found, calls[2:], [not x for x in seen[0]]), ([("if (", True)], ["second_look"] * 2, seen[1]))

    def test_two_opposite_branches_cannot_both_be_wrong(self):
        """Seen with `amount >= balance`: the look called both branches wrong, and the right claim was lost. Now the values decide."""
        code = 'm = float(input())\nif m > 90:\n    print("A")\nelse:\n    print("B")'
        claim, tests = self.claim("if m > 90:", "if m >= 90:"), []

        def run(a, b):
            tests[:] = [[claim], [], []]
            (found, _, _), calls, _ = self.run_test("data_structures_lab", {"a.py": code}, {
                "program_test": lambda value, user: self.answer([("80", "B", "B")], tests.pop(0)),
                "branch_look": lambda value, user: dict(looks=[dict(id=r["id"], wanted="", a_right=a, b_right=b) for r in json.loads(user.split("<branches>")[1].split("</branches>")[0])]),
                "joint_look": lambda value, user: dict(looks=[dict(id=1, tries=[dict(input="90", steps="", student="B", corrected="A", wanted="A")] * 2, label_wrong=False)])})
            return [m["real"] for m in found], [c[0] for c in calls][:3]
        for a, b in ((False, False), (True, True)):
            self.assertEqual(run(a, b), ([True], ["program_test", "second_look", "second_look"]))
        self.assertEqual(run(True, False)[1][:3], ["program_test", "second_look", "program_test"])

    def test_a_wrong_letter_in_a_name_is_no_spelling_mistake(self):
        def kind(wrote, correct):
            return O.web_kind(dict(kind="code", wrote=wrote, correct=correct))
        self.assertEqual({kind('$("#lists").hide();', '$("#list").hide();'), kind('<div class="contaner">', '<div class="container">'),
                          kind("btn.addEventListener('clik', go);", "btn.addEventListener('click', go);"), kind('<link rel="stylsheet" href="a.css">', '<link rel="stylesheet" href="a.css">')},
                         {"code"})
        self.assertEqual({kind('localStorage.setItem("notes", x);', 'localStorage.setItem("note", x);'), kind('fs.readFile("helo.txt", go);', 'fs.readFile("hello.txt", go);'),
                          kind("$('#a').fadeOut('slwo');", "$('#a').fadeOut('slow');")}, {"code"})
        self.assertEqual({kind('res.send("Wellcome");', 'res.send("Welcome");'), kind('console.log("Eror in file");', 'console.log("Error in file");')}, {"spelling"})
        self.assertEqual({kind('alert("Plese fill all fields");', 'alert("Please fill all fields");'), kind('$("#msg").text("Wellcome");', '$("#msg").text("Welcome");'),
                          kind('<input placeholder="Enter yuor name">', '<input placeholder="Enter your name">')}, {"spelling"})

    def test_lost_quotation_marks_come_back(self):
        self.assertEqual(O.requoted(dict(wrote='$("#two").show();', correct='$(#one).show();'))["correct"], '$("#one").show();')
        for correct in ('$("#one").show();', "$(this).show();", "go(#one"):
            self.assertEqual(O.requoted(dict(wrote='$("#two").show();', correct=correct))["correct"], correct)

    def test_a_refuted_claim_is_not_shown(self):
        speed = self.claim('$("#msg").text("");', '$("#msg").hide();')
        for look in ((True, True), (True, False)):
            (found, _, unclear), calls, _ = self.web([speed], look, files=LIST)
            self.assertEqual(([m["real"] for m in found], unclear, len(calls)), ([False], False, 2))

    def test_code_decides_what_code_can_read(self):
        broken = dict(LIST, **{"app.js": JS.replace('$("#list").empty();\n  });', '$("#list").empty();\n  };')})
        (found, _, _), calls, _ = self.web([self.claim('$("#list").empty();\n  };', '$("#list").empty();\n  });')], files=broken)
        self.assertEqual(([m["real"] for m in found], len(calls)), ([True], 1))  # the file can be read with the corrected line
        (found, _, _), calls, _ = self.web([self.claim('$("#list").empty();', '$("#list").empty(;')], files=LIST)
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False], 1))  # the correction breaks the script
        (found, _, _), calls, _ = self.web([self.claim(self.LINE, self.LINE.replace("#lists", "#list"))])
        self.assertEqual(([m["real"] for m in found], len(calls)), ([True], 1))  # no page has the id "lists"
        (found, _, _), calls, _ = self.web([self.claim('$("#task").val("");', '$("#tasks").val("");')], files=LIST)
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False], 1))  # and here the correction names one that no page has
        noted = dict(LIST, **{"app.js": "/*\nadds a task\n*/\n" + JS})
        (found, _, _), calls, _ = self.web([self.claim("adds a task", "// adds a task"), self.claim('$("#task").val("");', "$('#task').val('')")], files=noted)
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False, False], 1))  # a comment and other quotation marks change nothing

    def test_what_code_refutes_without_a_question(self):
        """Seen in real records: another quotation mark, another address of a library, and a correction that still looks for a name that no page has."""
        quotes = self.claim('new Swiper(" #box", {', "new Swiper('#box', {")
        (found, _, _), calls, _ = self.web([quotes], files=LIST, place="record", record="Aim: slides\nnew Swiper(\" #box\", {")
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False], 1))
        page = dict(LIST, **{"index.html": HTML.replace("</head>", '<script src="https://unpkg.com/aos"></script>\n</head>')})
        address = self.claim('<script src="https://unpkg.com/aos"></script>', '<script src="https://unpkg.com/aos/dist/aos.js"></script>')
        (found, _, _), calls, _ = self.web([address], files=page)
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False], 1))
        for wrong, right, real in (("600px", "599px", False), ("600px", "60px", None)):
            m = dict(wrote=f"@media (max-width: {wrong}) {{", correct=f"@media (max-width: {right}) {{", place="record", why="")
            self.assertIs(O.by_code(m, None), real)
        guard = dict(LIST, **{"app.js": JS + '\nconst menu = document.querySelector(".menu");\n'})
        useless = self.claim('const menu = document.querySelector(".menu");', 'const menu = document.querySelector(".menu"); if (menu) { menu.remove(); }')
        (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", guard, {
            "web_test": lambda value, user: dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=False)], mistakes=[useless])})
        self.assertEqual(([m["real"] for m in found], unclear, [c[0] for c in calls]), ([False], True, ["program_test"]))
        self.assertIn("only a sign", " ".join(W.calls('document.querySelector(".").remove();')))
        self.assertEqual(W.calls('document.querySelector(".a").remove(); $("p.a")'), [])

    def test_a_selector_that_finds_nothing_beside_one_that_works_is_no_mistake(self):
        """Seen in a real page: `#menu, .menu { }`, where menu is a class only. Both names in one list are no mistake, the wrong sign alone is one."""
        page = '<!DOCTYPE html>\n<html><head><title>t</title></head><body><p class="menu">x</p></body></html>\n'
        for sheet, wrong in (("#menu, .menu { color: red; }", 0), (".menu,\n#menu { color: red; }", 0), ("#menu { color: red; }", 1), ("#menu, .item { color: red; }", 1),
                             (".menu { color: red; }\n#menu { margin: 0; }", 1), ("#menu .menu { color: red; }", 1)):
            self.assertEqual(sum("finds nothing" in row for row in W.missing({"index.html": page, "s.css": sheet})), wrong, sheet)

    def test_a_state_that_was_written_as_a_class(self):
        page = '<!DOCTYPE html>\n<html><head><title>t</title></head><body><a class="x" href="#">x</a></body></html>\n'
        for html, sheet, wrong in ((page, ".x a.hover { color: red; }", 1), (page, "a:hover { color: red; }", 0), (page, "a.active { color: red; }", 0),
                                   (page.replace('"x"', '"hover"'), "a.hover { color: red; }", 0), (page + '<script>x.classList.add("hover");</script>', "a.hover { color: red; }", 0)):
            self.assertEqual(sum("written with a colon" in row for row in W.missing({"index.html": html, "s.css": sheet})), wrong, sheet)

    def test_a_number_that_the_question_never_names(self):
        """Seen twice in real pages: a discount of 10% "must be 5%". The question has a 5 only as the number of a line."""
        def foreign(wrote, correct, question):
            return O.foreign_number(dict(wrote=wrote, correct=correct), question)
        question = "3. Give a discount of 10 percent above 200.\n 5. Customize the page.\n--- manual page 5 ---\nThe picture changes every 3 seconds. Show four cards. Use CDN 5.2.1."
        for wrote, correct, real in (("x * 10 / 100", "x * 5 / 100", True), ("x * 5 / 100", "x * 10 / 100", False), ("go(x, 300)", "go(x, 3000)", False), ("repeat(3, 1fr)", "repeat(4, 1fr)", False),
                                     ("repeat(7, 1fr)", "repeat(4, 1fr)", False), ("x > 250", "x > 200", False), ("i = 1", "i = 0", False), ("x * 10", "y * 5", False), ("x * 20 / 100", "x * 0.1 / 100", False),
                                     ("go(x, 900)", "go(x, 700)", True)):
            self.assertEqual(foreign(wrote, correct, question), real, (wrote, correct))
        (found, _, _), calls, _ = self.web([self.claim('$("#msg").hide(900);', '$("#msg").hide(700);')], (False, True), files=dict(LIST, **{"app.js": JS + '\n$("#msg").hide(900);\n'}))
        self.assertEqual(([m["real"] for m in found], len(calls)), ([False], 1))  # nobody is asked
        self.assertTrue(O.DENIES.search("You closed the tag. This is correct, but the facts say"))
        self.assertFalse(O.DENIES.search("The correct line has a bracket. You wrote another name."))

    def test_a_closing_tag_without_an_opening_one(self):
        """Code writes the remark. The model made `<html>` out of `</html>` in a real page, and that removed the error as well."""
        def web(page, claims=()):
            files = {"a.html": page}
            (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", files, {"web_test": lambda value, user: dict(
                script=[], tasks=[dict(task="t", action="a", steps="s", works=True)], mistakes=[self.claim(*c) for c in claims])})
            return [(m["wrote"].strip(), m["correct"].strip()) for m in found if m["real"]], unclear, len(calls)
        body = "<!DOCTYPE html>\n<html>\n<head><title>t</title></head>\n<body>\n<p>x</p>%s\n</body>%s\n</html>\n"
        self.assertEqual(web(body % ("", "")), ([], False, 1))
        self.assertEqual(web(body % ("\n</a>", "")), ([("</a>", "")], False, 1))
        self.assertEqual(web(body % ("\n</a>\n<i>z</i>\n</a>", "")), ([("</a>", "")], False, 1))  # one remark for both
        self.assertEqual(web(body % ("<b>y</b></a>", "")), ([("<p>x</p><b>y</b></a>", "<p>x</p><b>y</b>")], False, 1))
        self.assertEqual(web(body % ("", "\n</body>"), [("</body>", "<html>")]), ([("</body>", "")], False, 1))
        no_html = (body % ("", "")).replace("<html>\n", "", 1)
        self.assertEqual(web(no_html, [("</html>", "<html>")]), ([("<!DOCTYPE html>", "<!DOCTYPE html>\n<html>")], False, 1))
        self.assertEqual(web((body % ("", "")).replace("<body>\n", "", 1)), ([], True, 1))  # nobody knows where it belongs: faculty looks

    def test_a_tag_without_its_end(self):
        """Seen in a real page: the title under a picture never appeared."""
        page = '<!DOCTYPE html>\n<html><head><title>t</title></head><body>\n%s\n</body></html>\n'
        for part, wrong in (('<img src="a.png" alt="a"\n<h3>Tea</h3>', True), ('<img src="a.png" alt="a">\n<h3>Tea</h3>', False), ('<p title="a < b">x</p>', False),
                            ('<button onclick="show(\'<b>x</b>\')">x</button>', False), ('<option <%= chosen %>>x</option>', False)):
            self.assertEqual(any("no > at its end" in what for _, what in W.errors("a.html", page % part)), wrong, part)

    def test_a_long_page_gets_no_last_look(self):
        """The thoughts about a long page are always cut off. Without the question the result is the same: nothing is proven, and faculty looks."""
        def run(files):
            test = dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=False)], mistakes=[self.claim(*self.TURN)])

            def look(value, user):
                row, = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<"))
                return dict(looks=[dict(id=1, action="", wanted="", a_steps="A", a_works=True, b_steps="B", b_works=True)])
            (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", files, {"web_test": lambda value, user: test, "web_look": look})
            return [m["real"] for m in found], unclear, [c[0] for c in calls]
        self.assertEqual(run(self.TURNED), ([False], True, ["program_test", "second_look", "last_look"]))
        name = next(n for n in self.TURNED if n.endswith(".js"))
        self.assertEqual(run(dict(self.TURNED, **{name: self.TURNED[name] + "\n" + "console.log(1);\n" * 900})), ([False], True, ["program_test", "second_look"]))

    def test_an_error_that_nobody_named_costs_one_small_question(self):
        broken = dict(LIST, **{"app.js": JS.replace('$("#list").empty();\n  });', '$("#list").empty();\n  }')})

        def test(answers):
            answers = list(answers)
            return self.run_test("web_technologies_lab", broken, {"web_test": lambda value, user: dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=True)], mistakes=[]),
                                 "web_error": lambda value, user: self.assertIn("app.js, line 14", user) or answers.pop(0)})
        right = dict(line=14, correct="  14 |   });", why="You did not close the bracket.")
        (found, _, unclear), calls, _ = test([right])
        self.assertEqual(([(m["file"], m["real"], m["wrote"], m["correct"]) for m in found], unclear, len(calls)),
                         ([("app.js", True, '    $("#list").empty();\n  }', '    $("#list").empty();\n  });')], False, 2))
        (found, _, unclear), calls, _ = test([dict(right, line=1), dict(right, line=99)])  # these lines do not remove the error
        self.assertEqual((found, unclear, len(calls)), ([], True, 3))

    def test_faults_of_forms_and_handlers(self):
        def said(old, new):
            return W.missing({"form.html": FORM.replace(old, new)})
        self.assertEqual(W.missing({"form.html": FORM}), [])
        self.assertIn("without `return`", said('"return check()"', '"check()"')[0])
        self.assertIn("NO script defines it", said('"return check()"', '"return chek()"')[0])
        self.assertIn('form "register"', said('forms["reg"]', 'forms["register"]')[0])
        self.assertIn("does not compare", said('f.uname.value == ""', "x = 5)  { } if (f.uname.value == \"\"")[0])
        self.assertEqual(said("<h2>", '<h2 onclick="alert(1); this.style.color=\'red\'">'), [])
        self.assertEqual(W.missing({"form.html": FORM.replace("<html>", '<html><script src="other.js"></script>').replace("return check()", "return other()")}), [])

    def test_a_box_is_not_the_text_in_it(self):
        start = 'const box = document.getElementById("note");\n'
        for wrong in ('localStorage.setItem("note", box);', 'if (box === "") {}', "out.textContent = box;", "n = parseInt(box);", "if (box > 18) {}"):
            self.assertIn("uses the element box itself", " ".join(W.calls(start + wrong)), wrong)
        for right in ('localStorage.setItem("note", box.value);', "if (box === null) {}", "if (box) {}", "list.appendChild(box);", 'if (inbox === "") {}',
                      'function f(box) { if (box === "") {} }', 'box = "";\nif (box === "") {}'):
            self.assertEqual(W.calls(start + right), [], right)
        self.assertIn("looks for a tag <this>", " ".join(W.calls('$("this").hide();')))
        self.assertEqual(W.calls("$(this).hide(); $(document).ready(go);"), [])

    def test_faults_of_calls_and_of_a_server(self):
        from tests.planted_web import HELD, cases
        for name, sign in (("slider id", "NO page has such an id"), ("slider event", 'The name has no "on"'), ("slider timer", "calls next at once"),
                           ("post body", "req.body is undefined"), ("post field", "The names are: user"), ("post method", "NO script has a route for POST /greet"),
                           ("slider end", "lets i be exactly pics.length")):
            found = W.missing(cases()["held " + name][2])
            self.assertEqual((len(found), sign in found[0]), (1, True), name)
        for name in ("slider right", "menu right", "post right"):
            self.assertEqual(W.missing(HELD[name][1]), [])
        self.assertIn("It is an id there", W.missing(dict(LIST, **{"style.css": ".msg { color: red; }"}))[0])
        self.assertEqual(W.missing(dict(LIST, **{"style.css": ".msg { color: red; }", "app.js": JS + "\\n$('p').addClass('msg');"})), [])
        self.assertIn('similar name is "color"', W.missing(dict(LIST, **{"style.css": "#msg { colour: red; }"}))[0])
        self.assertEqual(W.missing(dict(LIST, **{"style.css": "a:hover, li::before { --my-colour: red; -webkit-box-shadow: none; scroll-margin-top: 1px; color: red } @media (max-width: 9px) { p { margin: 0 } }"})), [])
        self.assertIn("in .value", W.missing({"form.html": FORM.replace("f.pass.value.length", "f.pass.length")})[0])
        self.assertIn('always begins with "/"', W.missing({"s.js": 'if (req.url === "about") { f(); }'})[0])
        self.assertEqual(W.missing({"s.js": 'if (req.url === "/about" || req.url == "/") { f(); }'}), [])
        late = 'app.post("/a", (req, res) => { res.send(req.body.x); app.use(express.urlencoded({ extended: false })); });'
        self.assertIn("req.body is undefined", W.missing({"s.js": late})[0])  # it comes too late
        self.assertEqual(W.missing({"s.js": 'app.post("/a", express.urlencoded(), (req, res) => { res.send(req.body.x); });'}), [])
        store = 'localStorage.setItem("notes", x); show(localStorage.getItem("note"));'
        self.assertIn('NO script stores this key. Stored are: notes', W.missing({"a.js": store})[0])
        for fine in (store.replace("notes", "note"), store + 'localStorage.setItem(key, y);', store + "localStorage.note = 1;", 'show(localStorage.getItem("note"));'):
            self.assertEqual(W.missing({"a.js": fine}), [], fine)
        loop = "for (let i = 0; i <= names.length; i++) { show(names[i]); }"
        self.assertEqual((len(W.missing({"a.js": loop})), W.missing({"a.js": loop.replace("<=", "<")}), W.missing({"a.js": "for (i = 1; i <= names.length; i++) show(names[i - 1]);"})),
                         (1, [], []))
        later = "function later() { return function () { next(); }; }\nsetTimeout(later(), 10);"
        self.assertEqual(W.missing({"a.js": later}), [])  # it gives a function back
        self.assertEqual(W.missing({"a.js": 'app.get("/", f); app.get("/s/:id", g); res.send(`<form action="/s/4">`)'}), [])

    def test_a_line_that_is_only_switched_off_is_no_correction(self):
        broken = dict(LIST, **{"app.js": JS.replace('$("#list").append', '$("#lists").append')})
        line = '    $("#lists").append("<li>" + text + "</li>");'
        for off in ("    // " + line.strip(), "    /* " + line.strip() + " */", "  ;"):
            (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", broken, {"web_test": lambda value, user: dict(
                script=[], tasks=[dict(task="t", action="a", steps="s", works=False)], mistakes=[dict(kind="code", wrote=line, correct=off, why="You look for an id.", ocr_doubt=False)])})
            self.assertEqual(([m["real"] for m in found], unclear, len(calls)), ([False], True, 3), off)  # the fault stays: asked for twice, then faculty looks
        self.assertEqual(W.missing({"index.html": HTML, "app.js": JS + '\n// $("#other").hide();\n/* $("#more")\n.hide(); */'}), [])
        self.assertEqual(W.uncommented('a("http://x.y"); // no\nb(/* c\n */ 1);'), 'a("http://x.y");  \nb(\n 1);')

    def test_a_fault_that_code_sees_and_nobody_names(self):
        broken = dict(LIST, **{"app.js": JS.replace('$("#list").append', '$("#lists").append')})

        def test(*answers):
            answers = list(answers)
            return self.run_test("web_technologies_lab", broken, {
                "web_test": lambda value, user: dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=True)], mistakes=[]),
                "web_error": lambda value, user: self.assertIn('app.js, line 9: The script looks for the id "lists": NO page has it.', user) or answers.pop(0)})
        right = dict(line=9, correct='    $("#list").append("<li>" + text + "</li>");', why="You wrote `lists`, but the page has `list`.")
        (found, _, unclear), calls, _ = test(right)
        self.assertEqual(([(m["real"], m["file"], '"#lists"' in m["wrote"]) for m in found], unclear, len(calls)), ([(True, "app.js", True)], False, 2))
        guess = dict(right, correct='    $("#msg").append("<li>" + text + "</li>");')  # this id exists too, but nothing says that the student meant it
        (found, _, unclear), calls, _ = test(guess, dict(right, correct="    // nothing"))
        self.assertEqual((found, unclear, len(calls)), ([], True, 3))

    def test_a_line_that_is_not_there_is_never_asked_for_again(self):
        (found, held, _), calls, _ = self.web([self.claim("document.write(total);", "document.write(sum);")], files=LIST)
        self.assertEqual((found, held, len(calls)), ([], [], 1))

    def test_a_line_that_was_copied_badly_is_found_by_code(self):
        for wrote in ('$("#lists").append("<li>" + text + "</li>")', '$("#lists").apend("<li>" + text + "</li>");'):
            (found, _, _), calls, _ = self.web([self.claim(wrote, self.LINE.replace("#lists", "#list"))])
            self.assertEqual((found[0]["wrote"].strip(), found[0]["real"], len(calls)), (self.LINE, True, 1))

    def test_a_right_page_costs_one_request_and_a_failed_task_goes_to_faculty(self):
        found, calls, chats = self.web([], files=LIST)
        self.assertEqual((found, len(calls)), (([], [], False), 1))
        self.assertIn("<facts>", chats[0]["messages"][1]["content"])
        self.assertEqual(self.web([], files=LIST, works=False)[0], ([], [], True))

    def test_handwriting_stays_with_faculty(self):
        look = (False, True)
        (found, _, _), _, _ = self.web([self.claim(self.LINE, self.LINE.replace("#lists", "#list"))], look, files=LIST, place="record", record=self.WRONG["app.js"])
        self.assertEqual([(m["real"], m["place"], m["ocr_doubt"]) for m in found], [(True, "record", True)])

    def test_a_second_look_without_an_answer_proves_nothing(self):
        with patch.object(O, "joint", return_value=None):
            (found, _, unclear), calls, _ = self.web([self.claim(*self.TURN)], files=self.TURNED)
        self.assertEqual(([m["real"] for m in found], unclear, len(calls)), ([False], True, 1))

    def test_a_refuted_line_of_a_task_that_fails_is_looked_at_once_more(self):
        """With time to think, and with the two versions the other way round. Not when every task works."""
        def web(works, *looks):
            seen, looks = [], list(looks)

            def look(value, user):
                row, = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<"))
                seen.append(F.squeezed(row["A"]) == F.squeezed(self.TURN[0]))
                (a, b) = looks.pop(0)
                if a is None:
                    return dict(_reply=dict(done_reason="length"))
                a, b = (a, b) if seen[-1] else (b, a)
                return dict(looks=[dict(id=1, action="", wanted="", a_steps="", a_works=a, b_steps="", b_works=b)])
            test = dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=works)], mistakes=[self.claim(*self.TURN)])
            (found, _, unclear), calls, chats = self.run_test("web_technologies_lab", self.TURNED, {"web_test": lambda value, user: test, "web_look": look})
            return [m["real"] for m in found], unclear, seen, [c["think"] for c in chats]
        for looks, real, unclear in (([(True, True), (False, True)], True, False), ([(True, True), (True, True)], False, True), ([(True, True), (None, None)], False, True)):
            result = web(False, *looks)
            self.assertEqual((result[0], result[1], result[3]), ([real], unclear, [False, False, True]))
            self.assertNotEqual(*result[2])
        self.assertEqual(web(True, (True, True))[::3], ([False], [False, False]))
        self.assertEqual(web(False, (False, True))[::3], ([True], [False, False]))

    def test_a_wrong_line_with_a_useless_correction_gets_one_better_correction(self):
        """The look says that the student's line fails, and that the correction fails too."""
        wrote, useless, right = self.TURN[0], 'if (text !== " ") {', self.TURN[1]

        def web(better, *looks):
            looks = list(looks)

            def look(value, user):
                row, = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<"))
                (a, b), mine = looks.pop(0), F.squeezed(row["A"]) == F.squeezed(wrote)
                a, b = (a, b) if mine else (b, a)
                return dict(looks=[dict(id=1, action="", wanted="", a_steps="A", a_works=a, b_steps="B", b_works=b)])
            test = dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=True)], mistakes=[self.claim(wrote, useless)])
            (found, _, unclear), calls, chats = self.run_test("web_technologies_lab", self.TURNED, {
                "web_test": lambda value, user: test, "web_look": look, "line_repair": lambda value, user: self.assertIn("did_not_help", user) or dict(correct=better, why="You wrote the test the other way round.")})
            return [(m["real"], m["correct"].strip()) for m in found], [c[0] for c in calls]
        self.assertEqual(web(right, (False, False), (False, True)), ([(True, right)], ["program_test", "second_look", "line_repair", "last_look"]))
        self.assertEqual(web(right, (False, False), (False, False))[0], [(False, right)])
        self.assertEqual(web(wrote, (False, False)), ([(False, useless)], ["program_test", "second_look", "line_repair", "line_repair"]))  # no better one: nothing is shown

    def test_a_refuted_line_of_a_program_with_a_wrong_result_is_looked_at_once_more(self):
        claims = [self.claim("return a + b;", "return a * b;"), self.claim("System.out.println(area(3, 4));", "System.out.println(area(4, 3));")]

        def look(*rows):
            return [dict(id=i, tries=[dict(input="5, 6", steps="", student=s, corrected="30", wanted="30")] * 2, label_wrong=False) for i, s in enumerate(rows, 1)]
        (found, _, _), calls, chats = self.java([self.answer([("5, 6", "11", "30")], claims), self.answer([("5, 6", "30", "30")])], [look("30", "30"), look("11", "30")])
        self.assertEqual({m["wrote"].strip()[:6]: m["real"] for m in found}, {"return": True, "System": False})
        self.assertEqual([(c[0], b["think"]) for c, b in zip(calls, chats)], [("program_test", False), ("second_look", False), ("last_look", True), ("program_test", False)])

    def test_a_look_that_leaves_out_a_claim_is_asked_once_more(self):
        log = []
        with FakeOllama(script={"web_look": lambda value, user: dict(looks=[dict(id=5, action="", wanted="", a_steps="", a_works=True, b_steps="", b_works=True)])}) as fake:
            found = O.joint(fake.client, "web_look", dict(text=TASK), dict(goal="g", hard_cases=[]), "word " * 300, [dict(id=1, A="a", B="b")], "",
                            lambda stage: log.append, lambda c, first=False: None, "versions")
        self.assertEqual((found, [e["errors"] for e in log]), (None, [["looks has no entry for claim 1."]] * 2))

    JAVA = "class A {\n  static int area(int a, int b) {\n    return a + b;\n  }\n  public static void main(String[] x) {\n    System.out.println(area(3, 4));\n  }\n}"

    @staticmethod
    def tries(*rows):
        return [dict(input=i, steps="s", student=s, wanted=w) for i, s, w in rows]

    def java(self, tests, looks=()):
        tests, looks = list(tests), list(looks)
        script = {"program_test": lambda value, user: tests.pop(0), "joint_look": lambda value, user: dict(looks=looks.pop(0))}
        return self.run_test("oop_java_lab", {"A.java": self.JAVA}, script)

    def answer(self, tries, mistakes=()):
        return dict(goal="area", lines=[], tries=self.tries(*tries), mistakes=[dict(m) for m in mistakes])

    def test_a_corrected_copy_that_passes_proves_the_mistake(self):
        wrong = self.claim("return a + b;", "return a * b;")
        (found, _, unclear), calls, _ = self.java([self.answer([("5, 6", "11", "30")], [wrong]), self.answer([("5, 6", "30", "30"), ("2, 8", "16", "16")])])
        self.assertEqual(([m["real"] for m in found], unclear, [c[0] for c in calls]), ([True], False, ["program_test", "program_test"]))

    def test_two_mistakes_of_one_page_need_two_looks_each(self):
        """The model blames a right line of a page that fails for another reason. The second look has the versions the other way round."""
        speed = self.claim('$("#msg").text("");', '$("#msg").hide();')

        def web(second):
            seen = []

            def look(value, user):
                rows, mine = json.loads(user.split("<versions>")[1].split("</versions>")[0].replace("&lt;", "<")), []
                seen.append([F.squeezed(r["A"]) in (F.squeezed(self.TURN[0]), F.squeezed(speed["wrote"])) for r in rows])
                for row, first in zip(rows, seen[-1]):
                    right = len(seen) == 2 and not second and any(F.squeezed(row[k]) == F.squeezed(speed["wrote"]) for k in "AB")
                    a, b = (right, True) if first else (True, right)
                    mine.append(dict(id=row["id"], action="", wanted="", a_steps="", a_works=a, b_steps="", b_works=b))
                return dict(looks=mine)
            test = dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=False)] * 2, mistakes=[self.claim(*self.TURN), speed])
            (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", self.TURNED, {"web_test": lambda value, user: test, "web_look": look})
            self.assertEqual([not x for x in seen[0]], seen[1])
            self.assertTrue(all("turned" not in m for m in found))
            return [m["real"] for m in found], unclear, len(calls)
        self.assertEqual(web(True), ([True, True], False, 3))
        self.assertEqual(web(False), ([True, False], True, 3))

    def test_python_knows_the_branch_and_the_model_only_what_is_wanted(self):
        """89.5 takes another branch with the corrected line. The model is asked which branch is right, and not told who wrote which."""
        code = 'm = float(input())\nif m >= 90:\n    print("A")\nelif m >= 75 and m <= 89:\n    print("B")\nelse:\n    print("C")'
        claim = self.claim("elif m >= 75 and m <= 89:", "elif m >= 75:")

        def run(right):
            tests = [[claim], [], []]

            def look(value, user):
                self.assertIn("[LINE 1]", user)
                self.assertNotIn("m <= 89", user)
                rows = json.loads(user.split("<branches>")[1].split("</branches>")[0])
                self.assertEqual([(r["input"], {r["A"], r["B"]}) for r in rows], [("m = 89.5", {'print("B")', 'print("C")'})])
                return dict(looks=[dict(id=r["id"], wanted="", a_right=right in r["A"], b_right=right in r["B"]) for r in rows])
            (found, _, _), calls, _ = self.run_test("data_structures_lab", {"a.py": code}, {
                "program_test": lambda value, user: self.answer([("80", "B", "B")], tests.pop(0)), "branch_look": look})
            return [m["real"] for m in found], [c[0] for c in calls][:2]
        self.assertEqual(run("B"), ([True], ["program_test", "second_look"]))
        self.assertEqual(run("C"), ([False], ["program_test", "second_look"]))
        self.assertEqual(run("print")[0], [False])  # both are right: no mistake

    def test_a_name_that_no_page_has_anything_like_goes_to_faculty_without_a_question(self):
        broken = dict(LIST, **{"app.js": JS + '\n$("#zebra").hide();\n'})
        (found, _, unclear), calls, _ = self.run_test("web_technologies_lab", broken, {
            "web_test": lambda value, user: dict(script=[], tasks=[dict(task="t", action="a", steps="s", works=True)], mistakes=[])})
        self.assertEqual((found, unclear, len(calls)), ([], True, 1))

    def test_a_correction_that_the_first_one_makes_needless_is_left_out(self):
        claims = [self.claim("return a + b;", "return a * b;"), self.claim("System.out.println(area(3, 4));", "System.out.println(area(3, 4) + 5);")]
        seen = []

        def look(*rows):
            return [dict(id=i, tries=[dict(input="5, 6", steps="", student=s, corrected="30", wanted="30")] * 2, label_wrong=False) for i, s in enumerate(rows, 1)]
        for needed, second in ((False, look("30")), (True, look("25"))):
            (found, _, _), calls, chats = self.java([self.answer([("5, 6", "11", "30")], claims), self.answer([("5, 6", "30", "30")])], [look("11", "11"), second])
            self.assertEqual({m["wrote"].strip()[:6]: m["real"] for m in found}, {"return": True, "System": needed})
            self.assertEqual([c[0] for c in calls], ["program_test", "second_look", "second_look", "program_test"])
            self.assertIn("return a * b;", chats[2]["messages"][1]["content"])  # the first correction is in place

    def test_a_correction_of_four_lines_is_kept(self):
        four = "static int area(int a, int b) {\nreturn a + b;\n}\npublic static void main(String[] x) {"
        answer = dict(mistakes=[self.claim(four, four.replace("+", "*"))])
        O.settle(answer, self.JAVA)
        self.assertEqual(len(answer["mistakes"]), 1)

    def test_a_correction_that_only_adds_a_comment_is_none(self):
        def left(wrote, correct, python):
            return O.without_remarks(dict(wrote=wrote, correct=correct), python)["correct"]
        self.assertEqual(left("return a + b;", "return a + b; // the formula is wrong", False), "return a + b;")
        self.assertEqual(left("x = a", "x = a + b  # both\n# Correction: add b", True), "x = a + b")
        self.assertEqual(left('print("#1")', 'print("#2")', True), 'print("#2")')
        self.assertEqual(left("x = a  # sum", "x = a + b  # sum", True), "x = a + b  # sum")  # the student's own comment stays
        self.assertEqual(left("print(x)", "# print(x)", True), "# print(x)")
        found = self.java([self.answer([("5, 6", "11", "30")], [self.claim("return a + b;", "return a + b;\n// Correction needed")])])[0]
        self.assertEqual((found[0], found[2]), ([], True))  # faculty looks

    def test_two_claims_share_one_look(self):
        claims = [self.claim("return a + b;", "return a * b;"), self.claim("System.out.println(area(3, 4));", "System.out.println(area(4, 3));")]
        look = [dict(id=1, tries=[dict(input="5, 6", steps="", student="11", corrected="30", wanted="30")] * 2, label_wrong=False),
                dict(id=2, tries=[dict(input="5, 6", steps="", student="30", corrected="30", wanted="30")] * 2, label_wrong=False)]
        (found, _, _), calls, chats = self.java([self.answer([("5, 6", "11", "30")], claims), self.answer([("5, 6", "30", "30")])], [look])
        self.assertEqual({m["wrote"].strip()[:6]: m["real"] for m in found}, {"return": True, "System": False})
        self.assertEqual([c[0] for c in calls], ["program_test", "second_look", "program_test"])
        self.assertIn('"id":2', chats[1]["messages"][1]["content"])

    def test_the_limit_holds_when_the_model_never_agrees_with_itself(self):
        lines = ["return a + b;", "System.out.println(area(3, 4));", "static int area(int a, int b) {"]
        tests = [self.answer([(f"{i}, 6", "11", "30")], [self.claim(lines[i % 3], lines[i % 3].replace("a", f"a{i}", 1))]) for i in range(40)]
        look = [[dict(id=1, tries=[dict(input="5, 6", steps="", student="11", corrected="30", wanted="30")] * 2, label_wrong=False)]] * 40
        (found, _, unclear), calls, _ = self.java(tests, look)
        self.assertLessEqual(len(calls), O.ROUNDS * 3)
        self.assertTrue(unclear)  # faculty decides


class Repairs(unittest.TestCase):
    def answer(self):
        def dims(*refs):
            return [dict(id=f"D{i}", score=12 + i, evidence_refs=list(r)) for i, r in enumerate(refs, 1)]
        return dict(faculty_view=dict(
            experiments=[dict(experiment_id="Week 4", requirements=[dict(evidence_refs=["C1", "E1"])], marks=dict(dimensions=dims(["E1"], ["C1"], ["R2"], ["I1"], ["R1", "R9", "E1"])))],
            evidence=[dict(id="E1", location=dict(source="report", page=2), finding="The page shows a form.", basis="verified", experiment_id="Week 4", dimensions=["D1"])],
            inconsistencies=[dict(id="I1", type="report_vs_code", description="The ids differ.", severity="minor", locations=[dict(source="report", page=3)])],
            concepts_understood=[], concepts_needing_practice=[dict(concept="ids", evidence_refs=["C1"])],
            viva_questions=[dict(question="?", related_refs=["C1", "I1"])]))
    CODE = dict(issues=[dict(issue_id="C1", category="logic", location=dict(file_or_cell="app.js", line_start=4, line_end=4), description="The id is wrong.",
                             severity="minor", basis="verified")])
    TEXT = dict(sections=[dict(section_id=f"R{i}", pages=[i]) for i in (1, 2, 3)])

    def test_every_reference_gets_its_evidence_and_no_mark_changes(self):
        answer = self.answer()
        R.mend(answer, self.CODE, self.TEXT)
        x, view = answer["faculty_view"]["experiments"][0], answer["faculty_view"]
        self.assertEqual([d["evidence_refs"] for d in x["marks"]["dimensions"]], [["E1"], ["E2"], ["E1"], ["E3"], ["E4", "R9", "E1"]])
        self.assertEqual([d["score"] for d in x["marks"]["dimensions"]], [13, 14, 15, 16, 17])
        self.assertEqual(x["requirements"][0]["evidence_refs"], ["E2", "E1"])
        self.assertEqual([(e["finding"], e["location"], e["dimensions"]) for e in view["evidence"][1:]], [
            ("The id is wrong.", dict(source="code_file", file="app.js", line_start=4, line_end=4), ["D2"]), ("The ids differ.", dict(source="report", page=3), ["D4"]),
            (R.PAGE_ONLY, dict(source="report", page=1, report_section_id="R1"), ["D5"])])
        self.assertEqual((view["concepts_needing_practice"][0]["evidence_refs"], view["viva_questions"][0]["related_refs"]), (["E2"], ["E2", "I1"]))
        R.mend(answer, self.CODE, self.TEXT)
        self.assertEqual(len(view["evidence"]), 4)  # a second time changes nothing

    def complete(self, given, check=lambda a: []):
        answer, s, log = self.answer(), Submission(), []
        s.add_file("app.js", JS)
        x, = answer["faculty_view"]["experiments"]
        x["completion"] = "partial"
        for d in x["marks"]["dimensions"]:
            d.update(name="n", rationale="The page shows it.", evidence_refs=[] if d["id"] in ("D3", "D4") else ["E1"])
        with FakeOllama(script={"evidence": lambda value, user: dict(evidence=given)}) as fake:
            R.complete(fake.client, "s", "word " * 300, answer, s, dict(self.TEXT, page_count=3), check, log.append, lambda c, first=False: None)
            self.assertIn("- D3 (n), 15 of 20", fake.chats()[0]["messages"][1]["content"])
        return answer["faculty_view"], [d["evidence_refs"] for d in x["marks"]["dimensions"]], log

    def test_a_mark_without_a_place_costs_one_short_question(self):
        view, refs, log = self.complete([dict(dimension="D3", source="report", page=2, finding="The result."), dict(dimension="D4", source="code_file", file="app.js",
                                         line_start=999, finding="The code."), dict(dimension="D4", source="report", page=8, finding="No such page."),
                                         dict(dimension="D1", source="report", page=1, finding="Nobody asked.")])
        self.assertEqual(refs, [["E1"], ["E1"], ["E2"], ["E3"], ["E1"]])
        self.assertEqual([e["location"] for e in view["evidence"][1:]], [dict(source="report", page=2), dict(source="code_file", file="app.js")])
        self.assertEqual((len(log), [d["score"] for d in view["experiments"][0]["marks"]["dimensions"]]), (1, [13, 14, 15, 16, 17]))

    def test_an_answer_of_no_use_changes_nothing(self):
        for given, check in (([], lambda a: []), ([dict(dimension="D3", source="report", page=2, finding="x")], lambda a: ["wrong"])):
            view, refs, log = self.complete(given, check)
            self.assertEqual((len(view["evidence"]), len(log)), (1, 1))

    def test_a_malformed_answer_is_left_alone(self):
        for answer in ({}, dict(faculty_view=None), dict(faculty_view=dict(evidence=[{}], experiments=3)), []):
            R.mend(answer, self.CODE, self.TEXT)

    def test_the_first_answer_is_repaired_only_in_v0(self):
        schema = dict(type="object", properties=dict(a=dict(type="integer"), match={}))
        for early, requests in ((False, 2), (True, 1)):
            log = []
            with FakeOllama(script={"manual_match": lambda value, user: dict(a=1)}) as fake:
                def repair(answer):
                    answer["a"] = 2
                    return True
                done = ask(fake.client, "s", "word " * 300, schema, lambda a: [] if a["a"] == 2 else ["a is wrong"],
                           log.append, lambda c, first=False: None, repair, early=early)
            self.assertEqual((done["a"], len(log), log[-1]["result"]), (2, requests, "ok_after_repair"))

    def test_the_code_reader(self):
        s = Submission()
        s.add_file("app.js", JS)
        issue = dict(basis="inferred", location=dict(file_or_cell="app.js", line_start=90, line_end=95))
        self.assertTrue(R.fix(dict(issues=[issue]), s))
        self.assertEqual((issue["location"], "inferred_from" in issue), (dict(file_or_cell="app.js"), True))
        self.assertFalse(R.fix(dict(issues=[issue]), s))


def planted_page(rows):
    with tempfile.TemporaryDirectory() as folder:
        planted.draw(["\n".join(f"row {i} of the record" for i in range(rows))], Path(folder, "a.pdf"))
        return Path(folder, "a.pdf").read_bytes()


class Pages(unittest.TestCase):
    PDF = text_pdf([["one"], ["two"], ["three"]])

    def test_the_next_page_is_ready_and_every_picture_is_the_same(self):
        asked = []

        def renderer(pdf, page, edge):
            asked.append((page, edge))
            return f"{page}/{edge}"
        ahead = Ahead(renderer=renderer)
        self.addCleanup(ahead.close)
        self.assertEqual([ahead(self.PDF, 1, 1800), ahead(self.PDF, 1, 1400), ahead(self.PDF, 2, 1800), ahead(self.PDF, 3, 1800)], ["1/1800", "1/1400", "2/1800", "3/1800"])
        self.assertEqual(sorted(asked), [(1, 1400), (1, 1800), (2, 1800), (3, 1800)])  # nothing twice, and no page 4
        other = text_pdf([["x"], ["y"]])
        self.assertEqual([ahead(other, 1, 1800), ahead(other, 2, 1800)], ["1/1800", "2/1800"])

    def test_nothing_is_prepared_before_the_model_runs(self):
        asked = []
        ahead = Ahead(lambda: False, lambda pdf, page, edge: asked.append(page))
        self.addCleanup(ahead.close)
        ahead(self.PDF, 1, 1800)
        time.sleep(.05)
        self.assertEqual(asked, [1])

    def test_a_stuck_page_is_read_in_halves_and_loses_no_chance(self):
        asked, page = [], planted_page(28)

        class Stuck:
            settings, peak_gpu_mib, metrics = {"model": "x"}, None, {}

            def __init__(self, reads):
                self.reads = reads

            def recognize(self, image):
                asked.append("halves" if isinstance(image, tuple) else "page")
                if self.reads(image):
                    return "text"
                raise ValueError("stuck")

        def read(reads, views, pdf=page):
            asked.clear()
            with tempfile.TemporaryDirectory() as folder:
                doc, _ = extract(pdf, Path(folder), Stuck(reads), renderer=lambda pdf, page, edge: b"x", views=views)
            return [(p["status"], p.get("retried")) for p in doc["pages"]], list(asked)
        self.assertEqual(read(lambda i: True, with_halves), ([("ok", None)], ["page"]))
        self.assertEqual(read(lambda i: isinstance(i, tuple), with_halves), ([("ok", "two halves")], ["page", "halves"]))
        old = read(lambda i: False, images)[1]
        self.assertEqual(read(lambda i: False, with_halves), ([("failed", None)], ["page", "halves", *old[1:]]))  # every image of before is still tried
        self.assertEqual(read(lambda i: False, lambda *a: with_halves(*a, cut=lambda *b: None))[1], old)

    def test_the_halves_are_the_whole_page_and_no_line_is_cut(self):
        import cv2
        import numpy as np
        from pipeline.crop import crop_page, native_render
        from pipeline.crop_short import writing
        for rows in (28, 6):
            pdf = planted_page(rows)
            whole = crop_page(native_render(pdf, 1), 1800)[0]
            parts = [cv2.imdecode(np.frombuffer(p, np.uint8), cv2.IMREAD_COLOR) for p in half_render(pdf, 1, 1800)]
            self.assertTrue(np.array_equal(np.vstack(parts), whole))
            self.assertLess(writing(whole)[parts[0].shape[0]], .01)
            photo = [cv2.imdecode(np.frombuffer(p, np.uint8), cv2.IMREAD_COLOR) for p in half_render(pdf, 1, 1800, True)]
            self.assertTrue(np.array_equal(np.vstack(photo), cv2.imdecode(np.frombuffer(render(pdf, 1, 1800), np.uint8), cv2.IMREAD_COLOR)))
        self.assertIsNone(half_render(pdf[:50], 1, 1800))
        used = []
        for status in ("cropped", "fallback"):
            list(with_halves(b"", 1, 1000, lambda *a: (b"x", dict(status=status)), {}, cut=lambda pdf, page, edge, whole: used.append(whole)) if status == "fallback" else
                 itertools.islice(with_halves(b"", 1, 1000, lambda *a: (b"x", dict(status=status)), {}, cut=lambda pdf, page, edge, whole: used.append(whole) or (b"u", b"l")), 2))
        self.assertEqual(used, [True, False])

    def test_the_text_of_both_halves_or_nothing(self):
        class Worker(V.QuickPages):
            def __init__(self):
                self.worker = None
        said = {b"upper": "Aim: add", b"lower": "Sum = 6"}

        def answer(self, image, deadline):
            if image not in said:
                raise TimeoutError
            return said[image]
        with patch("portal_run.Pages.recognize_until", answer):
            self.assertEqual(Worker().recognize_until((b"upper", b"lower"), 9), "Aim: add\nSum = 6")
            with self.assertRaises(TimeoutError):
                Worker().recognize_until((b"upper", b"x"), 9)


def table(*rows, more=""):
    """A table as PaddleOCR writes it."""
    style = "style='text-align: center; word-wrap: break-word;'"
    return ("<table border=1 style='margin: auto; word-wrap: break-word;'>" + "".join("<tr>" + "".join(
        c if c.startswith("<td") else f"<td {style}>{c}</td>" for c in r) + "</tr>" for r in rows) + "</table>" + more)


class Tables(unittest.TestCase):
    """The model reads a table of the record as text with bars. What is stored does not change."""

    def test_a_table_becomes_one_line_for_each_row(self):
        self.assertEqual(as_text("Output:\n" + table(["Name", "Phone", "City"], ["Asha", "", "Guntur"], ["a &lt; b", " 12\n 3", ""], more="\nEnd")),
                         "Output:\n\nName | Phone | City\nAsha |  | Guntur\na < b | 12 3 | \n\nEnd")

    def test_a_cell_over_two_columns_or_rows_keeps_the_others_in_place(self):
        wide = table(["<td colspan=\"2\">Marks</td>", "Total"], ["20", "30", "50"])
        self.assertEqual(as_text(wide).strip().splitlines(), ["Marks |  | Total", "20 | 30 | 50"])
        high = table(["<td rowspan=2>Asha</td>", "DBMS", "69"], ["OS", "18"], ["Ravi", "CN", "86"])
        self.assertEqual(as_text(high).strip().splitlines(), ["Asha | DBMS | 69", " | OS | 18", "Ravi | CN | 86"])

    def test_program_lines_and_the_students_own_tables_stay(self):
        code = table(["1", "int a = 5;"], ["2", "if (a &gt; 3) {"])
        self.assertEqual(as_text(code), F.table_lines(code))
        self.assertNotIn("|", as_text(code))
        self.assertEqual(as_text(table(["one"], ["two"])).strip(), "one\ntwo")
        for own in ("<table>\n<tr><td>DBMS</td><td>69</td></tr>\n</table>", "no table", ""):
            self.assertEqual(as_text(own), own)

    def test_the_model_reads_text_and_the_stored_page_stays(self):
        page = "Aim: marks\n" + table(["Subject", "Total"], ["DBMS", "69"])
        ocr = dict(pages=[dict(page=1, status="ok", text=page), dict(page=2, status="unread", text="")])
        stored = dict(sections=[dict(text=page, pages=[1]), dict(text="[illegible]", pages=[2])])
        batch = V.QuickReading.__new__(V.QuickReading)
        batch.typed = Submission()
        batch.typed.add_file("app.js", "let totl = 5;")
        with patch.object(V.ReadOnce, "read_again", return_value=(ocr, stored, None, [])):
            now, reading, words, _ = batch.read_again("S1", {}, None, ocr)
        self.assertEqual((now["pages"][0]["text"], reading["sections"][0]["text"]), ("Aim: marks\n\nSubject | Total\nDBMS | 69\n",) * 2)
        self.assertEqual((ocr["pages"][0]["text"], stored["sections"][0]["text"], reading["sections"][1]["text"]), (page, page, "[illegible]"))
        self.assertEqual(words.typed, {"let", "totl", "5"})

    def test_a_misspelt_word_of_the_record_is_shown_only_when_it_was_typed_too(self):
        words = V.TypedWords({1: "the funtion\nthe funtion prints"}, "// my funtion\nfunction go() {}")
        claim = dict(kind="spelling", place="record", page=1, wrote="the funtion prints", correct="the function prints")
        self.assertTrue(words.word(claim, [1]))
        self.assertIsNone(V.TypedWords({1: "the funtion\nthe funtion prints"}, "function go() {}").word(claim, [1]))  # twice on paper: the engine can repeat its error


class Goal(unittest.TestCase):
    """A hard case that contradicts the question blames the right line of a whole class."""

    def cases(self, question, *cases):
        return O.sure_goal(dict(goal="g", hard_cases=list(cases)), question)["hard_cases"]

    def test_the_limit_itself_is_not_below_the_limit(self):
        for question, wrong, right in (("A bill that is empty or below 0 shows \"Enter a valid bill\".", "bill 0 shows Enter a valid bill", '0 itself is not "below 0"'),
                                       ("Read a speed. Above 80 it prints \"Too fast\", otherwise \"OK\".", "80 prints Too fast", '80 itself is not "Above 80"'),
                                       ("A number that is empty, below 1 or above 6 shows \"Not possible\".", "1 gives \"Not possible\"", '1 itself is not "below 1"')):
            self.assertEqual(self.cases(question, wrong, "x"), [right, "x"])

    def test_right_cases_stay(self):
        for question, *cases in (("A bill that is empty or below 0 shows \"Wrong\".", "-5 shows Wrong", "a bill below 0 shows Wrong", "empty gives Wrong", "0 gives 0.00", "10 shows Wrong"),
                                 ("It throws an exception when the age is under 18 and prints \"Welcome\" otherwise.", "18 prints Welcome", "age 17 throws an exception"),
                                 ("Print \"Child\" for an age below 13, \"Teen\" for 13 to 19 and \"Adult\" above 19.", "12 gives Child", "13 gives Teen", "19 gives Teen"),
                                 ("Marks of 40 or more or above 40 show \"Pass\".", "40 gives Pass"), ("Below 1 it shows \"No\".", "0 shows No", "1.5 shows No"), ("", "0 shows No")):
            self.assertEqual(self.cases(question, *cases), cases)


class Values(unittest.TestCase):
    """What a JavaScript name holds (web_values.py)."""
    TWO = '<input type="number" id="a"><input type="number" id="b">'

    def said(self, code, page=""):
        return V_.rows(code, {"a.html": page} if page else {})

    def test_a_text_is_no_number(self):
        for code, page in (("let a = prompt('a');\nlet b = prompt('b');\nalert(a + b);\nalert(a * b);", ""),
                           ("const a = document.getElementById('a').value;\nconst b = document.getElementById('b').value;\nout(a + b);", self.TWO),
                           ("const a = $('#a').val();\nconst b = $('#b').val();\nif (a > b) alert(a);", self.TWO),
                           ("const a = Number(document.getElementById('a').value);\nconst b = document.getElementById('b').value;\nout(a + b);", ""),
                           ("const l = [{ id: 1 }, { id: 2 }];\nconst id = req.params.id;\nconst x = l.find(i => i.id === id);", ""),
                           ("const n = prompt('n');\nif (n === 5) alert('five');", "")):
            rows = self.said(code, page)
            self.assertEqual((len(rows), "NO script" in rows[0]), (1, True), code)

    def test_what_works_is_not_reported(self):
        for code in ("const a = Number(prompt('a'));\nconst b = +document.getElementById('b').value;\nout(a + b, a > b);",
                     "let a = prompt('a');\na = Number(a);\nlet b = Number(prompt('b'));\nout(a + b);",
                     "let a = prompt('a');\nlet b = prompt('b');\nout('Hi ' + a + b);", "function f(a, b) { return a + b; }\nlet a = prompt('a');\nlet b = prompt('b');\nout(a * b);",
                     "const l = [{ id: 1 }];\nconst id = req.params.id;\nl.find(i => i.id == id);", "const l = [{ id: '1' }];\nconst id = req.params.id;\nl.find(i => i.id === id);",
                     "const n = localStorage.getItem('n');\nif (n === null || n === undefined) out(1);", "const n = localStorage.getItem('n');\nif (n == undefined) out(1);",
                     "const r = $('ul').find('li');\nif (r === null) out(1);", "const l = all.filter(x => x > 1);\nif (l.length) out(1);"):
            self.assertEqual(self.said(code), [], code)
        self.assertNotIn("NO script", self.said("let a = prompt('first');\nlet b = prompt('last');\nalert(a + b);")[0])  # two names may be joined

    def test_nothing_a_list_and_a_box(self):
        for code, word in (("const n = localStorage.getItem('n');\nif (n === undefined) out(1);", "null, never undefined"),
                           ("const u = users.find(x => x.id === 3);\nif (u === null) out(1);", "undefined, never null"),
                           ("const u = users.filter(x => x.id === 3);\nif (!u) out(1);", "does not see an empty list"),
                           ("$('#a').on('keyup', function () {\n  const t = $(this).text();\n});", "is always empty"),
                           ("const t = document.getElementById('a').textContent;", "is always empty")):
            rows = self.said(code, self.TWO)
            self.assertEqual(len(rows), 1, code)
            self.assertIn(word, rows[0])
        self.assertEqual(self.said("const t = document.getElementById('a').textContent;", '<p id="a">x</p>'), [])

    def test_the_line_is_found(self):
        files = {"a.html": self.TWO + "<script src='a.js'></script>", "a.js": "// n === undefined\nconst n = localStorage.getItem('n');\nlocalStorage.setItem('n', 1);\nif (n  === undefined) out(1);"}
        row, = [r for r in W.missing(files) if "never undefined" in r]
        self.assertEqual(W.where(row, files), ("a.js", 4))

    def test_two_lines_that_change_places_are_one_mistake(self):
        files = {"a.js": "if (book) {\n    return res.send(\"no\");\n  }\n  res.json(book);\nend();"}
        a = dict(place="file", file="a.js", wrote='    return res.send("no");', correct="    return res.json(book);", why="x")
        b = dict(a, wrote="  res.json(book);", correct='  res.send("no");', why="The two answers are in the wrong places.")
        one, = O.exchanged([a, b], files)
        self.assertEqual((one["wrote"], one["correct"], one["why"]), ('    return res.send("no");\n  }\n  res.json(book);', '    return res.json(book);\n  }\n  res.send("no");', b["why"]))
        for other in (dict(b, correct="  res.end();"), dict(b, place="record"), dict(b, file="b.js"), dict(b, wrote="  res.json(x);")):
            self.assertEqual(O.exchanged([a, other], files), [a, other])


class OwnParts(unittest.TestCase):
    """The parts of a report that Python writes. The model cannot correct them, so they may never cost a report."""

    def test_a_line_that_must_go_does_not_cost_the_report(self):
        row = dict(question="Q1", title="Sum", place="record", page=2, cell_index=None, file=None, kind="code", wrote=")", why="There is one closing bracket `)` too many.",
                   correct="", shown_to_student=False, reason="unsure")
        long = dict(row, wrote="", correct="x = 1\n" * 90, why="This is wrong. " * 30, shown_to_student=True)
        shown = {k: v for k, v in long.items() if k not in ("shown_to_student", "reason")}
        answer = dict(faculty_view=dict(mistakes=[row, long]), student_view=dict(mistakes=[shown], overall_summary="Good work. " * 80, viva_task="Why?"))
        R.fitted(answer)
        first, second = answer["faculty_view"]["mistakes"]
        self.assertEqual((first["wrote"], first["correct"], first["why"]), (")", "(delete this line)", row["why"]))
        self.assertEqual((second["wrote"], second["why"][-16:]), ("(nothing written)", "This is wrong. …"))
        self.assertEqual({k: second[k] for k in shown}, answer["student_view"]["mistakes"][0])
        self.assertEqual(answer["student_view"]["viva_task"], "Why?")
        self.assertEqual((row["correct"], len(long["correct"])), ("", 540))  # the list itself stays as it was found
        views = SCHEMAS["output_schema"]["properties"] if "output_schema" in SCHEMAS else load_json(read(KIT / "output_schema.json"))["properties"]
        for view in ("faculty_view", "student_view"):
            rule = views[view]["properties"]["mistakes"]
            self.assertEqual([e.message for e in jsonschema.Draft202012Validator(rule).iter_errors(answer[view]["mistakes"])], [])
        self.assertLessEqual(len(answer["student_view"]["overall_summary"]), 560)

    def test_what_fits_is_not_touched(self):
        row = dict(wrote="pritn(a)", correct="print(a)", why="A name is misspelt.")
        answer = dict(faculty_view=dict(mistakes=[row]), student_view=dict(mistakes=[row], overall_summary="Good.", viva_task="Why?"))
        before = json.dumps(answer)
        R.fitted(answer)
        self.assertEqual(json.dumps(answer), before)
        R.fitted(dict(faculty_view=None))  # a malformed answer is left to the schema

    def test_the_same_request_is_not_sent_twice(self):
        schema = dict(type="object", properties=dict(a=dict(type="integer"), match={}))
        for early, asked in ((True, 2), (False, 3)):
            log = []
            with FakeOllama(script={"manual_match": lambda value, user: dict(a=1)}) as fake:
                self.assertRaisesRegex(Review, f"{asked} times", ask, fake.client, "s", "word " * 300, schema, lambda a: ["a is wrong"], log.append,
                                       lambda c, first=False: None, early=early)
                self.assertEqual(len(log), asked)


class Window(unittest.TestCase):
    def test_the_model_is_loaded_once(self):
        long = "word " * 90000
        for client, sizes in ((V.TextOnly, [40960, 131072, 40960]), (V.OneWindow, [65536, 131072, 131072])):
            with FakeOllama() as fake:
                mine, used = client("fake:1b", fake.client.url, timeout=20), []
                for text in ("word " * 300, long, "word " * 300):
                    ask(mine, "s", text, dict(type="object", properties=dict(match={})), lambda a: [], lambda e: used.append(e["num_ctx"]), lambda c, first=False: None)
            self.assertEqual(used, sizes)

    def test_the_first_version_is_one_setting_away(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder, "settings.json")
            path.write_text('{"v0": "0.1"}')
            self.assertEqual(options(path)["v0"], "0.1")
            path.write_text('{"v0": "0.9"}')
            self.assertRaises(ValueError, options, path)
        self.assertEqual((options()["v0"], V.VERSION), ("0.4", "0.4"))
        self.assertEqual(V.READINGS, {"0.1": V.OnePaddleReading, "0.2": V.QuickReading, "0.3": V.ShortReading, "0.4": V.StepReading})
        self.assertEqual((V.OnePaddleReading.__mro__[1], V.QuickReading.__mro__[1]), (V.ReadOnce, V.OnePaddleReading))


class Folder(unittest.TestCase):
    """Finished submissions."""

    def test_a_folder_that_others_can_read_is_not_used(self):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder).chmod(0o755)
            with patch.dict("os.environ", RGUKT_REVIEW_CACHE=folder):
                self.assertIsNone(V.Finished().root)

    def test_only_its_own_files_are_removed(self):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder).chmod(0o700)
            with patch.dict("os.environ", RGUKT_REVIEW_CACHE=folder):
                done, other = V.Finished(), Path(folder, "review-other")
                other.write_text("{}")
                done.used = [Path(folder, "review-v0-a")]
                done.keep(type("S", (), dict(done=dict(status="DRAFT"))))
                self.assertEqual(json.loads(done.used[0].read_text()), dict(status="DRAFT"))
                done.clear()
                self.assertEqual([p.name for p in Path(folder).iterdir()], ["review-other"])


if __name__ == "__main__":
    unittest.main()
