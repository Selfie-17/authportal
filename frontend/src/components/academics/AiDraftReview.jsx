import React, { useState } from 'react';
import { ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { markProblem } from '../../utils/marks';
import { draftForm, draftRequest } from '../../utils/aiDraft';
import { unsaved } from '../../utils/unsaved';
import { useDraft } from '../../utils/useDraft';
import { Field, Notice, Panel, Resource, Status, istTime, useAcademicResource } from './AcademicUI';
import { Draft } from './EvaluationJobs';
import ReportPages from './ReportPages';

/** The stored report pages and the OCR text of one result. */
function Pages({ workId, studentId, result }) {
  if (!result.pages?.length) return null;
  return <div className="academic-row"><ReportPages pages={result.pages} className="btn-secondary" about={`${studentId} · Evaluator ${result.evaluator}`}
    pathOf={(view) => `${ACADEMIC_API}/weeks/${workId}/ai-drafts/page?${new URLSearchParams({ studentId, jobId: result.jobId, view })}`} /></div>;
}

const DECISIONS = {
  APPROVED: ['Approved', 'good'],
  REJECTED: ['Rejected', 'bad'],
  REEVALUATE: ['Reevaluation requested', 'warn'],
};

function DecidedDraft({ draft, workId, studentId }) {
  const { review } = draft;
  return <details className="academic-instructions">
    <summary>
      <strong>Draft of {istTime(draft.createdMs)}</strong> · Revision {draft.revision}{draft.evaluator && ` · Evaluator ${draft.evaluator}`}{' '}
      {review ? <Status tone={DECISIONS[review.decision]?.[1]}>{DECISIONS[review.decision]?.[0] || review.decision}</Status>
        : <Status tone="neutral">Replaced by newer work</Status>}
    </summary>
    {review && <div className="academic-detail">
      <p>By {review.reviewer || 'a former teacher'} on {istTime(review.reviewedMs)} IST</p>
      {review.note && <p>Reason: {review.note}</p>}
      {review.marks != null && <p>Saved marks: <strong>{review.marks} / 100</strong>
        {review.previousMarks != null && ` (before: ${review.previousMarks} / 100)`}</p>}
      {review.experiments?.length > 1 && <ul>{review.experiments.map((item) => <li key={item.id}>{item.id}: {item.mark} / 100</li>)}</ul>}
      {review.feedback && <p className="academic-instructions">{review.feedback}</p>}
    </div>}
    <Pages workId={workId} studentId={studentId} result={draft} />
    <details><summary>Original AI draft</summary><Draft data={draft.evaluation} /></details>
  </details>;
}

function DecisionForm({ workId, studentId, draft, handin, evaluationReport, onDecided }) {
  const draftKey = `ai:${draft.jobId}:${workId}:${studentId}`;
  const { value: form, change: setForm } = useDraft(draftKey, () => draftForm(draft.evaluation));
  const [confirmed, setConfirmed] = useState(false);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const { experiments } = draft.evaluation.faculty_view;
  const single = experiments.length === 1;
  const official = handin.marks != null || evaluationReport != null;

  const change = (id, field, value) => setForm({
    items: { ...form.items, [id]: { ...form.items[id], [field]: value } },
    ...(single && field === 'mark' && { marks: value }),
  });

  async function decide(decision) {
    if (busy) return;
    const request = draftRequest(draft, handin, form, decision, confirmed);
    if (request.error) { setError(request.error); return; }
    setBusy(decision);
    setError('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${workId}/ai-drafts/${encodeURIComponent(studentId)}`, request, 'POST');
      unsaved.drop(draftKey);
      onDecided();
    } catch (failure) {
      setError(failure.message);
      setBusy('');
    }
  }

  return <form className="academic-form" onSubmit={(event) => { event.preventDefault(); decide('APPROVED'); }}>
    {experiments.map((item) => <div key={item.experiment_id} className="academic-detail">
      <strong>{item.experiment_id} · {item.title}</strong>
      <span className="academic-muted">AI draft: {item.marks.total} / 100</span>
      <div className="academic-row">
        <Field label={single ? 'Marks out of 100' : `Marks for ${item.experiment_id} out of 100`}>
          <input className="form-input" inputMode="decimal" value={form.items[item.experiment_id].mark}
            aria-invalid={Boolean(markProblem(form.items[item.experiment_id].mark, 100))}
            onChange={(event) => change(item.experiment_id, 'mark', event.target.value)} />
        </Field>
        {!single && <Field label={`Feedback for ${item.experiment_id}`}>
          <textarea className="form-input" maxLength={2000} value={form.items[item.experiment_id].feedback}
            onChange={(event) => change(item.experiment_id, 'feedback', event.target.value)} />
        </Field>}
      </div>
    </div>)}
    {!single && <div className="academic-row"><Field label="Final marks out of 100 (your decision, nothing is averaged)">
      <input className="form-input" inputMode="decimal" value={form.marks}
        onChange={(event) => setForm({ marks: event.target.value })} />
    </Field></div>}
    <Field label="Feedback for the student">
      <textarea className="form-input" rows={4} maxLength={3000} value={form.feedback}
        onChange={(event) => setForm({ feedback: event.target.value })} />
    </Field>
    {official && <div className="ai-draft-official">
      {handin.marks != null && <p>This submission already has official marks: <strong>{handin.marks} / 100</strong>{handin.reviewedBy && ` by ${handin.reviewedBy}`}. Approving replaces them.</p>}
      {evaluationReport != null && <p>An evaluation report of this week has <strong>{evaluationReport || 'no final mark'}</strong>. It is not changed, and the marks page will show both.</p>}
      <label><input type="checkbox" checked={confirmed} onChange={(event) => setConfirmed(event.target.checked)} /> Save these marks as well</label>
    </div>}
    <Field label="Reason (needed to reject or to request a reevaluation)">
      <input className="form-input" maxLength={1000} value={form.note}
        onChange={(event) => setForm({ note: event.target.value })} />
    </Field>
    <Notice error>{error}</Notice>
    <div className="academic-row">
      <button className="btn-admin-add-user" disabled={Boolean(busy) || (official && !confirmed)}>{busy === 'APPROVED' ? 'Saving…' : 'Approve and save marks'}</button>
      <button type="button" className="btn-secondary" disabled={Boolean(busy)} onClick={() => decide('REEVALUATE')}>Request reevaluation</button>
      <button type="button" className="btn-secondary" disabled={Boolean(busy)} onClick={() => decide('REJECTED')}>Reject draft</button>
    </div>
  </form>;
}

/** AI drafts of one student's work. Administrators can read them; only the lab's teachers decide. */
export default function AiDraftReview({ workId, studentId, revision = 0, onDecided }) {
  const [reload, setReload] = useState(0);
  const result = useAcademicResource(`${ACADEMIC_API}/weeks/${workId}/ai-drafts?studentId=${encodeURIComponent(studentId)}`, reload + revision);
  if (result.loading || (result.data && !result.data.drafts.length && !result.data.held)) return null;
  if (result.error) return <div className="academic-row">
    <Notice error>{`The AI drafts could not be loaded. ${result.error.message}`}</Notice>
    <button type="button" className="btn-secondary" onClick={() => setReload((value) => value + 1)}>Try again</button>
  </div>;
  return <Panel title="AI evaluation" className="ai-draft-panel"><div className="academic-panel-body academic-detail">
    <Resource result={result}>{({ drafts, held, handin, canDecide, evaluationReport }) => <>
      {held && <div className="academic-detail">
        <div><Status tone="warn">No report, needs your check</Status> <span className="academic-muted">Evaluator {held.evaluator} · {istTime(held.createdMs)} IST</span></div>
        <p>{held.message}</p>
        <Pages workId={workId} studentId={studentId} result={held} />
      </div>}
      {drafts.map((draft) => (draft.state === 'WAITING' ? (
      <div key={draft.jobId} className="academic-detail">
        <div><Status tone="warn">Draft, not official</Status> <span className="academic-muted">Revision {draft.revision}{draft.evaluator && ` · Evaluator ${draft.evaluator}`} · {istTime(draft.createdMs)} IST</span></div>
        <Pages workId={workId} studentId={studentId} result={draft} />
        <details><summary>Full AI draft with evidence</summary><Draft data={draft.evaluation} /></details>
        {canDecide ? <DecisionForm workId={workId} studentId={studentId} draft={draft} handin={handin} evaluationReport={evaluationReport}
          onDecided={() => { setReload((value) => value + 1); onDecided?.(); }} />
          : <p>{draft.evaluation.faculty_view.experiments.map((item) => `${item.experiment_id}: ${item.marks.total} / 100`).join(' · ')}. A teacher of this lab has to approve it.</p>}
      </div>
      ) : <DecidedDraft key={draft.jobId} draft={draft} workId={workId} studentId={studentId} />))}
    </>}</Resource>
  </div></Panel>;
}
