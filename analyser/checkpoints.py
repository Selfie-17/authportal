"""Optional comparisons for fixed, labelled numeric outputs defined by the instructor."""
import json
import re

NUMBER=r'[+−-]?(?:\d+(?:\.\d+)?|\.\d+)(?:[Ee][+−-]?\d+)?%?'

def inspect_values(report,path,ids):
    if not path:
        return []
    rules=json.loads(path.read_text())
    if not isinstance(rules,list) or not rules:
        raise ValueError('Expected a non-empty list of fixed-output checks')
    checks=[]
    for rule in rules:
        label=rule['label'].strip()
        expected=rule['expected']
        if rule['experiment_id'] not in ids or not label or not re.fullmatch(NUMBER,expected):
            raise ValueError('Each check needs an assigned experiment ID, literal label and exact numeric string')
        pattern=r'(?<!\w)'+r'\s+'.join(map(re.escape,label.split()))+r'(?:\s*[:=]\s*|\s+)('+NUMBER+r')(?![\w%]|[.,]\d)'
        matches=[dict(pages=s['pages'],value=m[1]) for s in report['sections'] for m in re.finditer(pattern,s['text'],re.I)]
        state='unresolved'
        if len(matches)==1:
            state='match' if matches[0]['value'].replace('−','-')==expected.replace('−','-') else 'discrepancy'
        checks.append(dict(experiment_id=rule['experiment_id'],label=label,expected=expected,matches=matches,state=state))
    return checks

def warnings(checks):
    notes=[]
    for c in checks:
        prefix=c['experiment_id']+' · '+c['label']
        if c['state']=='discrepancy':
            match=c['matches'][0]
            notes.append(f"{prefix} · page {', '.join(map(str,match['pages']))}. Record shows {match['value']}, expected {c['expected']}. Check the original and test inputs.")
        if c['state']=='unresolved':
            notes.append(f"{prefix} · no unique value. Check the original before assessing this result.")
    return notes


def includes_discrepancy(item,check):
    if item.get('experiment_id') not in (None,check['experiment_id']):
        return False
    values=[check['expected'],check['matches'][0]['value']]
    text=item['description'].replace('−','-')
    return all(re.search(r'(?<![\d.+-])'+re.escape(value.replace('−','-'))+r'(?![\d%]|[.,]\d)',text)
               for value in values)
