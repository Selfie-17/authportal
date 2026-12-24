import React, { useEffect, useState } from 'react';
import { ACADEMIC_API, academicData, sendAcademic } from '../../services/academicsService';
import { AcademicTable, Field, Notice, Panel, Status, istTime } from './AcademicUI';

const endpoint = `${ACADEMIC_API}/ai-evaluations`;
const profiles = [
  ['26CS1282', 'data_structures_lab', 'Data Structures (C)'],
  ['26CS2181', 'oop_java_lab', 'Object-Oriented Programming (Java)'],
  ['23CS2282', 'data_science_python_lab', 'Data Science (Python)'],
  ['23CS2283', 'web_technologies_lab', 'Web Technologies'],
  ['26DA1182', 'ann_lab', 'Artificial Neural Networks'],
  ['26DA1181', 'ads_python_lab', 'Advanced Data Structures (Python)'],
];

export function EvaluationForm({ rows, request, onQueued }) {
  const [configs, setConfigs] = useState({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const options = rows.map(r => ({
    workId: r.workId, profile: profiles.find(([code]) => code === r.courseCode)?.[1] || '',
    experimentIds: '', manual: '', ...configs[r.workId],
  }));
  const update = (id, field, value) => setConfigs(prev => ({
    ...prev, [id]: { ...prev[id], [field]: value },
  }));

  const submit = async event => {
    event.preventDefault();
    if (busy || !request || !rows.length) return;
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
      await sendAcademic(endpoint, { ...request, assignments });
      onQueued();
    } catch (e) {
      setError(e.status === 409 ? 'The assignments changed. Refresh the preview and check your selection.' : e.message);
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
        <button type="submit" className="btn-admin-add-user" disabled={busy || !request || !rows.length}>
          {busy ? 'Queuing…' : `Start evaluation (${rows.length})`}
        </button>
        <span className="academic-muted">Only your admin account receives a completion email. Students receive nothing.</span>
      </div>
    </form>
  </Panel>;
}

export function Draft({ data }) {
  const faculty = data.faculty_view;
  const student = data.student_view;
  return <div className="academic-detail" style={{ overflowWrap: 'anywhere' }}>
    <strong>Private draft · Verify marks and source evidence before use.</strong>
    {faculty.attention_flags.map((flag, i) => <Notice key={i} error>{flag}</Notice>)}
    {faculty.inconsistencies.map(item => <p key={item.id}><b>{item.id}</b> {item.description}</p>)}
    {faculty.experiments.map(exp => <div className="academic-detail" key={exp.experiment_id}>
      <strong>{exp.experiment_id} · {exp.title} · {exp.marks.total}/100</strong>
      <span>{exp.feedback}</span>
      <AcademicTable rows={exp.marks.dimensions} columns={[
        ['Dimension', d => `${d.id} · ${d.name}`], ['Mark', d => `${d.score}/20`], ['Rationale', 'rationale'],
        ['Evidence', d => d.evidence_refs.join(', ') || '—'], ['Confidence', 'confidence'],
      ]} />
    </div>)}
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
    {faculty.limitations.map((note, i) => <small key={i}>{note}</small>)}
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

const active = job => ['QUEUED', 'RUNNING'].includes(job.status);
export function EvaluationJobs({ revision }) {
  const [jobs, setJobs] = useState([]);
  const [selected, select] = useState(null);
  const [error, setError] = useState('');
  const [reload, refresh] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    let timer;
    async function poll() {
      try {
        const data = await academicData(endpoint, { signal: controller.signal, cache: 'no-store' });
        if (controller.signal.aborted) return;
        setError('');
        setJobs(data);
        if (data.some(job => active(job) || job.notification === 'PENDING')) timer = setTimeout(poll, 10000);
      } catch (e) {
        if (!controller.signal.aborted) setError(e.message);
      }
    }
    poll();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [revision, reload]);
  return <Panel title="Private evaluation reports" badge={jobs.length}
    actions={<button type="button" className="btn-secondary" onClick={() => refresh(n => n + 1)}>Refresh reports</button>}>
    <Notice error>{error}</Notice>
    {revision > 0 && <Notice>Evaluation queued. You can leave this page and return here for reports.</Notice>}
    <AcademicTable rows={jobs} empty="No evaluations yet. Choose lab assignments below." columns={[
      ['Started (IST)', job => istTime(new Date(job.createdAt))],
      ['Assignments', job => job.workIds.map(id => `#${id}`).join(', ')],
      ['Status', job => <><Status tone={job.status === 'COMPLETED' ? 'good' : active(job) ? 'neutral' : 'warn'}>{job.status}</Status>
        {job.message && <div>{job.message}</div>}</>],
      ['Reports', 'reportCount'], ['Skipped', 'skipped'], ['Admin email', 'notification'],
      ['Review', job => active(job) ? 'Processing…' : <button type="button" className="btn-secondary"
        onClick={() => select(selected === job.id ? null : job.id)}>{selected === job.id ? 'Close' : 'View reports'}</button>],
    ]} />
    {selected != null && <div className="academic-panel-body"><JobReports key={selected} id={selected} /></div>}
  </Panel>;
}
