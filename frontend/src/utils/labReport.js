/*
 * The stored results of a lab submission in the form of the report viewer. Nothing is computed here that the evaluation
 * did not say: a mark that is not stored stays empty, and several experiments are never averaged.
 */

const STATES = {
  APPROVED: ['Approved', 'approved'],
  REJECTED: ['Rejected', 'revision'],
  REEVALUATE: ['Reevaluation requested', 'revision'],
  WAITING: ['Draft, not official', 'revision'],
  OUTDATED: ['Replaced by newer work', 'revision'],
  HELD: ['No report, needs your check', 'revision'],
};

/** The evaluations of one submission, newest first: the drafts, and the one that asked for a person instead of making a report. */
export function labRuns({ drafts, held, handin }) {
  return [...(held ? [{ ...held, state: 'HELD', revision: handin?.revision }] : []), ...drafts]
    .sort((a, b) => b.createdMs - a.createdMs)
    .map((run) => {
      const [label, tone] = STATES[run.review?.decision] || STATES[run.state] || [run.state, 'revision'];
      return { ...run, pages: run.pages || [], label, tone };
    });
}

/** { total, max, experiments: [{ id, title, total, sections }] }. The total is the teacher's mark once there is one. */
export function labMarks(run) {
  const experiments = (run.evaluation?.faculty_view.experiments || []).map((item) => ({
    id: item.experiment_id,
    title: item.title,
    total: item.marks.total,
    sections: (item.marks.dimensions || []).map((d) => ({ id: d.id, name: d.name, score: d.score, max: 20 })),
  }));
  return { total: run.review?.marks ?? (experiments.length === 1 ? experiments[0].total : null), max: 100, experiments };
}

const SHORT = [['completion', 'Completion'], ['implementation', 'Logic'], ['results', 'Results'], ['conceptual', 'Concept'], ['documentation', 'Quality']];

/** A name for a small card, as in "D2: Logic". */
export const shortSection = ({ id, name }) => {
  const short = SHORT.find(([word]) => String(name).toLowerCase().includes(word))?.[1];
  return short ? `${id}: ${short}` : id;
};

/** What the evaluation says in words. */
export function labInsights({ faculty_view: faculty, student_view: student }) {
  const filled = (...lists) => lists.find((list) => list?.length) || [];
  return {
    assessment: student?.overall_summary || faculty.experiments.map((item) => item.feedback).filter(Boolean).join('\n\n'),
    strengths: filled(student?.did_well, faculty.overall_strengths),
    recommendations: filled(student?.improve, faculty.concepts_needing_practice?.map((item) => item.concept)),
  };
}

/** The stored OCR text, split at its page headings for the text viewer. */
export function labOcr(text) {
  const parts = String(text || '').split(/^=== Page (.*?) \(legibility: (.*?)\) ===\n/m);
  const pages = new Map();
  for (let i = 1; i < parts.length; i += 3) {
    const number = parseInt(parts[i], 10) || pages.size + 1;
    const body = parts[i + 2].trimEnd();
    const before = pages.get(number);
    pages.set(number, before ? { ...before, text: `${before.text}\n\n${body}` }
      : { page: number, text: body, note: `Legibility: ${parts[i + 1]}` });
  }
  const list = [...pages.values()].sort((a, b) => a.page - b.page);
  return { text: text || '', num_pages: list.length || 1, page_breakdown: list };
}

/** The file that opens beside the report: the first PDF, otherwise the first file. */
export const firstFile = (files) => files.find((file) => /\.pdf$/i.test(file.filename)) || files[0] || null;
