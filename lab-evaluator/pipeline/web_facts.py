"""Facts about HTML, CSS and JavaScript that code can read from the text. Nothing is opened in a browser and nothing is run."""
import collections
import difflib
import html
from html.parser import HTMLParser
from pathlib import Path
import re

from . import web_values
from .web_check import script_error

EMPTY = set("area base br col embed hr img input link meta source track wbr param".split())
MAY_STAY_OPEN = set("li p td th tr thead tbody tfoot dt dd option html head body colgroup".split())
PAGES, STYLES, SCRIPTS = (".html", ".htm"), (".css",), (".js",)
KNOWN = re.compile(r"jquery|bootstrap|popper|gsap|scrolltrigger|animate|anime|\baos\b|swiper|slick|three|lodash|moment|chart|font-?awesome|react|vue|angular|d3|normalize|tailwind", re.I)
LONG_LINE, LARGE = 1000, 15000
BUILT_IN = set("alert confirm prompt parseInt parseFloat Number String Boolean isNaN setTimeout setInterval clearInterval clearTimeout if for while switch function return $ jQuery "
               "open close print focus scrollTo eval Date Math require fetch".split())


STYLE = set("""accent-color align-content align-items align-self all animation animation-delay animation-direction animation-duration animation-fill-mode animation-iteration-count
animation-name animation-play-state animation-timing-function appearance aspect-ratio backdrop-filter backface-visibility background background-attachment background-blend-mode
background-clip background-color background-image background-origin background-position background-position-x background-position-y background-repeat background-size block-size border
border-bottom border-bottom-color border-bottom-left-radius border-bottom-right-radius border-bottom-style border-bottom-width border-collapse border-color border-image border-left
border-left-color border-left-style border-left-width border-radius border-right border-right-color border-right-style border-right-width border-spacing border-style border-top
border-top-color border-top-left-radius border-top-right-radius border-top-style border-top-width border-width bottom box-shadow box-sizing break-after break-before break-inside
caption-side caret-color clear clip clip-path color column-count column-gap column-rule column-width columns contain content counter-increment counter-reset cursor direction display
empty-cells fill filter flex flex-basis flex-direction flex-flow flex-grow flex-shrink flex-wrap float font font-display font-family font-feature-settings font-kerning font-size
font-stretch font-style font-variant font-weight gap grid grid-area grid-auto-columns grid-auto-flow grid-auto-rows grid-column grid-column-end grid-column-gap grid-column-start grid-gap
grid-row grid-row-end grid-row-gap grid-row-start grid-template grid-template-areas grid-template-columns grid-template-rows height hyphens inset isolation justify-content justify-items
justify-self left letter-spacing line-break line-height list-style list-style-image list-style-position list-style-type margin margin-block margin-bottom margin-inline margin-left
margin-right margin-top mask mask-image max-height max-width min-height min-width mix-blend-mode object-fit object-position opacity order orphans outline outline-color outline-offset
outline-style outline-width overflow overflow-anchor overflow-wrap overflow-x overflow-y overscroll-behavior padding padding-block padding-bottom padding-inline padding-left
padding-right padding-top page-break-after page-break-before page-break-inside perspective perspective-origin place-content place-items place-self pointer-events position quotes resize
right rotate row-gap scale scroll-behavior scroll-margin scroll-padding scroll-snap-align scroll-snap-type scrollbar-color scrollbar-width shape-outside src stroke stroke-width tab-size
table-layout text-align text-align-last text-decoration text-decoration-color text-decoration-line text-decoration-style text-indent text-justify text-orientation text-overflow
text-rendering text-shadow text-transform text-wrap top touch-action transform transform-origin transform-style transition transition-delay transition-duration transition-property
transition-timing-function translate unicode-bidi unicode-range user-select vertical-align visibility white-space widows width will-change word-break word-spacing word-wrap writing-mode
z-index zoom""".split())
STATES = {"hover", "focus", "visited", "checked", "first-child", "last-child"}  # with a colon they are a state. As a class nobody needs these names
WRITTEN = set("text password email number tel url search date time".split()) | {""}  # boxes for typing. A group of radio buttons does have a length


def styles(name, text):
    """Properties with a typing mistake: the same number of parts as a known one, and almost the same letters. A name that is only new here is left alone."""
    plain = re.sub(r"/\*.*?\*/|\"[^\"\n]*\"|'[^'\n]*'", lambda m: "\n" * m[0].count("\n"), text, flags=re.S)
    rows = []
    for m in re.finditer(r"(?:^|[{;])\s*([a-zA-Z][\w-]*)\s*:(?!:)[^{};]*(?=[;}])", plain):
        prop = m[1].lower()
        alike = [p for p in STYLE if p.count("-") == prop.count("-") and abs(len(p) - len(prop)) < 2]
        if prop not in STYLE and (near := difflib.get_close_matches(prop, alike, 1, .8)):
            rows.append(f"{name}: the property \"{m[1]}\" does not exist, so NO page shows it. A property with a similar name is \"{near[0]}\".")
    return rows


class Page(HTMLParser):
    def __init__(self, text):
        super().__init__(convert_charrefs=True)
        self.open, self.wrong, self.ids, self.classes = [], [], collections.Counter(), set()
        self.linked, self.scripts, self.inside = [], [], None  # inside: the text of the script that is being read, and its line
        self.boxes = []  # names and ids of boxes for typing
        self.names, self.handlers = set(), []  # form and field names, and (line, event, code) of handlers in tags
        self.feed(text)
        self.close()
        self.wrong += [(line, f"<{tag}> is never closed") for tag, line in self.open if tag not in MAY_STAY_OPEN]

    def handle_starttag(self, tag, attributes):
        line, found = self.getpos()[0], {k: v or "" for k, v in attributes}
        raw = re.sub(r"\"[^\"]*\"|'[^']*'", "", self.get_starttag_text() or "")
        if re.search(r"<[a-z/]", raw[1:], re.I):  # the next tag is taken for a part of this one, so the browser does not show it. Not for <% and <?
            self.wrong.append((line, f"<{tag}> has no > at its end, so the next tag is lost"))
        if found.get("id"):
            self.ids[found["id"]] += 1
        self.classes |= set(found.get("class", "").split())
        self.names |= {found[k] for k in ("name", "id") if found.get(k)}
        if tag == "textarea" or tag == "input" and found.get("type", "").lower() in WRITTEN:
            self.boxes += [(k, found[k]) for k in ("name", "id") if found.get(k)]
        self.handlers += [(line, k, v) for k, v in found.items() if k.startswith("on") and v]
        if tag == "script":
            if found.get("src"):
                self.linked.append(found["src"])
            elif found.get("type", "text/javascript") in ("", "text/javascript", "application/javascript"):
                self.inside = [line, ""]
        elif tag == "link" and "stylesheet" in found.get("rel", ""):
            self.linked.append(found.get("href", ""))
        if tag not in EMPTY:
            self.open.append((tag, line))

    def handle_startendtag(self, tag, attributes):  # <br/> and <circle/> close themselves
        self.handle_starttag(tag, attributes)
        if tag not in EMPTY:
            self.open.pop()

    def handle_data(self, data):
        if self.inside:
            self.inside[1] += data

    def handle_endtag(self, tag):
        line = self.getpos()[0]
        if tag == "script" and self.inside:
            self.scripts.append(tuple(self.inside))
            self.inside = None
        at = next((i for i in range(len(self.open) - 1, -1, -1) if self.open[i][0] == tag), None)
        if tag in EMPTY:
            return
        if at is None:
            self.wrong.append((line, f"</{tag}> closes nothing"))
            return
        self.wrong += [(l, f"<{t}> is not closed before </{tag}>") for t, l in self.open[at + 1:] if t not in MAY_STAY_OPEN]
        del self.open[at:]


def braces(text):
    """Line of the first brace of a style sheet that has no partner, or None."""
    plain = re.sub(r"/\*.*?\*/|\"[^\"\n]*\"|'[^'\n]*'", lambda m: "\n" * m[0].count("\n"), text, flags=re.S)
    open_ = []
    for number, row in enumerate(plain.split("\n"), 1):
        for sign in re.findall(r"[{}]", row):
            if sign == "{":
                open_.append(number)
            elif not open_:
                return number
            else:
                open_.pop()
    return open_[0] if open_ else None


def errors(name, text):
    """[(line, what is wrong)] that a browser would stumble over. An empty list does not mean that the page is right."""
    kind = Path(name).suffix.lower()
    if kind in PAGES:
        page = Page(text)
        found = list(page.wrong)
        for line, script in page.scripts:
            if script.strip() and (bad := script_error(script)):
                found.append((line + bad[0] - 1, f"the script cannot be read: {bad[1]}"))
        return sorted(found)
    if kind in STYLES:
        return [(line, "a brace of the style sheet has no partner")] if (line := braces(text)) else []
    if kind in SCRIPTS:
        return [(bad[0], f"the script cannot be read: {bad[1]}")] if (bad := script_error(text)) else []
    return []


def library(name, text):
    """A file that nobody typed: a known library or packed code. A student's own animate.css is short and has normal lines."""
    longest = max((len(r) for r in text.splitlines()), default=0)
    return Path(name).suffix.lower() in STYLES + SCRIPTS and len(text) > LARGE and (longest > LONG_LINE or bool(KNOWN.search(Path(name).name)))


def bare(name, text):
    """The program without comments, spaces and signs that a browser does not need. Two versions with the same rest do the same."""
    kind = Path(name).suffix.lower()
    if kind in PAGES:
        text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    keep = r"\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`"
    signs = r"/\*.*?\*/" + ("" if kind in STYLES else r"|(?<![:\"'/])//[^\n]*")
    text = re.sub(f"({keep})|{signs}", lambda m: m[1] or " ", text, flags=re.S)
    parts = re.split(f"({keep})", text)  # the texts between quotation marks stay as they are: " " is not ""
    for i in range(0, len(parts), 2):
        parts[i] = re.sub(r"\s*([^\w\s$#.])\s*", r"\1", re.sub(r"\s+", " ", parts[i]))  # a space beside a dot or a number sign can have a meaning
    text = "".join(parts)
    return re.sub(r";+(?=\}|$|<)", "", text.replace("'", '"')).strip()


def uncommented(text):
    """The script without its comments. The lines keep their numbers. A line that the student switched off does nothing."""
    keep = r"\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`"
    return re.sub(rf"({keep})|/\*.*?\*/|(?<![:\\/])//[^\n]*", lambda m: m[1] or "\n" * m[0].count("\n") or " ", text, flags=re.S)


def where(row, files):
    """(file, line) of the first line that a fault of missing() speaks about, or None."""
    if code := re.match(r"`([^`]+)`", row):  # the sentence begins with the student's own code
        for name, text in files.items():
            for number, line in enumerate(uncommented(text).splitlines(), 1):
                if " ".join(code[1].split()) in " ".join(line.split()):
                    return name, number
    for word in sorted({w.rstrip(".,:;") for w in re.findall(r"[^\s\"]+", row)} - set(files), key=len, reverse=True):
        if len(word) > 1 and re.search(r"[\W_]|\d", word) or f'"{word}"' in row:
            for name, text in sorted(files.items(), key=lambda f: not row.startswith(f[0])):
                for number, line in enumerate(uncommented(text).splitlines(), 1):
                    if word in line:
                        return name, number
    return None


def missing(files):
    """What the files need and do not have: names, functions, results. Each one makes a part of the page fail."""
    return [row for row in facts(files) if re.search(r"NO (?:page|script)", row)]


PICTURE = re.compile(r"(data:[\w/+.-]+;base64,)([A-Za-z0-9+/=\s]{200,}?)(?=[\"')\s]*[\"')])")  # a picture or a font that was written into the file as text


def leave_out_what_nobody_typed(submission):
    """The model reads what the student wrote. A library keeps its name and its number of lines, a picture its place, and faculty is told."""
    for name, text in list(submission.texts.items()):
        if (short := PICTURE.sub(lambda m: f"{m[1]}[{len(m[2])} signs]", text)) != text and short.count("\n") == text.count("\n"):
            body = f'<file name="{html.escape(name)}" '
            submission.parts = [PICTURE.sub(lambda m: f"{m[1]}[{len(m[2])} signs]", p) if p.startswith(body) else p for p in submission.parts]
            submission.texts[name] = text = short
            submission.notes.append(f"{name} has a picture or a font written into it as text. That part was left out.")
        if library(name, text):
            short = f"[{name} is a library or a packed file: {submission.files[name]} lines, {len(text)} characters. Its text is left out.]"
            start = f'<file name="{html.escape(name)}" '
            submission.parts = [f'{start}lines="{submission.files[name]}">\n{short}\n</file>' if p.startswith(start) else p for p in submission.parts]
            submission.texts[name] = short
            submission.notes.append(f"{name} is a library or a packed file, so its text was not judged.")
    return submission


def elements(code):
    """Places that need the text of a box and get the box: `const box = document.getElementById("a")` and then `if (box === "")`."""
    rows, found = [], r"document\.(?:getElementById|querySelector)\(\s*(?:\"[^\"\n]*\"|'[^'\n]*')\s*\)"
    for name in dict.fromkeys(re.findall(rf"\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*{found}\s*(?=[;,\n]|$)", code)):
        n = re.escape(name)
        if len(re.findall(rf"(?<![\w$.]){n}\s*=(?![=>])", code)) > 1 or re.search(rf"\([^()]*(?<![\w$.]){n}(?![\w$])[^()]*\)\s*(?:=>|\{{)|(?<![\w$.]){n}\s*=>", re.sub(r"\b(?:if|while|switch|for)\s*\([^()]*\)", "", code)):
            continue  # the same name also holds something else
        for m in re.finditer(rf"\.setItem\([^,()]*,\s*{n}\s*\)|\b(?:parseInt|parseFloat|Number|isNaN)\(\s*{n}\s*[,)]|(?<![\w$.]){n}\s*(?:[=!]==?|[<>]=?)\s*(?:\d|[\"'])"
                             rf"|\.(?:textContent|innerText|innerHTML|value)\s*\+?=\s*{n}\s*(?=[;\n])", code):
            rows.append(f"{' '.join(m[0].split())} uses the element {name} itself: NO script reads its text there. The text of a box is in {name}.value.")
    return rows


def calls(code):
    """Calls whose text alone shows that they cannot do what they are for."""
    rows = [f"{m[0]}) looks for an id with the sign {m[1]} in its name: NO page has such an id. getElementById takes the name alone."
            for m in re.finditer(r"getElementById\(\s*[\"']([#.])[\w-]+[\"']", code)]
    rows += [f"addEventListener(\"{m[1]}\") waits for an event with the name \"{m[1]}\": NO page sends it. The name has no \"on\"."
             for m in re.finditer(r"addEventListener\(\s*[\"'](on[a-z]+)[\"']", code)]
    for m in re.finditer(r"\b(setInterval|setTimeout)\(\s*([A-Za-z_$][\w$]*)\(\s*\)\s*,", code):
        if not re.search(rf"function\s+{re.escape(m[2])}\s*\([^)]*\)\s*\{{[^{{}}]*\breturn\s+(?:function|\()", code):
            rows.append(f"{m[1]}({m[2]}(), ...) calls {m[2]} at once and gives its result to {m[1]}: NO script calls it again later.")
    rows += [f"req.url is compared with \"{m[1]}\": NO page address looks like this, because req.url always begins with \"/\"."
             for m in re.finditer(r"\breq(?:uest)?\.url\s*={2,3}\s*[\"']([^/\"'][^\"']*)[\"']", code)]
    kept, asked = (set(re.findall(rf"\b{store}\.(?:{call})\(\s*[\"']([^\"']+)[\"']", code)) for store, call in (("localStorage", "setItem"), ("localStorage", "getItem")))
    if kept and not re.search(r"\blocalStorage\.setItem\(\s*[^\"'\s]|\blocalStorage(?:\[|\.(?!setItem|getItem|removeItem|clear|length|key)\w+\s*=[^=])", code):
        rows += [f"localStorage.getItem(\"{k}\") reads the key \"{k}\": NO script stores this key. Stored are: {', '.join(sorted(kept))[:100]}." for k in sorted(asked - kept)]
    rows += [f"{m[0]} looks for a tag <{m[1]}>: NO page has it. The element itself is {m[1]} without quotation marks."
             for m in re.finditer(r"(?:\$|jQuery)\(\s*[\"'](this|document|window)[\"']\s*\)", code)]
    rows += [f"{m[0]} looks for the name \"{m[1]}\", and that is only a sign: NO page has it. The browser stops with an error."
             for m in re.finditer(r"(?:\$|jQuery|querySelector(?:All)?)\(\s*[\"']\s*([.#])\s*[\"']\s*\)", code)]
    rows += elements(code)
    item = r"([A-Za-z_$][\w$]*)"
    for m in re.finditer(rf"\bfor\s*\([^;)]*;\s*{item}\s*<=\s*([A-Za-z_$][\w$.]*)\.length\s*;", code):
        if re.search(rf"(?<![\w$]){re.escape(m[2])}\[\s*{re.escape(m[1])}\s*\]", code[m.end():m.end() + 600]):
            rows.append(f"The loop runs until {m[1]} <= {m[2]}.length: NO script puts an item at {m[2]}[{m[2]}.length], so the last round reads undefined.")
    for m in re.finditer(rf"\bif\s*\(\s*{item}\s*>\s*([A-Za-z_$][\w$.]*)\.length\s*\)\s*\{{?\s*\1\s*=\s*0\b", code):
        if re.search(rf"(?<![\w$]){re.escape(m[2])}\[\s*{re.escape(m[1])}\s*\]", code):
            rows.append(f"The condition {m[1]} > {m[2]}.length lets {m[1]} be exactly {m[2]}.length: NO script puts an item at that place, so {m[2]}[{m[1]}] is undefined.")
    return rows


FORM = re.compile(r"<form\b([^>]*)>(.*?)(?:</form>|$)", re.S | re.I)


def server(code, files):
    """Does an Express program answer the forms that it sends, and does it read the fields that they have?"""
    routes = {(m[1], m[2]) for m in re.finditer(r"\b(?:app|router)\.(get|post|put|delete|all)\(\s*[\"'`]([^\"'`]*)[\"'`]", code)}
    if not routes:
        return []
    rows, forms = [], [m for text in files.values() for m in FORM.finditer(text)]
    used = re.search(r"\breq\.body\b", code)
    reader = re.search(r"urlencoded|\.json\(\s*(?:\{[^}]*\}\s*)?\)\s*\)|bodyParser|body-parser|multer|formidable|\.on\(\s*[\"']data", code)
    if used and (not reader or reader.start() > used.start() and sum(n.lower().endswith(SCRIPTS) for n in files) == 1):
        rows.append("The program uses req.body, but NO script reads the body of a request before that (express.urlencoded or express.json, above the routes), "
                    "so req.body is undefined.")
    if not re.search(r"\bRouter\(|\.route\(|\ball\(", code):
        for m in forms:
            get = {k.lower(): v for k, v in re.findall(r"(\w+)\s*=\s*\\?[\"']?([^\s\"'\\>]+)", m[1])}
            method, path = get.get("method", "get").lower(), get.get("action", "")
            if path.startswith("/") and (method, path) not in routes and not any(":" in p or "*" in p for _, p in routes):
                rows.append(f"A form sends {method.upper()} {path}: NO script has a route for {method.upper()} {path}.")
    fields = {n for m in forms for n in re.findall(r"\bname\s*=\s*\\?[\"']?([\w-]+)", m[2])}
    for name in dict.fromkeys(re.findall(r"\breq\.(?:body|query)\.(\w+)", code)):
        if fields and name not in fields and not re.search(r"\bfetch\(|\$\.(?:post|ajax|get)|XMLHttpRequest|axios", "\n".join(files.values())):
            rows.append(f"The program reads the field \"{name}\": NO page has a form field with this name. The names are: {', '.join(sorted(fields))[:120]}.")
    return rows


def facts(files):
    """Sentences for the model about these uploaded files: {name: text}."""
    pages = {n: Page(t) for n, t in files.items() if Path(n).suffix.lower() in PAGES}
    rows = []
    for name, text in files.items():
        lines = text.splitlines()
        found = errors(name, text)
        rows += [f"{name}, line {line}: {what}. The line: {lines[line - 1].strip()[:120] if 0 < line <= len(lines) else ''}" for line, what in found[:6]]
        if not found and Path(name).suffix.lower() in PAGES + STYLES + SCRIPTS:
            rows.append(f"{name}: " + ("every tag that must be closed is closed, and every script on the page can be read." if name in pages else
                                       "all braces have a partner." if name.lower().endswith(".css") else "the script can be read without a syntax error."))
    code = "\n".join([uncommented(t) for n, t in files.items() if n.lower().endswith(SCRIPTS)] + [uncommented(s) for p in pages.values() for _, s in p.scripts])
    rows += dict.fromkeys(calls(code) + server(code, files) + web_values.rows(code, {n: files[n] for n in pages}))
    for name, text in files.items():
        if Path(name).suffix.lower() in STYLES:
            rows += styles(name, text)
        for inside in re.findall(r"<style\b[^>]*>(.*?)</style>", text, re.S | re.I) if name in pages else ():
            rows += styles(name, inside)
    if not pages:
        return rows
    ids, classes = set().union(*(p.ids for p in pages.values())), set().union(*(p.classes for p in pages.values()))
    made = " ".join(re.findall(r"[\"'`]([^\"'`\n]*)[\"'`]", code))  # a class that the script itself gives to an element
    used = re.findall(r"getElementById\(\s*[\"']([\w-]+)[\"']", code) + re.findall(r"(?:\$|jQuery|querySelector(?:All)?)\(\s*[\"']#([\w-]+)[\"']", code)
    for name in dict.fromkeys(used):
        rows.append(f"The script looks for the id \"{name}\": " + ("a page has it." if name in ids else "no page has it, but the script may create it."
                    if re.search(rf"\bid\b[\"']?\s*[=,:]\s*\\?[\"'`]?{re.escape(name)}\b", code) else "NO page has it."))
    for name in dict.fromkeys(re.findall(r"(?:\$|jQuery|querySelector(?:All)?)\(\s*[\"']\.([\w-]+)[\"']", code)):
        if name not in classes and not re.search(rf"(?<![.\w-]){re.escape(name)}\b", made):
            rows.append(f"The script looks for the class \"{name}\": NO page has it.")
    looks = {n: re.sub(r"/\*.*?\*/|\{[^{}]*\}", lambda m: "\n" * m[0].count("\n") + " ", t, flags=re.S) for n, t in files.items() if Path(n).suffix.lower() in STYLES}
    for name, text in looks.items():  # the selectors of a style sheet
        both = set()  # "#menu, .menu { }" works for the id and for the class. The one that finds nothing does no harm
        for rule in re.findall(r"([^{};]+)\{", re.sub(r"/\*.*?\*/", " ", files[name], flags=re.S)):
            members = {s.strip() for s in rule.split(",")}
            both |= {s[1:] for s in members if s[:1] == "#" and "." + s[1:] in members}
        for sign, word in dict.fromkeys(re.findall(r"([.#])([A-Za-z_][\w-]*)", text)):
            mine, other = (classes, ids) if sign == "." else (ids, classes)
            if word in both:
                continue
            if sign == "." and word in STATES and word not in classes and not re.search(rf"(?<![\w#.-]){word}(?![\w-])", made):
                rows.append(f"{name}: the selector .{word} finds nothing, because NO page has a class {word}. The state of an element is written with a colon: :{word}.")
            if word not in mine and word in other and not re.search(rf"(?<![\w#.-]){re.escape(word)}(?![\w-])", made):
                rows.append(f"{name}: the selector {sign}{word} finds nothing, because NO page has a{' class' if sign == '.' else 'n id'} {word}. It is {'an id' if sign == '.' else 'a class'} there.")
    boxes = collections.Counter(b for p in pages.values() for b in p.boxes)
    for (kind, name), times in boxes.items():
        first = rf"\b(?:\w+|document\.forms\[[^\]]*\])\.{re.escape(name)}" if kind == "name" else rf"getElementById\(\s*[\"']{re.escape(name)}[\"']\s*\)"
        if times == 1 and (m := re.search(rf"({first})\.(length|trim|toLowerCase|toUpperCase|split|includes|indexOf|charAt|match)\b", code)):
            rows.append(f"{m[0]} asks the box itself: NO script reads its text there. The text of a box is in .value.")
    names = set().union(*(p.names for p in pages.values()))
    for name in dict.fromkeys(re.findall(r"document\.forms\[\s*[\"']([\w-]+)[\"']\s*\]", code)):
        if name not in names:
            rows.append(f"The script looks for the form \"{name}\": NO page has it.")
    known, complete = code, all(Path(s.split("?")[0]).name.lower() in {Path(n).name.lower() for n in files} or "jquery" in s.lower()
                                or s.lower().split("?")[0].endswith(".css") for p in pages.values() for s in p.linked if s)
    for page in pages.values():
        for line, event, call in page.handlers:
            for name in re.findall(r"(?<![\w.$])([A-Za-z_$][\w$]*)\s*\(", call):
                own = rf"function\s*\*?\s*{re.escape(name)}\b|(?<![\w$]){re.escape(name)}\s*=\s*(?:async\s*)?(?:function|\(|\w+\s*=>)"
                if complete and name not in BUILT_IN and not re.search(own, known):
                    rows.append(f"The attribute {event} calls {name}(): NO script defines it.")
                body = re.search(rf"function\s+{re.escape(name)}\s*\([^)]*\)\s*\{{", known)
                if event == "onsubmit" and body and "return false" in known[body.end():] and not re.search(r"\breturn\b|preventDefault", call):
                    rows.append(f"The form calls {name}() without `return`: NO page uses its result, so `return false` does not stop the form.")
    for turned in dict.fromkeys(re.findall(r"\bif\s*\(\s*[\w.$]+\s*=\s*[^=>][^()]*\)", code)):
        rows.append(f"The condition {turned[:80]} sets a value and does not compare: NO page or script compares there.")
    if re.search(r"(?<![\w$])(?:\$|jQuery)\s*[(.]", code):
        rows.append("The scripts use jQuery, and " + ("a page loads it." if any("jquery" in s.lower() for p in pages.values() for s in p.linked) else "NO page loads it."))
    given = {Path(n).name.lower() for n in files}
    for name, page in pages.items():
        rows += [f"{name} links to {s}, which was not uploaded. Faculty checks that: it is not a mistake in a line." for s in page.linked
                 if s and not re.match(r"(?:https?:)?//|data:", s) and Path(s.split("?")[0]).name.lower() not in given]
        rows += [f"{name}: the id \"{i}\" is used {n} times." for i, n in page.ids.items() if n > 1]
    return rows[:40]


__all__ = ["bare", "errors", "facts", "leave_out_what_nobody_typed", "library", "missing"]
