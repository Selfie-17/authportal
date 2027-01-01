"""What kind of value a name of a JavaScript program holds: a text, a number, a list, or nothing. Read from the text, nothing is run.

A small model follows the steps of a program well, but it forgets that the value of a box is a text, or that the browser answers null and not
undefined. So "2" + "3" was 5 for it. Each rule here is about the language, not about a task. A name counts only when the program sets it once.
"""
import re

NAME = r"[A-Za-z_$][\w$]*"
ARGUMENT = r"\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)"  # a bracket with up to two levels inside
CHAIN = rf"(?:{NAME}|\]|\))?(?:\.{NAME}|\[[^\[\]]*\]|{ARGUMENT})*?"
CLEAN = r"(?:\.(?:trim|toLowerCase|toUpperCase)\(\s*\))*"
BOX = rf"(?:document\.getElementById\(\s*[\"']([\w-]+)[\"']\s*\)\.value|\$\(\s*[\"']#([\w-]+)[\"']\s*\)\.val\(\s*\))"  # one box with a name
TEXT = re.compile(rf"(?:{BOX}|{NAME}{CHAIN}\.value|\$\([^()]*\)\.val\(\s*\)|(?:window\.)?prompt{ARGUMENT}|req(?:uest)?\.(?:params|query)\.{NAME}"
                  rf"|(?:window\.)?localStorage\.getItem{ARGUMENT}){CLEAN}")
NUMBER = re.compile(rf"(?:(?:Number|parseInt|parseFloat){ARGUMENT}|\+\s*(?:document|\$|{NAME})[^;+]*|-?\d+(?:\.\d+)?|(?:{NAME}\.)+length)")
NOTHING = re.compile(rf"(?:(?:window\.)?localStorage\.getItem|(?:window\.)?sessionStorage\.getItem|document\.(?:getElementById|querySelector)){ARGUMENT}")
FOUND = re.compile(rf"(?!\$|jQuery){NAME}(?:\.{NAME})*\.find\(\s*(?:\(|function\b|{NAME}\s*=>).*", re.S)  # of a list. jQuery has a find() as well
LIST = re.compile(rf"(?!\$|jQuery){NAME}(?:\.{NAME})*\.filter\(\s*(?:\(|function\b|{NAME}\s*=>).*|document\.(?:querySelectorAll|getElementsBy\w+){ARGUMENT}", re.S)
SET = re.compile(rf"\b(?:const|let|var)\s+({NAME})\s*=(?!=)\s*")


def expression(code, start):
    """The text from here to the end of the statement, with its brackets closed."""
    depth, quote, at = 0, "", start
    while at < len(code):
        sign = code[at]
        if quote:
            if sign == "\\":
                at += 1
            elif sign == quote:
                quote = ""
        elif sign in "\"'`":
            quote = sign
        elif sign in "([{":
            depth += 1
        elif sign in ")]}":
            if not depth:
                break
            depth -= 1
        elif not depth and (sign in ";," or sign == "\n" and not re.match(r"\s*[.?+\-*/%&|]", code[at:])):
            break
        at += 1
    return code[start:at].strip()


def kinds(code):
    """{name: (kind, the text it comes from)} for the names that the program sets exactly once."""
    found = {}
    for m in SET.finditer(code):
        name, value = m[1], expression(code, m.end())
        n = re.escape(name)
        again = len(re.findall(rf"(?<![\w$.]){n}\s*(?:=(?![=>])|[-+*/%]=|\+\+|--)|(?:\+\+|--)\s*{n}(?![\w$])", code))
        parameter = re.search(rf"function\s*\w*\s*\([^)]*(?<![\w$]){n}(?![\w$])[^)]*\)|\([^()]*(?<![\w$]){n}(?![\w$])[^()]*\)\s*=>|(?<![\w$.]){n}\s*=>", code)
        if again != 1 or parameter:
            continue
        for kind, rule in (("text", TEXT), ("number", NUMBER), ("found", FOUND), ("list", LIST)):
            if rule.fullmatch(value):
                found[name] = kind, value
                break
        else:
            if NOTHING.fullmatch(value):
                found[name] = "nothing", value
    return found


def box_types(pages):
    """{id: type} of the boxes on the uploaded pages."""
    types = {}
    for text in pages.values():
        for tag in re.findall(r"<(?:input|textarea)\b[^>]*>", text, re.I):
            have = {k.lower(): v for k, v in re.findall(r"([\w-]+)\s*=\s*[\"']?([^\s\"'>]+)", tag)}
            if have.get("id"):
                types[have["id"]] = have.get("type", "text").lower() if tag[1:6].lower() == "input" else "text"
    return types


def rows(code, pages):
    """Sentences about values that do not do what the line says. NO script stands only in those that no page can need."""
    values, types, said = kinds(code), box_types(pages), []
    text = {n: v for n, (k, v) in values.items() if k == "text"}
    numbers = {n for n, (k, _) in values.items() if k == "number"}

    def typed_as_number(name):
        m = re.search(BOX, text.get(name, ""))
        return bool(m) and types.get(m[1] or m[2]) in ("number", "range")

    def calculated(name):
        n = re.escape(name)
        return bool(re.search(rf"(?<![\w$.\"']){n}\s*(?:[*%]|-(?!-)|/(?!/))|(?:[*%]|(?<!-)-|(?<!/)/)\s*{n}(?![\w$.(\[])", code))

    for m in re.finditer(rf"(?<![\w$.\"'`)\]])({NAME})\s*(\+(?![+=])|[<>]=?)\s*({NAME})(?![\w$.(\[])", code):
        a, sign, b = m.groups()
        before = code[:m.start()].rstrip()[-1:]
        if a == b or before and before in "+-*/%" or not {a, b} & set(text) or not {a, b} <= set(text) | numbers or sign != "+" and not {a, b} <= set(text):
            continue
        meant = any(typed_as_number(n) or calculated(n) for n in (a, b) if n in text) or bool({a, b} & numbers)
        mine = " and ".join(n for n in (a, b) if n in text)
        what = f"`{' '.join(m[0].split())}` " + ("joins texts and does not add: with 2 and 3 it gives 23" if sign == "+" else
                                                "compares texts sign by sign and not numbers: \"10\" is smaller than \"9\"")
        said.append(f"{what}. {mine} {'come' if ' ' in mine else 'comes'} from a box or an address, and that is always a text" + (
            ": NO script makes a number of it before this line." if meant else "."))
    for name, value in text.items():
        n = re.escape(name)
        for m in re.finditer(rf"(?<![\w$.]){n}\s*([!=])==\s*-?\d+(?:\.\d+)?(?![\w.])|(?<![\w$.\"'])-?\d+(?:\.\d+)?\s*([!=])==\s*{n}(?![\w$.(\[])", code):
            said.append(f"`{' '.join(m[0].split())}` is always {'false' if '=' in (m[1], m[2]) else 'true'}: {name} is a text, and === never makes a number of it. NO script changes {name} before.")
        for m in re.finditer(rf"(?<![\w$.\"'])({NAME})\.({NAME})\s*===\s*{n}(?![\w$.(\[])|(?<![\w$.]){n}\s*===\s*({NAME})\.({NAME})(?![\w$.(\[])", code):
            field = m[2] or m[4]
            if (m[1] or m[3]) not in ("document", "window", "event", "e", "this") and (given := re.findall(rf"[{{,]\s*[\"']?{re.escape(field)}[\"']?\s*:\s*([^,}}\n]+)", code)) \
                    and all(re.fullmatch(r"-?\d+(?:\.\d+)?", g.strip()) for g in given):
                said.append(f"`{' '.join(m[0].split())}` is always false: {field} is a number in the list, and {name} is a text, because it comes from a box or an address. "
                            f"NO script makes a number of {name}.")
    for name, (kind, value) in values.items():
        n, start = re.escape(name), " ".join(value.split())[:60]
        nothing = kind == "nothing" or kind == "text" and NOTHING.match(value)
        if nothing or kind in ("found", "list"):
            wrong = "undefined" if nothing else "null" if kind == "found" else "(?:undefined|null)"
            for m in re.finditer(rf"(?<![\w$.]){n}\s*([!=])==\s*{wrong}(?![\w$])" + (rf"|typeof\s+{n}\s*([!=])==?\s*[\"']undefined[\"']" if nothing else ""), code):
                rest = re.search(rf"(?<![\w$.]){n}\s*[!=]==?\s*{'null' if nothing else 'undefined'}(?![\w$])|!\s*{n}(?![\w$.(\[])", code)
                if rest and kind != "list":
                    continue  # the program asks for both
                answer = "null, never undefined" if nothing else "undefined, never null" if kind == "found" else "a list, also when it is empty"
                said.append(f"`{' '.join(m[0].split())}` is always {'false' if '=' in (m[1], m[2] if nothing else None) else 'true'}: when nothing is there, `{start}` gives {answer}. "
                            "NO script sees the missing value here.")
        if kind == "list":
            for m in re.finditer(rf"!\s*{n}(?![\w$.(\[])|\bif\s*\(\s*{n}\s*\)", code):
                said.append(f"`{' '.join(m[0].split())}` does not see an empty list: {name} is a list, and a list counts as true also when nothing is in it. "
                            f"NO script asks for {name}.length here.")
    boxes = {i for i in types}
    for m in re.finditer(r"(\$|jQuery)\(\s*[\"']#([\w-]+)[\"']\s*\)\.(text|html)\(\s*\)|document\.getElementById\(\s*[\"']([\w-]+)[\"']\s*\)\.(textContent|innerText|innerHTML)(?!\s*\+?=(?!=))", code):
        if (m[2] or m[4]) in boxes:
            said.append(f"`{' '.join(m[0].split())}` is always empty, because {m[2] or m[4]} is a box for typing: NO script reads what the visitor typed there. That is in {'.val()' if m[1] else '.value'}.")
    for m in re.finditer(r"(?:\$|jQuery)\(\s*[\"']#([\w-]+)[\"']\s*\)\.(?:on\(\s*[\"'][\w\s]+[\"']\s*,|keyup\(|keydown\(|keypress\(|change\(|blur\(|focus\(|input\()\s*function\s*\([^)]*\)\s*\{", code):
        body = re.split(r"\bfunction\b|=>", code[m.end():m.end() + 1500])[0]
        if m[1] in boxes and (own := re.search(r"(?:\$|jQuery)\(\s*this\s*\)\.(?:text|html)\(\s*\)", body)):
            said.append(f"`{own[0]}` is always empty, because it is the box {m[1]}: NO script reads what the visitor typed there. That is in .val().")
    return list(dict.fromkeys(said))[:10]
