import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import { ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { authService } from '../../services/authService';
import {
  AcademicTable, DownloadButton, Field, Notice, Panel, Resource, Status, istTime, useAcademicResource,
} from './AcademicUI';

function ReviewForm({ revision, onSaved }) {
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  async function save(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const marks = form.get('marks');
    setBusy(true);
    setMessage('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/handins/${revision.id}/review`, {
        feedback: form.get('feedback'), marks: marks === '' ? null : Number(marks),
      }, 'PUT');
      onSaved();
    } catch (error) { setMessage(error.message); }
    finally { setBusy(false); }
  }
  return <form className="academic-form" onSubmit={save}>
    <div className="academic-row">
      <Field label="Marks out of 100"><input type="number" className="form-input" name="marks" min="0"
        max="100" step="0.01" defaultValue={revision.marks ?? ''} /></Field>
    </div>
    <Field label="Feedback"><textarea className="form-input" name="feedback" maxLength={3000}
      defaultValue={revision.feedback ?? ''} /></Field>
    <div><button className="btn-admin-add-user" disabled={busy}>{busy ? 'Saving…' : 'Save review'}</button></div>
    <Notice error>{message}</Notice>
  </form>;
}

function parseValidWorkId(workId) {
  if (workId === null || workId === undefined || workId === '') return null;
  const parsed = Number(workId);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
}

export function SubmissionHistory({ workId, studentId, canReview, revision = 0, onReviewed }) {
  const [refresh, setRefresh] = useState(0);
  const [message, setMessage] = useState('');
  const validWorkId = parseValidWorkId(workId);
  const query = studentId ? `?studentId=${encodeURIComponent(studentId)}` : '';
  const result = useAcademicResource(
    validWorkId ? `${ACADEMIC_API}/weeks/${validWorkId}/history${query}` : null,
    refresh + revision,
  );
  if (!validWorkId) {
    return <p className="academic-muted">Select a valid week to view submission history.</p>;
  }
  return <div className="academic-detail">
    <Notice>{message}</Notice>
    <Resource result={result}>{(items) => items.length ? items.map((item, index) => (
      <details key={item.id} open={index === 0} className="academic-panel academic-history">
        <summary className="academic-panel-head">
          <span className="academic-history-title">
            <strong>Revision {item.revision}{index === 0 ? ' · Latest' : ''}</strong>
            {(item.marks != null || Boolean(item.feedback)) && <Status tone="good">Evaluated</Status>}
          </span>
          <span>{istTime(item.submitted)} IST {item.late ? '· Late' : ''}</span>
        </summary>
        <div className="academic-panel-body academic-detail">
          <div className="academic-row">{item.files.map((file) => <DownloadButton key={file.id}
            path={`${ACADEMIC_API}/files/${file.id}`} filename={file.filename}>{file.filename}</DownloadButton>)}</div>
          {canReview ? <ReviewForm revision={item} onSaved={() => {
            setMessage('Review saved.');
            setRefresh((value) => value + 1);
            onReviewed?.();
          }} /> : <>
            {item.marks != null && <div className="student-evaluated-score">Marks: <strong>{item.marks} / 100</strong></div>}
            {item.feedback && <p className="academic-instructions">{item.feedback}</p>}
          </>}
        </div>
      </details>
    )) : <p className="academic-muted">No submissions yet.</p>}</Resource>
  </div>;
}

function submissionState(student, deadline) {
  if (student.handinId) {
    if (student.marks != null || student.feedback) return ['Evaluated', 'good'];
    return student.late ? ['Late', 'warn'] : ['Submitted', 'good'];
  }
  return Date.now() > deadline ? ['Overdue', 'bad'] : ['Not Started', 'neutral'];
}

export default function AcademicTracker({ workId, canReview = false, onClose }) {
  const [revision, setRevision] = useState(0);
  const [selected, setSelected] = useState(null);
  const [status, setStatus] = useState('');
  const [query, setQuery] = useState('');
  const validWorkId = parseValidWorkId(workId);
  const result = useAcademicResource(validWorkId ? `${ACADEMIC_API}/weeks/${validWorkId}/tracker` : null, revision);
  return <Panel
    title="Weekly submissions"
    actions={onClose && <button type="button" className="btn-secondary" onClick={onClose}>Close</button>}
  >
    <Resource result={result} loadingText="Loading weekly submissions…">{({ work, students }) => {
      const matches = students.filter((student) => {
        const [label] = submissionState(student, work.deadline);
        return (!status || status === label) && `${student.studentId} ${student.name}`.toLowerCase().includes(query.trim().toLowerCase());
      });
      return <>
        <div className="academic-panel-body academic-detail">
          <div className="academic-tracker-summary">
            <div>
              <strong>Week {work.week} · {work.title}</strong>
              <p className="academic-muted">{work.deadline ? `Due ${istTime(work.deadline)} IST` : 'Draft'}
                {work.published && ` · ${students.filter((student) => student.handinId).length}/${students.length} submitted`}</p>
            </div>
            <div className="academic-row" style={{ gap: '0.5rem' }}>
              {authService.getCurrentUser()?.role === 'ADMIN' && (
                <Link
                  to={`/admin/academics?tab=ai-export&workId=${workId}`}
                  className="btn-secondary"
                >
                  Download for AI Evaluation
                </Link>
              )}
              {work.published && students.some((student) => student.handinId) && (
                <DownloadButton path={`${ACADEMIC_API}/weeks/${workId}/zip`} filename={`week-${work.week}-submissions.zip`}>
                  Download ZIP
                </DownloadButton>
              )}
            </div>
          </div>
        </div>
        {work.published && (
          <div className="admin-filters-bar academic-filters-bar">
            <div className="admin-search-wrapper academic-search-flex">
              <span className="search-icon" aria-hidden="true">🔍</span>
              <input
                type="text"
                className="admin-search-input"
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder="Search students by name or ID..."
              />
              {query && (
                <button
                  type="button"
                  className="btn-clear-search"
                  onClick={() => setQuery('')}
                  title="Clear search"
                  aria-label="Clear search"
                >
                  ✕
                </button>
              )}
            </div>
            <div className="academic-inline-filters">
              <Field label="Submission status"><select className="form-select" value={status}
                onChange={(event) => setStatus(event.target.value)}>
                {['', 'Not Started', 'Overdue', 'Submitted', 'Late', 'Evaluated'].map((value) => (
                  <option value={value} key={value}>{value || 'All statuses'}</option>
                ))}
              </select></Field>
            </div>
          </div>
        )}
        <AcademicTable rows={matches} empty={work.published ? 'No matching students.' : 'Publish this week to open it for submissions.'} columns={[
          ['Student ID', (student) => <span className="roster-student-id">{student.studentId}</span>],
          ['Student', (student) => <><strong>{student.name}</strong>{!student.registered && <small>Account pending</small>}</>],
          ['Status', (student) => { const [label, tone] = submissionState(student, work.deadline); return <Status dot tone={tone}>{label}</Status>; }],
          ['Submitted', (student) => istTime(student.submitted)],
          ['Marks', (student) => student.marks == null ? '—' : <strong>{student.marks}/100</strong>],
          ['Files', (student) => student.handinId && <button type="button" className="btn-table-action" onClick={() => setSelected(student)}>View submission</button>],
        ]} />
        {selected && <div className="academic-panel-body academic-detail academic-tracker-drawer">
          <div className="academic-row" style={{ justifyContent: 'space-between', alignItems: 'center' }}>
            <strong>{selected.name} · <span className="roster-student-id">{selected.studentId}</span></strong>
            <button type="button" className="btn-secondary" onClick={() => setSelected(null)}>Close history</button>
          </div>
          <SubmissionHistory key={selected.studentId} workId={workId} studentId={selected.studentId}
            canReview={canReview} onReviewed={() => setRevision((value) => value + 1)} />
        </div>}
      </>;
    }}</Resource>
  </Panel>;
}
