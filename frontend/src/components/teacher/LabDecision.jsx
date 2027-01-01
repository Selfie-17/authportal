import React, { useState } from 'react';
import { ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { markProblem } from '../../utils/marks';
import { draftRequest } from '../../utils/aiDraft';
import { Field, Notice, istTime } from '../academics/AcademicUI';

/** What a teacher decided about a draft. */
export function Decided({ review }) {
  return <div className="academic-detail">
    <p>By {review.reviewer || 'a former teacher'} on {istTime(review.reviewedMs)} IST</p>
    {review.note && <p>Reason: {review.note}</p>}
    {review.marks != null && <p>Saved marks: <strong>{review.marks} / 100</strong>
      {review.previousMarks != null && ` (before: ${review.previousMarks} / 100)`}</p>}
    {review.experiments?.length > 1 && <ul>{review.experiments.map((item) => <li key={item.id}>{item.id}: {item.mark} / 100</li>)}</ul>}
    {review.feedback && <p className="academic-instructions">{review.feedback}</p>}
  </div>;
}

/** The decision about one draft. The bar with the marks approves, the form below it rejects, and both show the same state. */
export function useDecision({ workId, studentId, draft, handin, evaluationReport, form, onDecided }) {
  const [confirmed, setConfirmed] = useState(false);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const official = handin?.marks != null || evaluationReport != null;

  /** False when something is missing or the server refused. Then `error` says what. */
  async function decide(decision) {
    if (busy) return true;
    const request = draftRequest(draft, handin, form, decision, confirmed);
    const problem = request.error || (decision === 'APPROVED' && official && !confirmed
      ? 'This submission already has official marks. Tick “Save these marks as well” first.' : '');
    if (problem) { setError(problem); return false; }
    setBusy(decision);
    setError('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${workId}/ai-drafts/${encodeURIComponent(studentId)}`, request, 'POST');
      onDecided();
      return true;
    } catch (failure) {
      setError(failure.message);
      setBusy('');
      return false;
    }
  }

  return { confirmed, setConfirmed, busy, error, official, decide };
}

/** What a teacher can write about a draft, and the two ways to refuse it. The bar with the marks has the button to approve. */
export function DecisionForm({ draft, handin, evaluationReport, form, setForm, decision }) {
  const { experiments } = draft.evaluation.faculty_view;
  const single = experiments.length === 1;
  const { confirmed, setConfirmed, busy, error, official, decide } = decision;

  const change = (id, field, value) => setForm({
    items: { ...form.items, [id]: { ...form.items[id], [field]: value } },
    ...(single && field === 'mark' && { marks: value }),
  });

  return <form className="academic-form" onSubmit={(event) => event.preventDefault()}>
    {!single && experiments.map((item) => <div key={item.experiment_id} className="academic-detail">
      <strong>{item.experiment_id} · {item.title}</strong>
      <span className="academic-muted">AI draft: {item.marks.total} / 100</span>
      <div className="academic-row">
        <Field label={`Marks for ${item.experiment_id} out of 100`}>
          <input className="form-input" inputMode="decimal" value={form.items[item.experiment_id].mark}
            aria-invalid={Boolean(markProblem(form.items[item.experiment_id].mark, 100))}
            onChange={(event) => change(item.experiment_id, 'mark', event.target.value)} />
        </Field>
        <Field label={`Feedback for ${item.experiment_id}`}>
          <textarea className="form-input" maxLength={2000} value={form.items[item.experiment_id].feedback}
            onChange={(event) => change(item.experiment_id, 'feedback', event.target.value)} />
        </Field>
      </div>
    </div>)}
    {!single && <p className="academic-muted">The final marks in the bar below are your decision. Nothing is averaged.</p>}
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
      <button type="button" className="btn-secondary" disabled={Boolean(busy)} onClick={() => decide('REEVALUATE')}>Request reevaluation</button>
      <button type="button" className="btn-secondary" disabled={Boolean(busy)} onClick={() => decide('REJECTED')}>Reject draft</button>
    </div>
  </form>;
}
