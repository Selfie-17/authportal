/*
 * How a person arranges the two panels of the report viewer. Only the arrangement is kept in the browser: no student, no file and no mark.
 */
const KEY = 'report-viewer-layout';
export const VIEWS = ['faculty', 'student', 'pdf', 'files', 'ocr', 'ai', 'context'];
export const USUAL = { split: 50, swapped: false, first: 'faculty', second: 'pdf' };
export const within = (split) => Math.min(75, Math.max(25, Math.round(split * 10) / 10));

/** Anything that is not a known arrangement counts as the usual one. */
export function readLayout(storage = globalThis.localStorage) {
  let kept = null;
  try { kept = JSON.parse(storage.getItem(KEY)); } catch { /* blocked or damaged storage */ }
  const view = (name) => (VIEWS.includes(kept?.[name]) ? kept[name] : USUAL[name]);
  return { split: Number.isFinite(kept?.split) ? within(kept.split) : USUAL.split, swapped: kept?.swapped === true, first: view('first'), second: view('second') };
}

export function keepLayout({ split, swapped, first, second }, storage = globalThis.localStorage) {
  try { storage.setItem(KEY, JSON.stringify({ split, swapped, first, second })); } catch { /* the page works without it */ }
}
