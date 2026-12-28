"""Offline, printable lab reports. Only the student identity and student view enter the student file."""
from html import escape

CSS = """
*{box-sizing:border-box}html{background:#edf1f4;color:#172f43;font:15px/1.5 system-ui,sans-serif}
body{margin:24px auto;padding:30px 5%;max-width:1040px;background:white;overflow-wrap:anywhere}
header{border-top:5px solid #10665e;border-bottom:1px solid #aabcd0;padding:15px 0;display:flex;gap:12px;justify-content:space-between}
header b{font-size:.8em;text-transform:uppercase;letter-spacing:.09em;color:#146760}
aside{text-align:right;flex-shrink:0}strong{font-size:1.8em;display:block;line-height:1.35}
h1,h2,h3{margin:0;line-height:1.25;break-after:avoid}h1{font-size:1.8em;margin:5px 0}
h2{font-size:1.24em;margin:1.15em 0 .4em}h3{font-size:1em;margin:.85em 0 .2em;color:#10665e}
p,ul,ol{margin:.4em 0}ul,ol{padding-left:1.4em}li{margin:3px 0}small{font-size:.88em;color:#4c6270}
a{color:#00625c;font-weight:bold}tr:target,li:target{outline:2px solid #b2680b}
.alert{border-left:4px solid #b2680b;background:#fff7e8;padding:9px 14px;margin:14px 0}
.alert h2{margin-top:0;color:#774305}article{border-top:2px solid #b8cfce;margin-top:1.3em}
article h2{margin-top:.7em}pre{white-space:pre-wrap;font: .89em/1.5 monospace;padding:12px;background:#f3f6f8;tab-size:4}
table{width:100%;border-collapse:collapse;font-size:.94em;font-variant-numeric:tabular-nums}
td,th{vertical-align:top;text-align:left;padding:.46em;border-bottom:1px solid #d6dee5}th{background:#eaf3f2;color:#17473e}
.scores td:not(:first-child),.scores th:not(:first-child){text-align:right;white-space:nowrap}
.scores td:last-child{font-weight:bold;color:#10665e}tr,li{break-inside:avoid}
@media(max-width:600px){body{margin:0;padding:14px}header{display:block}aside{text-align:left;margin-top:10px}
table{font-size:.82em}td,th{padding:.3em}.scores td:first-child{min-width:5em}}
@page{size:A4;margin:15mm}
@media print{html,body{margin:0;padding:0;background:white;font-size:9.5pt}article{break-inside:avoid}
a{text-decoration:none}header,.alert{break-inside:avoid}pre{padding:5px}td,th{padding:.32em}}
"""
DIMS = ('D1', 'D2', 'D3', 'D4', 'D5')


def esc(value):
    return escape(str(value)) if value is not None else ''


def document(identity, role, marks, body):
    rows = marks['experiments']
    avg = f"{sum(x['total'] for x in rows) / len(rows):.1f}" if rows else '—'
    lab = identity.get('lab') or 'Lab report'
    if '_' in lab:
        lab = ' '.join(w.upper() if w in ('oop', 'ads', 'ann') else w.title() for w in lab.split('_'))
    meta = ' · '.join(esc(identity[k]) for k in ('id', 'name', 'batch') if identity.get(k))
    return f"""<!doctype html><html lang="en"><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{esc(identity['id'])} · {role} · Provisional</title><style>{CSS}</style>
<body><header><div><b>RGUKT &nbsp; / &nbsp; {role} &nbsp; · &nbsp; Provisional</b>
<h1>{esc(lab)}</h1>{meta}</div><aside><small>Average mark</small>
<strong>{avg}<small> / 100</small></strong></aside></header>{body}</body></html>"""


def table(labels, rows, kind=''):
    head = ''.join(f'<th scope="col">{s}</th>' for s in labels)
    return f'<table class="{kind}"><thead><tr>{head}</tr></thead><tbody>{"".join(rows)}</tbody></table>'


def row(*cells, anchor=''):
    attr = f' id="{esc(anchor)}"' if anchor else ''
    return f'<tr{attr}>' + ''.join(f'<td>{c}</td>' for c in cells) + '</tr>'


def bullets(title, values):
    items = ''.join(f'<li>{esc(v)}</li>' for v in values if v)
    return f'<h3>{title}</h3><ul>{items}</ul>' if items else ''


def scores(marks, faculty=False):
    rows = []
    for i, x in enumerate(marks['experiments']):
        title = esc(x['title'])
        if faculty:
            title = f'<a href="#exp{i}">{esc(x["experiment_id"])} · {title}</a>'
            data = {d['id']: d['score'] for d in x['marks']['dimensions']}
            note, total = x['completion'].replace('_', ' '), x['marks']['total']
        else:
            data, note, total = x['scores'], x['comment'], x['total']
        rows.append(row(f'{title}<br><small>{esc(note)}</small>', *(f'{data[k]:g}' for k in DIMS), f'{total:g}'))
    return '<h2>Experiment marks</h2>' + table(('Experiment', *DIMS, 'Total'), rows, 'scores')


def student_body(view):
    marks = view['provisional_marks']
    labels = ' · '.join(f'<b>{k}</b> {esc(marks["dimension_labels"][k])}' for k in DIMS)
    html = f'<p>{esc(marks["notice"])}</p><p>{esc(view["overall_summary"])}</p>' + scores(marks)
    html += f'<p><small>Each dimension carries 20 marks. {labels}</small></p>'
    for title, key in [('What went well', 'did_well'), ('Where to improve', 'improve'), ('Next steps', 'next_steps')]:
        html += bullets(title, view[key])
    html += bullets('Concepts to revise', (f"{c['concept']} — {c['why']}" for c in view['concepts_to_revise']))
    return html + bullets('Experiments to finish', view['experiments_to_finish'])


def location(loc):
    parts = [loc.get('file') or ('Notebook' if loc['source']=='notebook_cell' else loc['source'].replace('_', ' '))]
    for k, prefix in [('cell_index', 'cell '), ('line_start', 'line '), ('page', 'p. '), ('report_section_id', ''), ('section', '')]:
        if k in loc:
            parts.append(prefix + str(loc[k]))
            if k == 'line_start' and loc.get('line_end', loc[k]) != loc[k]:
                parts[-1] += '–' + str(loc['line_end'])
    return esc(' · '.join(parts))


def refs(ids):
    return ' '.join(f'<a href="#{esc(r)}">{esc(r)}</a>' for r in ids)


def experiment(i, x):
    marks = x['marks']
    html = f'<article id="exp{i}"><h2>{esc(x["experiment_id"])} · {esc(x["title"])} &nbsp; {marks["total"]:g}/100</h2>'
    locs = ', '.join(map(location, x['code_locations'] + x['report_locations']))
    html += f'<small>Mapping confidence {esc(x["mapping_confidence"])} · {locs or "No locations"} {esc(x.get("mapping_note"))}</small>'
    html += f'<p>{esc(x["feedback"])}</p>'
    for r in x['requirements']:
        label = 'Required' if r['mandatory'] else 'Optional'
        html += f'<p><b>{label} · {esc(r["status"].replace("_", " "))}</b> &nbsp; {esc(r["requirement"])} {refs(r["evidence_refs"])}</p>'
    rows = (row(f'<b>{esc(d["id"])}</b> {esc(d["name"])}', f'{d["score"]:g}/20',
                f'{esc(d["rationale"])} {refs(d["evidence_refs"])}', esc(d['confidence'])) for d in marks['dimensions'])
    html += table(('Dimension', 'Mark', 'Reason and evidence', 'Confidence'), rows)
    for k in ('implementation', 'results', 'observations', 'understanding'):
        item = x[k]
        grade = item['source' if k == 'results' else 'rating'].replace('_', ' ')
        html += f'<p><b>{k.capitalize()}</b> <small>({esc(grade)})</small> {esc(item["note"])}</p>'
    return html + bullets('Course outcomes', x['course_outcomes']) + '</article>'


def question_body(questions):
    if not questions:
        return ""
    html = "<h2>Question review</h2><p>Each question has equal weight. Scores include only corroborated deductions. Check all pending findings.</p>"
    html += table(("Question", "Pages", "Source", "Test rows", "Confidence", "Score"),
                  (row(f'<a href="#q{q["number"]}">Q{q["number"]}</a>',
                       esc(", ".join(map(str, q["pages"]))), esc(q["state"].replace("_", " ")),
                       str(len(q["cases"])), esc(q["confidence"]), f'{q["total"]:g}/100')
                   for q in questions))
    for q in questions:
        html += f'<article id="q{q["number"]}"><h3>Q{q["number"]} · {esc(q["task"])}</h3>'
        html += f'<small>{esc(q["file"])} · lines {esc(q["start"])}–{esc(q["end"])} · {refs(q["evidence_refs"])}</small>'
        html += "<p>" + " · ".join(f'{d} {q["scores"][d]:g}/20' for d in DIMS) + "</p>"
        html += bullets("Deductions", (f'{k} −{20-q["scores"][k]:g} · {v}' for k,v in q["deductions"].items()))
        html += bullets("Source and record", q["observations"]) + bullets("Review required", q["review"])
        html += f'<p><b>Source excerpt</b> <code>{esc(q["code_quote"])}</code></p>'
        html += f'<p><b>Record excerpt</b> {esc(q["record_quote"])}</p>'
        html += bullets("Transcribed test rows", q["cases"])
        html += f'<p><b>Viva</b> {esc(q["viva"])}<br><b>Expected answer</b> {esc(q["answer"])}</p></article>'
    return html


def faculty_body(view, inputs, transcript, code):
    html = '<div class="alert"><h2>Faculty review</h2>Check the original scans and source before confirming marks.'
    if not inputs['execution_verified']:
        html += ' Code execution was not verified.'
    html += bullets('Attention', view['attention_flags']) + bullets('Scan limitations', transcript['limitations'])
    for item in view['inconsistencies']:
        locations = ', '.join(map(location, item['locations']))
        html += f'<p id="{esc(item["id"])}"><b>{esc(item["id"])} · {esc(item["severity"])}</b> {esc(item["description"])} <small>{locations}</small></p>'
    html += bullets('Evaluation limits', view['limitations']) + '</div>'
    html += f'<small>{esc(inputs["units_received"])} code units · {esc(inputs["report_pages"])} report pages</small>'
    html += scores(view, True)
    html += bullets('Strengths', view['overall_strengths']) + bullets('Recurring issues', view['recurring_issues'])
    for key, title in [('concepts_understood', 'Understood'), ('concepts_needing_practice', 'Needs practice')]:
        if view[key]:
            html += f'<h3>{title}</h3>' + ' · '.join(f'{esc(c["concept"])} {refs(c["evidence_refs"])}' for c in view[key])
    html += ''.join(experiment(i, x) for i, x in enumerate(view['experiments']))
    html += question_body(view.get('question_reviews'))
    html += '<h2>Evidence</h2>'
    rows = (row(f'<b>{esc(e["id"])}</b><br>{esc(e["experiment_id"])}', location(e['location']),
                f'{esc(e["finding"])} <small>{esc(e.get("inferred_from"))}</small>', esc(e['basis']),
                anchor=e['id']) for e in view['evidence'])
    html += table(('Ref', 'Location', 'Finding', 'Basis'), rows)
    for u in view['unmapped']:
        html += f'<p><b>Unmapped</b> {location(u["location"])} · {esc(u["description"])}</p>'
    html += '<h2>Viva questions</h2><ol>'
    for q in view['viva_questions']:
        html += f'<li>{esc(q["question"])} {refs(q["related_refs"])}<br><small>{esc(q["checks"])}</small></li>'
    html += '</ol><h2>Record transcription</h2>'
    for s in transcript['sections']:
        pages = ', '.join(map(str, s['pages']))
        html += f'<h3>{esc(s["section_id"])} · {esc(s["heading"])} · p. {esc(pages)} · {esc(s["legibility"])} legibility</h3><pre>{esc(s["text"])}</pre>'
        for r in s.get('results', []):
            html += f'<p>p. {esc(r["page"])} · {esc(r["label"])} = {esc(r["value"])} {"(uncertain)" if r.get("uncertain") else ""}</p>'
        for f in s.get('figures_and_tables', []):
            html += f'<p>p. {esc(f["page"])} · {esc(f["kind"])} · {esc(f["description"])}</p><pre>{esc(f.get("transcribed_content"))}</pre>'
    return html + f'<h2>Submitted code</h2><pre>{esc(code)}</pre>'


def publish(out, result, transcript, code):
    student = result['student_view']
    faculty = result['faculty_view']
    body = faculty_body(faculty, result['inputs_summary'], transcript, code)
    draft = document(result['student'], 'Faculty review', result['marks_summary'], body)
    feedback = document(result['student'], 'Student feedback', student['provisional_marks'], student_body(student))
    (out / 'faculty.html').write_text(draft, encoding='utf-8')
    (out / 'student.html').write_text(feedback, encoding='utf-8')
    (out / 'report_code.txt').write_text(code, encoding='utf-8')


def evidence_sheet(out, student, lab, report, code, checks):
    """Independent evidence summary, available even if model validation fails."""
    title=esc(lab.replace('_',' ').title())
    html=f'''<!doctype html><html lang="en"><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{esc(student)} · Evidence review</title><style>{CSS}</style><body>
<header><div><b>RGUKT · Faculty only · Ungraded</b><h1>{title}</h1>{esc(student)}</div>
<aside>{report['page_count']} record pages</aside></header>
<p>This sheet compares labelled numbers in the transcript with the supplied key. Check the original scan and test conditions. No code was executed.</p>'''
    if checks:
        rows=[]
        for item in checks:
            matches=', '.join(f"{esc(m['value'])} (p. {esc(', '.join(map(str,m['pages'])))})" for m in item['matches'])
            rows.append(row(esc(item['experiment_id']),esc(item['label']),esc(item['expected']),
                            matches or '—',esc(item['state'].capitalize())))
        html+=table(('Experiment','Label','Expected','Record','Check'),rows)
    else:
        html+='<p>No numeric key supplied.</p>'
    html+=bullets('Record limitations',report['limitations'])
    for s in report['sections']:
        html+=f"<h2>Page {esc(', '.join(map(str,s['pages'])))}</h2><pre>{esc(s['text'])}</pre>"
    html+=f'<h2>Submitted code</h2><pre>{esc(code)}</pre></body></html>'
    (out/'evidence.html').write_text(html,encoding='utf-8')
