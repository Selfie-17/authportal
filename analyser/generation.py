"""Constrain Ollama to the evidence and decisions it needs to generate.
report_checks derives the duplicate student-facing scores and validates the full kit output.
"""
from copy import deepcopy

def contract(schema,ids,has_saved,code=None,report=None):
    spec=deepcopy(schema)
    def remove(obj,*names):
        for name in names:
            del obj['properties'][name]
            obj['required'].remove(name)
    remove(spec,'schema_version','status','student','inputs_summary','marks_summary')
    remove(spec['properties']['student_view'],'provisional_marks','experiments_to_finish')
    defs=spec['$defs']
    if code and report:
        # Ollama may ignore conditional JSON schema requirements. Generate the
        # basis field explicitly and drop it for direct observations.
        defs['evidence']['required'].append('inferred_from')
        # Restrict evidence locations to material actually received. The manual
        # defines requirements, while the submission supplies evidence.
        files=[line[5:] for line in code.split('\n') if line.startswith('File ')]
        src=[f for f in files if not f.lower().endswith('.ipynb')]
        notebooks=[f for f in files if f.lower().endswith('.ipynb')]
        def loc(source,required,**fields):
            return dict(type='object',required=['source',*required],additionalProperties=False,
                        properties=dict(source={'enum':[source]},**fields))
        positive=dict(type='integer',minimum=1)
        locations=[loc('report',['page'],page={**positive,'maximum':report['page_count']})]
        if src:
            locations.append(loc('code_file',['file'],file={'enum':src},line_start=positive,line_end=positive))
        if notebooks:
            locations.append(loc('notebook_cell',['file','cell_index'],file={'enum':notebooks},
                                 cell_index=positive,line_start=positive,line_end=positive))
        defs['location']={'anyOf':locations}
    faculty=spec['properties']['faculty_view']
    props=faculty['properties']
    props.pop('question_reviews', None)  # Only the deterministic assembler can add reviews.
    props['experiments'].update(minItems=len(ids),maxItems=len(ids))
    # Generate evidence first so the model can cite existing IDs.
    faculty['properties']={'evidence':props['evidence'],**props}
    faculty['required']=['evidence']+[k for k in faculty['required'] if k!='evidence']
    exp=defs['experiment']['properties']
    exp['experiment_id']={'enum':ids}
    exp['results']['properties']['source']['enum']=['reported_only','none']+(['saved_output'] if has_saved else [])
    remove(defs['dimension_score'],'name','band','max')
    remove(defs['experiment_marks'],'total','max_total')
    def references(item):
        if isinstance(item,dict):
            for k,v in item.items():
                if k=='evidence_refs':
                    v['items']={'type':'string','pattern':'^E[0-9]+$'}
                if k=='related_refs':
                    v['items']={'type':'string','pattern':'^[EI][0-9]+$'}
                references(v)
        if isinstance(item,list):
            for v in item: references(v)
    references(spec)
    return spec


def expand(obj):
    obj.update(schema_version='1.0',status='provisional',inputs_summary={})
    obj['student_view']['provisional_marks']={'experiments':[]}
    for item in obj['faculty_view']['evidence']:
        if item['basis']=='verified':
            item.pop('inferred_from',None)
    for exp in obj['faculty_view']['experiments']:
        exp['marks']['max_total']=100
        for d in exp['marks']['dimensions']:
            d['max']=20
