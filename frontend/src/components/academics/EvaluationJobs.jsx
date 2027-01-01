import React, { useEffect, useState } from 'react';
import { ACADEMIC_API, academicData, sendAcademic } from '../../services/academicsService';
import { pollJobs } from '../../utils/pollJobs';
import { AcademicTable, Field, Notice, Panel, Status, istTime, useAcademicResource } from './AcademicUI';

const endpoint = `${ACADEMIC_API}/ai-evaluations`;
const profiles = [
  ['26CS1282', 'data_structures_lab', 'Data Structures (C)'],
  ['26CS2181', 'oop_java_lab', 'Object-Oriented Programming (Java)'],
  ['23CS2282', 'data_science_python_lab', 'Data Science (Python)'],
  ['23CS2283', 'web_technologies_lab', 'Web Technologies'],
  ['26DA1182', 'ann_lab', 'Artificial Neural Networks'],
  ['26DA1181', 'ads_python_lab', 'Advanced Data Structures (Python)'],
];

/** What people read. v0.4 and V2.2 are the present versions behind the choices V0 and V2 ("v0" and "kit" in lab-evaluator/settings.json). */
export const EVALUATORS = { V0: 'v0.4', V1: 'V1', V2: 'V2.2', V3: 'V3' };

export const V3_NOTICE = 'V3 sends the pages of each record to Google (Gemini API) to read them. Qwen on the college computer evaluates. No email is sent.';

/** The evaluators and the default one, as the portal has them set. */
export function useEvaluators() {
  const { data, error } = useAcademicResource(`${endpoint}/versions`);
  return { list: data?.versions || [], standard: data?.defaultVersion || '', error };
}

/** What runs: the choice of the person, or the default. Empty when the default cannot run for this subject: then a person has to choose. */
export const evaluatorFor = (chosen, { standard }, v2) => chosen || (v2 || standard === 'V1' ? standard : '');

const note = (id, v2, v3Off) => (id !== 'V1' && !v2 ? ' (no profile for this subject)' : id === 'V2' ? ` (${EVALUATORS.V2})`
  : id === 'V3' ? (v3Off ? ' (not switched on)' : ' (Gemini + Qwen)') : '');

/** Which evaluator runs. Only V1 works without a profile for the subject. v3Off: why V3 cannot be used now. */
export function EvaluatorSelect({ evaluators, value, onChange, v2, v3Off, disabled }) {
  return <label className="aie-filter-field aie-evaluator">
    <span>Evaluator</span>
    <select className="aie-select" value={value} disabled={disabled} onChange={e => onChange(e.target.value)}>
      {!value && <option value="" disabled>{evaluators.error ? 'Not loaded' : evaluators.list.length ? 'Choose an evaluator' : 'Loading…'}</option>}
      {evaluators.list.map(({ id, label }) => <option key={id} value={id} disabled={id !== 'V1' && (!v2 || (id === 'V3' && Boolean(v3Off)))}
        title={(id === 'V3' && v3Off) || undefined}>{label}{note(id, v2, v3Off)}</option>)}
    </select>
    {evaluators.error && <small className="aie-muted-sm" role="alert">The evaluators could not be loaded. Open this page again.</small>}
    {v2 && v3Off && <small className="aie-muted-sm aie-v3-off">{v3Off}</small>}
  </label>;
}

export function EvaluationForm({ rows, request, onQueued }) {
  const [configs, setConfigs] = useState({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const evaluators = useEvaluators();
  const [chosen, setEvaluator] = useState('');
  const evaluator = evaluatorFor(chosen, evaluators, true);
  const [v3Off, setV3Off] = useState('Checking if V3 can be used…');
  const firstWork = rows[0]?.workId;
  useEffect(() => {
    if (!firstWork) return undefined;
    const controller = new AbortController();
    academicData(`${endpoint}/student-statuses?workId=${firstWork}`, { signal: controller.signal, cache: 'no-store' })
      .then(data => setV3Off(data.weekMeta?.v3Unavailable || null))
      .catch(() => { if (!controller.signal.aborted) setV3Off('It is not known if V3 can be used. Open this page again.'); });
    return () => controller.abort();
  }, [firstWork]);
  const options = rows.map(r => ({
    workId: r.workId, profile: profiles.find(([code]) => code === r.courseCode)?.[1] || '',
    experimentIds: '', manual: '', ...configs[r.workId],
  }));
  const update = (id, field, value) => setConfigs(prev => ({
    ...prev, [id]: { ...prev[id], [field]: value },
  }));

  const submit = async event => {
    event.preventDefault();
    if (busy || !request || !rows.length || !evaluator) return;
    const assignments = options.map(r => ({
      ...r, manual: r.manual.trim(), experimentIds: [...new Set(r.experimentIds.split(',').map(id => id.trim()).filter(Boolean))],
    }));
    if (assignments.some((a, i) => !a.experimentIds.length || !a.profile || (!rows[i].manualAvailable && !a.manual))) {
      setError('Choose a subject profile and enter experiment IDs and manual requirements for each assignment.');
      return;
    }
    setBusy(true);
    setError('');
    try {
      await sendAcademic(endpoint, { ...request, assignments, evaluator });
      onQueued();
    } catch (e) {
      setError(e.status === 409 && e.code !== 'DUPLICATE_ACTIVE_EVALUATION' ? 'The assignments changed. Refresh the preview and check your selection.' : e.message);
    } finally {
      setBusy(false);
    }
  };

  return <Panel title="Evaluate selected labs" badge={rows.length}>
    <form onSubmit={submit} className="academic-panel-body academic-detail">
      <p className="academic-muted">Confirm each subject profile and the experiment IDs in its manual. Leave the manual blank to use the designated PDF. For scanned manuals, paste checked text.</p>
      {rows.map((r, i) => (
        <div className="academic-detail academic-instructions" key={r.workId}>
          <strong>{r.courseName} · {r.branch} {r.yearLevel} · Sec {r.sectionName} · Week {r.weekNumber} · #{r.workId}</strong>
          <span>{r.academicSession} · Sem {r.semester} · {r.weekTitle} · {r.submittedCount} submitted</span>
          <div className="academic-row">
            <Field label="Subject profile">
              <select required value={options[i].profile} onChange={e => update(r.workId, 'profile', e.target.value)}>
                <option value="">Choose a profile</option>
                {profiles.map(([code, profile, title]) => <option key={profile} value={profile}>{title} · {code}</option>)}
              </select>
            </Field>
            <Field label="Experiment IDs, separated by commas">
              <input required placeholder="Experiment 1, Experiment 2" value={options[i].experimentIds}
                onChange={e => update(r.workId, 'experimentIds', e.target.value)} />
            </Field>
          </div>
          <Field label={r.manualAvailable ? 'Manual text override (optional)' : 'Manual text required'}>
            <textarea required={!r.manualAvailable} rows={2} placeholder="Paste assigned requirements, tests and expected observations"
              value={options[i].manual} onChange={e => update(r.workId, 'manual', e.target.value)} />
          </Field>
        </div>
      ))}
      <Notice error>{error}</Notice>
      <div className="academic-row">
        <EvaluatorSelect evaluators={evaluators} value={evaluator} onChange={setEvaluator} disabled={busy} v2 v3Off={v3Off} />
        <button type="submit" className="btn-admin-add-user" disabled={busy || !request || !rows.length || !evaluator}>
          {busy ? 'Queuing…' : `Start evaluation (${rows.length})`}
        </button>
        <span className="academic-muted">{evaluator === 'V3' ? V3_NOTICE : evaluator !== 'V1' ? 'This evaluator uses the profile set for each subject and the manual PDF. No email is sent.'
          : 'Only your admin account receives a completion email.'} Students receive nothing.</span>
      </div>
    </form>
  </Panel>;
}

function QuestionReviews({ rows }) {
  if (!rows?.length) return null;
  const flagged = rows.filter(q => q.review.length).length;
  return <section className="aie-question-reviews">
    <h3>Question review</h3>
    <p>{rows.length} questions · {flagged} need evidence checks. Each question has equal weight.
      Scores are provisional. Unresolved concerns have no automatic penalty.</p>
    {rows.map(q => <details key={q.number}>
      <summary>
        <b>Q{q.number}</b> · {q.state.replaceAll('_', ' ')} · {q.cases.length} recorded tests · {q.total}/100
        <Status tone={q.review.length ? 'warn' : 'neutral'}>{q.confidence} confidence</Status>
      </summary>
      <p><b>{q.task}</b></p>
      <p>{q.file ? `${q.file} · lines ${q.start}–${q.end}` : 'Source unmapped'} · Pages {q.pages.join(', ') || 'unmapped'}
        {' · '}Algorithm {q.logic} · {q.evidence_refs.join(', ')}</p>
      <p>{Object.entries(q.scores).map(([id, score]) => `${id} ${score}/20`).join(' · ')}</p>
      {Object.entries(q.deductions).map(([id, reason]) =>
        <p key={id}><b>{id} −{20 - q.scores[id]}</b> {reason}</p>)}
      {q.observations.map((note, i) => <p key={i}>{note}</p>)}
      {q.review.map((note, i) => <Notice error key={i}>{note}</Notice>)}
      <p><b>Source excerpt</b> <code>{q.code_quote}</code></p>
      <p><b>Record excerpt</b> {q.record_quote}</p>
      {!!q.cases.length && <details><summary>Transcribed test rows</summary>
        <ol>{q.cases.map((row, i) => <li key={i}>{row}</li>)}</ol></details>}
      <p><b>Viva</b> {q.viva}</p>
      <p><b>Expected answer</b> {q.answer}</p>
    </details>)}
  </section>;
}

export function Draft({ data }) {
  const faculty = data.faculty_view;
  const student = data.student_view;
  return <div className="academic-detail" style={{ overflowWrap: 'anywhere' }}>
    <strong>Private draft · Verify marks and source evidence before use.</strong>
    {(faculty.attention_flags || []).map((flag, i) => <Notice key={i} error>{flag}</Notice>)}
    {(faculty.inconsistencies || []).map(item => <p key={item.id}><b>{item.id}</b> {item.description}</p>)}
    {faculty.experiments.map(exp => <div className="academic-detail" key={exp.experiment_id}>
      <strong>{exp.experiment_id} · {exp.title} · {exp.marks.total}/100</strong>
      <span>{exp.feedback}</span>
      <AcademicTable rows={exp.marks.dimensions} columns={[
        ['Dimension', d => `${d.id} · ${d.name}`], ['Mark', d => `${d.score}/20`], ['Rationale', 'rationale'],
        ['Evidence', d => d.evidence_refs.join(', ') || '—'], ['Confidence', 'confidence'],
      ]} />
    </div>)}
    <QuestionReviews rows={faculty.question_reviews} />
    {!!faculty.unmapped?.length && <section className="aie-unmapped">
      <h3>Unresolved / unmapped items ({faculty.unmapped.length})</h3>
      <p>These items were excluded from automatic scoring and require manual review before publishing marks.</p>
      <ul>
        {faculty.unmapped.map((item, i) => {
          const loc = item.location || {};
          const address = [loc.file, loc.page && `Page ${loc.page}`, loc.cell_index && `Cell ${loc.cell_index}`,
            loc.line_start && `Lines ${loc.line_start}–${loc.line_end ?? loc.line_start}`].filter(Boolean).join(' · ');
          return <li key={i}><strong>{address || 'Unmapped'}:</strong> {item.description}</li>;
        })}
      </ul>
    </section>}
    <details><summary>Evidence ({faculty.evidence.length})</summary>
      {faculty.evidence.map(item => {
        const loc = item.location;
        const address = [loc.file, loc.page && `Page ${loc.page}`, loc.cell_index && `Cell ${loc.cell_index}`,
          loc.line_start && `Lines ${loc.line_start}–${loc.line_end ?? loc.line_start}`].filter(Boolean).join(' · ');
        return <p key={item.id}><b>{item.id} · {address} · {item.basis}</b> {item.finding} {item.inferred_from}</p>;
      })}
    </details>
    <details><summary>Viva questions</summary>
      {faculty.viva_questions.map((q, i) => <p key={i}><b>{q.question}</b> {q.checks}</p>)}
    </details>
    <details><summary>Feedback preview · Private</summary>
      <p>{student.overall_summary}</p>
      {[['Strengths', student.did_well], ['Improvements', student.improve], ['Next steps', student.next_steps]].map(([label, items]) =>
        <div key={label}><strong>{label}</strong><ul>{items.map((text, i) => <li key={i}>{text}</li>)}</ul></div>)}
    </details>
    {(faculty.limitations || []).map((note, i) => <small key={i}>{note}</small>)}
  </div>;
}

function ReportRow({ row }) {
  const [open, setOpen] = useState(false);
  return <details className="academic-instructions" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary><strong>{row.studentId}</strong> · Work #{row.workId} · {row.revision ? `Revision ${row.revision} · ` : ''}{row.status}</summary>
    {row.message && <p>{row.message}</p>}
    {open && row.evaluation && <Draft data={row.evaluation} />}
  </details>;
}

function JobReports({ id }) {
  const [job, setJob] = useState(null);
  const [error, setError] = useState('');
  const [filter, setFilter] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${endpoint}/${encodeURIComponent(id)}`, { signal: controller.signal, cache: 'no-store' })
      .then(setJob).catch(e => { if (!controller.signal.aborted) setError(e.message); });
    return () => controller.abort();
  }, [id]);
  if (error) return <Notice error>{error}</Notice>;
  if (!job) return <p role="status">Loading reports…</p>;
  const matches = job.results.filter(row => `${row.studentId} ${row.workId}`.toLowerCase().includes(filter.trim().toLowerCase()));
  return <div className="academic-detail">
    <Field label="Find a report by student or work ID">
      <input type="search" value={filter} onChange={e => setFilter(e.target.value)} />
    </Field>
    {!matches.length && <p>No matching reports.</p>}
    {matches.map(row => <ReportRow key={`${row.workId}-${row.studentId}`} row={row} />)}
  </div>;
}

const active = job => ['QUEUED', 'RUNNING', 'PAUSED'].includes(job.status);
export function EvaluationJobs({ revision }) {
  const [jobs, setJobs] = useState([]);
  const [selected, select] = useState(null);
  const [error, setError] = useState('');
  const [reload, refresh] = useState(0);
  useEffect(() => pollJobs({
    load: signal => academicData(endpoint, { signal, cache: 'no-store' }),
    isRunning: job => active(job) || job.notification === 'PENDING',
    onData: data => { setError(''); setJobs(data); },
    onError: e => setError(`${e.message} Trying again shortly.`),
  }), [revision, reload]);
  return <Panel title="Private evaluation reports" badge={jobs.length}
    actions={<button type="button" className="btn-secondary" onClick={() => refresh(n => n + 1)}>Refresh reports</button>}>
    <Notice error>{error}</Notice>
    {revision > 0 && <Notice>Evaluation queued. You can leave this page and return here for reports.</Notice>}
    <AcademicTable rows={jobs} empty="No evaluations yet. Choose lab assignments below." columns={[
      ['Started (IST)', job => istTime(new Date(job.createdAt))],
      ['Assignments', job => job.workIds.map(id => `#${id}`).join(', ')],
      ['Evaluator', 'evaluatorName'],
      ['Status', job => <><Status tone={job.status === 'COMPLETED' ? 'good' : active(job) ? 'neutral' : 'warn'}>{job.status}</Status>
        {job.message && <div>{job.message}</div>}</>],
      ['Reports', 'reportCount'], ['Skipped', 'skipped'], ['Failed', 'failed'], ['Admin email', job => job.silent ? 'Off' : job.notification],
      ['Review', job => active(job) ? 'Processing…' : <button type="button" className="btn-secondary"
        onClick={() => select(selected === job.id ? null : job.id)}>{selected === job.id ? 'Close' : 'View reports'}</button>],
    ]} />
    {selected != null && <div className="academic-panel-body"><JobReports key={selected} id={selected} /></div>}
  </Panel>;
}
