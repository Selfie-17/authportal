import React, { useState } from 'react';
import { ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { AcademicTable, Notice, Status, istTime, useAcademicResource } from '../academics/AcademicUI';

const READING = { OK: 'All pages were read', PARTIAL: 'Some pages could not be read', UNREAD: 'No page could be read', FAILED: 'The reading failed' };
/** What a search did. Only OK means that something was found and used. */
const SEARCH = {
  OK: ['Found', 'good'], EMPTY: ['Nothing fitting found', 'neutral'], FAILED: ['Search failed', 'warn'], NOT_CONFIGURED: ['Not set up', 'warn'],
  EMBEDDING_FAILED: ['Search failed', 'warn'], NOT_ASKED: ['Not asked', 'warn'],
};
const count = (number, one, many) => `${number} ${number === 1 ? one : many}`;
const size = (file) => (file.cells != null ? count(file.cells, 'cell', 'cells') : count(file.lines, 'line', 'lines'));

function Search({ state, found, reason }) {
  const [label, tone] = SEARCH[state] || [state, 'neutral'];
  return <><Status tone={tone}>{label}</Status>{found > 0 && ` ${found}`}{reason && <small> {reason}</small>}</>;
}

/** A relationship that a program found. An administrator can say if it is right; that counts from the next evaluation on. */
function Decide({ linkId }) {
  const [state, setState] = useState({});
  const send = async (status) => {
    setState({ busy: true });
    try {
      await sendAcademic(`${ACADEMIC_API}/ai-evaluations/relationships/${linkId}`, { status }, 'POST');
      setState({ done: status === 'VERIFIED' ? 'Confirmed. This counts from the next evaluation.' : 'Marked as wrong. The next evaluation leaves it out.' });
    } catch (error) {
      setState({ error: error.message });
    }
  };
  if (state.done) return <small role="status">{state.done}</small>;
  return <span className="context-decide">
    <button type="button" className="btn-secondary" disabled={state.busy} onClick={() => send('VERIFIED')}>Confirm</button>
    <button type="button" className="btn-secondary" disabled={state.busy} onClick={() => send('REJECTED')}>Wrong</button>
    {state.error && <small role="alert">{state.error}</small>}
  </span>;
}

function Details({ data, admin }) {
  const { trace, retrieval } = data;
  const items = retrieval?.items || [];
  const knowledge = items.filter((item) => item.kind === 'KNOWLEDGE');
  const relations = items.filter((item) => item.kind === 'RELATION');
  const earlier = retrieval?.earlier || [];
  const uses = trace?.use?.uses || {};
  const named = (item) => (uses[item.ref] ? <p><strong>Named in the reasons for:</strong> {uses[item.ref].join(', ')}</p> : null);
  const ocr = trace?.ocr;
  return <div className="context-body">
    <dl className="context-facts">
      <dt>Student record (OCR)</dt>
      <dd>{READING[data.ocrState] || 'Not recorded'}{ocr?.pages ? `, ${count(ocr.pages, 'page', 'pages')}` : ''}{data.ocrReused ? '. The stored text was used again.' : ''}</dd>
      <dt>Code files</dt>
      <dd>{trace?.code?.length ? trace.code.map((file) => <div key={file.name}>{file.name} · {file.language} · {size(file)}</div>) : 'None'}</dd>
      <dt>Course knowledge (pgvector)</dt>
      <dd><Search state={data.vectorState} found={data.vectorCount} reason={retrieval?.vectorReason} /></dd>
      <dt>Academic relationships</dt>
      <dd><Search state={data.graphState} found={data.graphCount} /></dd>
      <dt>Model and settings</dt>
      <dd>{[data.model, data.configVersion].filter(Boolean).join(' · ') || 'Not recorded'}</dd>
      <dt>Finished</dt>
      <dd>{data.finishedMs ? istTime(data.finishedMs) : 'Not recorded'}</dd>
    </dl>
    {trace?.use?.leftOut && <Notice>The manual seems to be about another task, so the evaluator did not get this background.</Notice>}

    {knowledge.length > 0 && <section>
      <h4>Course knowledge that was found</h4>
      {knowledge.map((item) => <details key={item.ref} className="context-item">
        <summary>{item.label} <Status>{Math.round(item.score * 100)}% similar</Status> <Status>{item.thisWeek ? 'This week' : 'Whole subject'}</Status></summary>
        <p className="context-text">{item.text}</p>{named(item)}
      </details>)}
    </section>}

    {relations.length > 0 && <section>
      <h4>Academic relationships</h4>
      <p className="context-hint">“Found by a program” means that nobody has checked the relationship yet. The evaluator is told not to give or take marks for it.</p>
      <ul className="context-relations">{relations.map((item) => <li key={item.ref}>
        <span>{item.text}</span>
        <Status tone={item.status === 'VERIFIED' ? 'good' : 'warn'}>{item.status === 'VERIFIED' ? 'Verified' : `Found by a program, ${Math.round(item.score * 100)}%`}</Status>
        {admin && item.linkId && <Decide linkId={item.linkId} />}
        <small>{item.source}</small>{named(item)}
      </li>)}</ul>
    </section>}

    {trace?.evidence?.length > 0 && <section>
      <h4>Evidence for each mark</h4>
      <AcademicTable rows={trace.evidence} columns={[
        ['Part', (row) => `${row.experiment} · ${row.dimension} ${row.name}`],
        ['Evidence in the submission', (row) => (row.evidence.length
          ? row.evidence.map((item) => <div key={item.id}><strong>{item.place}:</strong> {item.finding}</div>) : 'None. Check this mark yourself.')],
      ]} />
    </section>}

    {earlier.length > 0 && <section>
      <h4>Earlier feedback for this student</h4>
      <p className="context-hint">It is there for the written feedback. The evaluator is told not to use it for marks.</p>
      <ul>{earlier.map((item) => <li key={item.week}><strong>Week {item.week}:</strong> {item.feedback}{item.practice.length > 0 && ` To practise: ${item.practice.join(', ')}.`}</li>)}</ul>
    </section>}
  </div>;
}

/** What evaluator v0 knew about a submission. It is loaded when it is opened, and students never get it. */
export default function ContextPanel({ workId, studentId, jobId, admin, opened = false }) {
  const [open, setOpen] = useState(opened);
  const [attempt, setAttempt] = useState(0);
  const { data, error } = useAcademicResource(open ? `${ACADEMIC_API}/weeks/${workId}/ai-drafts/context?${new URLSearchParams({ studentId, jobId })}` : null, attempt);
  return <details className="report-section-block context-panel" open={open} onToggle={(event) => { if (event.target === event.currentTarget) setOpen(event.currentTarget.open); }}>
    <summary><h3 className="section-title">🧭 What this evaluation is based on</h3></summary>
    {error ? <div role="alert"><p>{error.message}</p><button type="button" className="btn-secondary" onClick={() => setAttempt((now) => now + 1)}>Try again</button></div>
      : data ? <Details data={data} admin={admin} /> : <p role="status">Loading…</p>}
  </details>;
}
