import { markProblem } from './marks';

/** What the teacher starts from: the AI's marks per experiment. Several experiments leave the final mark empty. */
export function draftForm(evaluation) {
  const { experiments } = evaluation.faculty_view;
  return {
    items: Object.fromEntries(experiments.map((item) => [item.experiment_id, { mark: String(item.marks.total), feedback: item.feedback || '' }])),
    marks: experiments.length === 1 ? String(experiments[0].marks.total) : '',
    feedback: evaluation.student_view?.overall_summary || (experiments.length === 1 ? experiments[0].feedback || '' : ''),
    note: '',
  };
}

const twoDecimals = (text) => /^\s*\d+(\.\d{1,2})?\s*$/.test(text);

/** The decision as sent to the server, or an explanation of what is missing. */
export function draftRequest(draft, handin, form, decision, confirmed) {
  const note = form.note.trim();
  if (decision !== 'APPROVED') {
    return note ? { jobId: draft.jobId, decision, note } : { error: 'Write a short reason.' };
  }
  const entries = Object.entries(form.items);
  for (const [name, text] of [...entries.map(([id, item]) => [id, item.mark]), ['Final marks', form.marks]]) {
    const problem = markProblem(text, 100) || (twoDecimals(text) ? '' : 'Use up to two decimals.');
    if (problem) return { error: `${name}: ${problem}` };
  }
  return {
    jobId: draft.jobId, decision, version: handin.version, marks: Number(form.marks), feedback: form.feedback.trim(), note, confirmed,
    experiments: entries.map(([id, item]) => ({ id, mark: Number(item.mark), feedback: item.feedback.trim() })),
  };
}
