const round = (value) => Math.round(value * 100) / 100;

const WRITTEN = /^\s*(-?\d+(?:\.\d+)?)\s*(?:\/\s*(\d+(?:\.\d+)?))?/;

/** Reads a mark such as "15.5 / 20". Null when none is recorded; max is null when the record does not name it. */
export function parseMark(text) {
  const found = WRITTEN.exec(text ?? '');
  if (!found) return null;
  const max = found[2] == null ? null : Number(found[2]);
  return { score: Number(found[1]), max: max > 0 ? max : null };
}

/** Marks without a maximum are out of 10, as the portal has always written them. A larger one has an unknown scale. */
export function parseFinalMark(text) {
  const mark = parseMark(text);
  if (!mark) return { score: null, max: 10 };
  return { score: mark.score, max: mark.max ?? (mark.score <= 10 ? 10 : null) };
}

/** A section mark. Without a recorded mark or a known maximum it stays empty instead of becoming a zero. */
export function parseSectionMark(text, usualMax, namedMax) {
  const mark = parseMark(text);
  if (!mark) return { score: null, max: Number(namedMax) > 0 ? Number(namedMax) : null };
  const max = mark.max ?? (Number(namedMax) > 0 ? Number(namedMax) : usualMax);
  return { score: mark.score, max: mark.score <= max ? max : null };
}

/** The text for small spaces: one decimal, a second one only when it is needed, and the maximum unless it is 10. */
export function shortMark(text) {
  const { score, max } = parseFinalMark(text);
  if (score == null) return { text: text || '—', label: text || '—', share: null };
  const value = Number(score.toFixed(1)) === round(score) ? score.toFixed(1) : String(round(score));
  return { text: max === 10 || max == null ? value : `${value}/${max}`, label: max == null ? value : `${value}/${max}`, share: max == null ? null : score / max };
}

/** Why a typed mark cannot be used, or an empty text. A wrong mark is never changed into an allowed one. */
export function markProblem(text, max) {
  const value = Number(text);
  if (String(text).trim() === '' || !Number.isFinite(value)) return 'Enter the mark as a number.';
  return value < 0 || value > max ? `Enter a mark from 0 to ${max}.` : '';
}

/** Whether the final mark can be derived from the sections: every one of them has a mark and a maximum. */
export const isComplete = (sections) => Object.values(sections).every((section) => section.score != null && section.max != null);

/** Adds the section marks and expresses them out of the maximum of the final mark. */
export function calculateTotals(sections, finalMax = 10) {
  const all = Object.values(sections);
  const totalAwarded = round(all.reduce((sum, section) => sum + section.score, 0));
  const totalMax = round(all.reduce((sum, section) => sum + section.max, 0));
  const computedFinal = Math.min(finalMax, Math.max(0, totalMax > 0 ? round((totalAwarded / totalMax) * finalMax) : 0));
  return {
    totalAwarded,
    totalMax,
    computedFinal,
    totalRawStr: `${totalAwarded} / ${totalMax}`,
    finalScoreStr: `${computedFinal} / ${finalMax}`,
  };
}

/** Changes the section marks so that together they give the final mark the teacher entered, decimals included. */
export function spreadFinalMark(sections, targetFinal, finalMax = 10) {
  const next = Object.fromEntries(Object.entries(sections).map(([key, section]) => [key, { ...section }]));
  const { totalAwarded, totalMax } = calculateTotals(sections);
  let change = round(Math.min(totalMax, Math.max(0, (targetFinal / finalMax) * totalMax)) - totalAwarded);
  const keys = ['variables', 'observation', 'logic', 'problem', 'objective'];
  if (change > 0) {
    keys.sort((a, b) => (next[a].score / next[a].max) - (next[b].score / next[b].max));
    keys.forEach((key) => {
      const add = Math.min(next[key].max - next[key].score, change);
      if (add <= 0) return;
      next[key].score = round(next[key].score + add);
      change = round(change - add);
    });
  } else if (change < 0) {
    keys.sort((a, b) => next[b].score - next[a].score);
    keys.forEach((key) => {
      const deduct = Math.min(next[key].score, -change);
      if (deduct <= 0) return;
      next[key].score = round(next[key].score - deduct);
      change = round(change + deduct);
    });
  }
  return next;
}
