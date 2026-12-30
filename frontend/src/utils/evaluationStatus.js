/** What the evaluation filter of the teachers' table can show. A student counts when any week fits. */
export const EVALUATION_STATES = [
  ['EVALUATED', 'Evaluated'],
  ['WAITING', 'Waiting for review'],
  ['CHECK', 'Needs a manual check'],
  ['REVIEWED', 'Reviewed'],
  ['NONE', 'Not evaluated'],
  ['ALL', 'All students'],
];

const all = (weeks) => Object.values(weeks || {}).flat().filter(Boolean);

export function matchesEvaluation(row, state) {
  const older = [...all(row.evaluations), ...all(row.moreEvaluations)];
  const labs = all(row.labMarks);
  const ai = all(row.aiReports);
  switch (state) {
    case 'EVALUATED': return older.length + labs.length + ai.length > 0;
    case 'WAITING': return ai.some((item) => item.state === 'WAITING') || older.some((item) => !item.reviewed);
    case 'CHECK': return ai.some((item) => item.state === 'HELD');
    case 'REVIEWED': return labs.length > 0 || older.some((item) => item.reviewed);
    case 'NONE': return older.length + labs.length + ai.length === 0;
    default: return true;
  }
}
