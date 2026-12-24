"""Reconcile a schema-valid draft with the submitted material before publication."""
import json
import re
from math import fsum, isfinite
from pathlib import Path

from kit.validate_output import check

_SCHEMA = json.loads((Path(__file__).parent / 'kit/output_schema.json').read_text())
_SCHEMA.pop('$id', None)  # Resolve local references on older jsonschema versions.
_NAMES = _SCHEMA['$defs']['dimension_score']['properties']['name']['enum']
_LABELS = dict(D1='Experiment completion', D2='Correct implementation',
               D3='Results and observations', D4='Understanding and consistency',
               D5='Organisation and presentation')
_BANDS = [(17, 'excellent'), (13, 'good'), (9, 'satisfactory'), (5, 'weak'), (0, 'very_weak')]


def _index(code, errors):
    """Read the one-based File/Cell/line markers produced by analyser.sources."""
    units = {}
    filename = key = None
    for line in code.split('\n'):
        if line.startswith('File '):
            filename = line[5:]
            key = None if filename.lower().endswith('.ipynb') else (filename, None)
        elif filename and filename.lower().endswith('.ipynb') and (cell := re.match(r'Cell (\d+) ', line)):
            key = filename, int(cell[1])
        else:
            if key and line.startswith(f'{units[key] + 1}: '):
                units[key] += 1
            continue
        if key in units:
            errors.append(f'Duplicate source unit {key}')
        if key:
            units[key] = 0
    return units


def _locations(faculty):
    for item in faculty['evidence'] + faculty['unmapped']:
        yield item.get('id', 'unmapped'), item['location']
    for item in faculty['inconsistencies']:
        for loc in item['locations']:
            yield item['id'], loc
    for exp in faculty['experiments']:
        for loc in exp['code_locations'] + exp['report_locations']:
            yield exp['experiment_id'], loc


def _words(text):
    return ' '.join((text or '').casefold().split())


def _validate_locations(faculty, report, analysis, units, manual, errors):
    sections = report['sections']
    if len({s['section_id'] for s in sections}) != len(sections):
        errors.append('Duplicate transcript section ID')
    analysis_refs = {item[field] for group, field in [('units', 'unit_id'), ('groups', 'group_id'),
                                                     ('issues', 'issue_id')]
                     for item in analysis.get(group, [])}
    for ref, loc in _locations(faculty):
        source, file, cell = loc['source'], loc.get('file'), loc.get('cell_index')
        section = _words(loc.get('section'))
        if source == 'report':
            page = loc['page']
            matches = any(page in s['pages']
                          and loc.get('report_section_id', s['section_id']) == s['section_id']
                          and (not section or section in (_words(s['heading']), _words(s['section_id'])))
                          for s in sections)
            if page > report['page_count'] or not matches:
                errors.append(f'{ref} invalid report page or section {loc}')
        elif source == 'manual':
            if not section or (manual is not None and section not in _words(manual)):
                errors.append(f'{ref} use a section copied from the manual, got {section!r}')
            elif manual is None:
                faculty['attention_flags'].append(f'Check the manual reference for {ref}.')
        elif source == 'code_analysis' and file is None and cell is None:
            if loc.get('section') not in analysis_refs:
                errors.append(f'{ref} cite a Stage 1 unit, group or issue ID in section')
        else:
            keys = [key for key in units if key[1] == cell and (file is None or key[0] == file)]
            if len(keys) != 1 or (source == 'code_file' and cell is not None):
                errors.append(f'{ref} missing or ambiguous source file or cell {loc}')
                continue
            start = loc.get('line_start')
            end = loc.get('line_end', start)
            if end is not None and not (start and 1 <= start <= end <= units[keys[0]]):
                errors.append(f'{ref} invalid line range {loc}, last line {units[keys[0]]}')
            continue
        if 'line_start' in loc or 'line_end' in loc:
            errors.append(f'{ref} line ranges require a source file or notebook cell')


def reconcile(obj, report, analysis, code, student_id, lab, ids, *, manual=None):
    """Mutate redundant fields only. Return blocking errors, including kit checks.

    A valid address does not prove that an evidence claim is true.
    """
    errors = []
    units = _index(code, errors)
    kinds = {'source_files' if cell is None else 'notebook' for _, cell in units}
    kind = next(iter(kinds)) if len(kinds) == 1 else 'mixed'
    has_outputs = 'notebook' in kinds and '\nSaved output: ' in code
    low = [s['section_id'] for s in report['sections'] if s['legibility'] == 'low']
    obj['student'] = dict(id=student_id, lab=lab, name=None, batch=None)
    obj['inputs_summary'].update(lab_profile=lab, submission_type=kind, units_received=len(units),
                                 manual_provided=True, raw_code_provided=bool(code), execution_verified=False,
                                 report_pages=report['page_count'], report_low_legibility_sections=low)
    fv = obj['faculty_view']
    flags = fv['attention_flags']
    if low:
        flags.append('Check the original for low legibility in ' + ', '.join(low) + '.')
    if not units:
        errors.append('No numbered source files or notebook cells found')
    if not ids or len(set(ids)) != len(ids):
        errors.append('Supply unique manual experiment IDs')
    _validate_locations(fv, report, analysis, units, manual, errors)
    evidence = {item['id']: item['experiment_id'] for item in fv['evidence']}
    for group in ('evidence', 'inconsistencies', 'viva_questions'):
        if group != 'viva_questions' and len({item['id'] for item in fv[group]}) != len(fv[group]):
            errors.append(f'Duplicate ID in {group}')
        for item in fv[group]:
            if item.get('experiment_id') is not None and item['experiment_id'] not in ids:
                errors.append(f"Unknown experiment {item['experiment_id']} in {group}")
    for concept in fv['concepts_understood'] + fv['concepts_needing_practice']:
        for ref in concept['evidence_refs']:
            if ref not in evidence:
                errors.append(f'Unknown concept evidence {ref}')

    provisional = obj['student_view']['provisional_marks']
    comments = {row['title']: row['comment'] for row in provisional['experiments']}
    rows, copies, unfinished = [], [], []
    for exp in fv['experiments']:
        eid, title = exp['experiment_id'], exp['title']
        if exp['results']['source'] == 'verified_execution':
            errors.append(f'{eid} code execution was not verified')
        if exp['results']['source'] == 'saved_output' and not has_outputs:
            errors.append(f'{eid} no saved notebook output was supplied')
        dims = exp['marks']['dimensions']
        dims.sort(key=lambda d: d['id'])
        if [d['id'] for d in dims] != list(_LABELS):
            errors.append(f'{eid} supply each dimension D1 through D5 once')
            continue
        if not all(isfinite(d['score']) for d in dims):
            errors.append(f'{eid} each score must be a finite number')
            continue
        for d, name in zip(dims, _NAMES):
            d['name'] = name
            d['band'] = next(band for minimum, band in _BANDS if d['score'] >= minimum)
        missing = [d['id'] for d in dims if not d['evidence_refs']]
        if missing and exp['completion'] != 'not_found':
            flags.append(f"{eid} lacks evidence references for {', '.join(missing)}.")
        for item in dims + exp['requirements']:
            for ref in item['evidence_refs']:
                if evidence.get(ref) not in (None, eid):
                    errors.append(f'{eid} evidence {ref} belongs to {evidence[ref]}')
        scores = {d['id']: d['score'] for d in dims}
        total = exp['marks']['total'] = fsum(scores.values())
        rows.append(dict(experiment_id=eid, title=title, completion=exp['completion'], total=total, max_total=100))
        copies.append(dict(title=title, scores=scores, total=total, max_total=100,
                           comment=comments.get(title) or f'Your provisional score is {total:g} out of 100.'))
        if exp['completion'] in ('not_found', 'partial'):
            unfinished.append(title)

    average = fsum(row['total'] for row in rows) / len(rows) if rows else 0
    obj['marks_summary'] = dict(experiments=rows, average_total=round(average, 1))
    provisional.update(experiments=copies, dimension_labels=_LABELS.copy(),
                       notice='These marks are provisional. Your faculty will confirm your marks after review and viva.')
    obj['student_view']['experiments_to_finish'] = unfinished
    fv['attention_flags'] = list(dict.fromkeys(flags))
    return errors + check(obj, _SCHEMA, ids)
