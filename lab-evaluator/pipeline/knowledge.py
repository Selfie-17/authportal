"""What v0 knows about a subject: the facts of its approved profile, the teacher's material, and where a text names a concept.

Nothing is invented here. The outcomes come from the experiment table of lab_profiles/*.md in the kit, knowledge/concepts.json
says which concept belongs to which row, and a concept counts as found only when its own words stand in the text.
"""
import re

from .ingest import BASE, load_json, read

PART = 1100       # characters of one piece of text. Long enough for a task, short enough to be about one thing
DIMENSIONS = re.compile(r"^\| (D[1-5]) \| ([^|]+) \| ([^|]+) \|", re.M)
OUTCOME = re.compile(r"CO\d{1,2}")

def sections(text):
    """{heading: body} of the second level."""
    parts = re.split(r"^## +(.+)$", text, flags=re.M)
    return {parts[i].strip(): parts[i + 1].strip() for i in range(1, len(parts), 2)}


def rows(profile):
    """{experiment id: (title, [course outcomes])} from the table of a subject profile."""
    body = next((b for h, b in sections(profile).items() if h.startswith("Experiments")), "")
    found = {}
    for row in re.findall(r"^\|(.+)\|\s*$", body, re.M):
        cells = [c.strip() for c in row.split("|")]
        if len(cells) >= 3 and cells[0] not in ("", "Id") and not set(cells[0]) <= {"-", ":"} and "[GUESS]" not in row:
            found[cells[0]] = (cells[1], OUTCOME.findall(cells[3]) if len(cells) > 3 else [])
    return found


def vocabulary(profile):
    """The written concept list of a subject. Without a list the graph has no concepts, and says so."""
    return load_json(read(BASE / "knowledge/concepts.json")).get(profile, [])


def facts(text, concepts, source, outcomes=True):
    """What the approved profile states about these concepts. outcomes=False: the profile only stands in for another subject."""
    table, shown = rows(text), {}
    for title, codes in table.values():
        for code in codes:
            shown.setdefault(code, []).append(title)
    listed = {c["name"] for c in concepts}
    return dict(source=source, outcomes=[dict(code=c, text="; ".join(dict.fromkeys(t))) for c, t in sorted(shown.items(), key=lambda x: int(x[0][2:]))] if outcomes else [],
                concepts=[dict(name=c["name"], dimensions=["D4"] if c.get("understanding") else [], related=[r for r in c.get("related", []) if r in listed],
                               outcomes=list(dict.fromkeys(o for e in c["experiments"] for o in table[e][1])) if outcomes else []) for c in concepts])


def pattern(name):
    """These words in a text: any space, slash or hyphen between them, and singular or plural at the end."""
    if "(" in name:
        return re.compile(re.escape(name), re.I)
    words = [re.escape(w) for w in re.findall(r"[\w+#.]+", name)]
    last = re.sub(r"(?<=\w{3})s$", "", words[-1])
    ending = r"(?:es|s)?" if last[-1:].isalpha() else ""
    return re.compile(r"(?<![\w])" + r"[\s_/-]+".join([*words[:-1], last]) + ending + r"(?![\w])", re.I)


def find(concepts, texts, sure):
    """The concepts that the texts name: [(place, text)] -> [dict(name, confidence, place)].

    sure is the confidence of a name that stands there once. Every further place adds a little. Only the exact words count.
    """
    found = []
    for concept in concepts:
        words = [pattern(w) for w in (concept["name"], *concept["words"])]
        places = [place for place, text in texts if any(w.search(text) for w in words)]
        if places:
            places = list(dict.fromkeys(places))
            found.append(dict(name=concept["name"], confidence=round(min(.95, sure + .1 * (len(places) - 1)), 2),
                              place=", ".join(places[:4]) + (f" and {len(places) - 4} more" if len(places) > 4 else "")))
    return found


def split(text):
    """Pieces of about PART characters that end at a paragraph, a line or a sentence. Nothing is left out."""
    parts, rest = [], text.strip()
    while len(rest) > PART * 1.3:
        cut = next((c for c in (rest.rfind(sign, PART // 2, PART) for sign in ("\n\n", "\n", ". ", " ")) if c > 0), PART)
        parts.append(rest[:cut + 1].strip())
        rest = rest[cut + 1:].strip()
    return [p for p in [*parts, rest] if p]


def chunks(manual_pages, instructions, materials, profile=None, rubric="", profile_name=""):
    """The approved texts for the knowledge store. shown: the evaluator reads this text already, so the prompt need not repeat it."""
    found = []

    def add(kind, source, label, text, subject=False, shown=False):
        start = sum(c["sourceId"] == source and c["sourceType"] == kind for c in found)
        found.extend(dict(sourceType=kind, sourceId=source, part=start + n, label=label[:300], content=part, subject=subject, shown=shown)
                     for n, part in enumerate(split(text)))
    for number, text in enumerate(manual_pages, 1):
        add("LAB_MANUAL", f"page-{number}", f"Lab manual, page {number}", text, shown=True)
    add("INSTRUCTIONS", "week", "Instructions of the week", instructions)
    for name, text in materials:
        add("COURSE_MATERIAL", name[:200], f"Course material: {name}", text)
    if profile:
        for heading, text in sections(profile).items():
            add("COURSE_PROFILE", re.sub(r"\W+", "-", f"{profile_name} {heading}".lower()).strip("-")[:200], f"Course profile: {re.sub(r' *[(].*', '', heading)}",
                text, subject=True, shown=True)
    for code, name, text in DIMENSIONS.findall(rubric):
        add("RUBRIC", code, f"Rubric {code}: {name.strip()}", f"{code} {name.strip()}: {text.strip()}", subject=True, shown=True)
    return found


def embed(client, model, texts):
    """The vectors of these texts from the local embedding model. It runs on the processor and is unloaded at once, so the
    graphics memory stays free for OCR and Qwen. A text that is too long is an error, never cut in silence."""
    vectors = []
    for start in range(0, len(texts), 16):
        part = texts[start:start + 16]
        last = start + 16 >= len(texts)
        reply = client.request("/api/embed", dict(model=model, input=part, truncate=False, keep_alive=0 if last else "2m", options=dict(num_gpu=0)))
        found = reply.get("embeddings")
        if not isinstance(found, list) or len(found) != len(part) or not all(isinstance(v, list) and len(v) == len(found[0]) > 0 for v in found):
            raise ValueError("The embedding model gave no usable answer")
        vectors += found
    return vectors
