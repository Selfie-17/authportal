import React, { useEffect, useState } from 'react';
import { ACADEMIC_API, academicData, sendAcademic } from '../../services/academicsService';
import { Notice, Status, istTime } from './AcademicUI';
import { duration } from './TimeReport';

const API = `${ACADEMIC_API}/ai-evaluations`;
const STATES = {
  QUEUED: 'Waiting', PROCESSING: 'Working', COMPLETED: 'Done', FAILED: 'Failed', RETRYING: 'Trying again soon', WAITING_FOR_OCR: 'Waits for the text',
};
const KINDS = { question: 'Question', text: 'Text', code: 'Program', output: 'Output', table: 'Table', diagram: 'Drawing' };
const PAGE_STATES = { EMPTY: 'This page is empty.', UNREAD: 'Gemini could not read this page. It does not count as missing work.', FAILED: 'Not read yet. The last try failed.', PENDING: 'Not read yet.' };
const tone = (state) => (state === 'COMPLETED' ? 'good' : state === 'FAILED' ? 'bad' : state === 'RETRYING' ? 'warn' : 'neutral');
const at = (value) => (value ? istTime(new Date(value)) : '—');
const isActive = (job) => ['QUEUED', 'RUNNING'].includes(job.status);
const sum = (counts, names) => names.reduce((all, name) => all + (counts?.[name] || 0), 0);

export function Modal({ label, onClose, head, children }) {
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape') { e.stopImmediatePropagation(); onClose(); } };
    document.addEventListener('keydown', onKey, true);
    return () => document.removeEventListener('keydown', onKey, true);
  }, [onClose]);
  return <div className="aie-modal-backdrop" onClick={(e) => { e.stopPropagation(); onClose(); }} role="dialog" aria-modal="true" aria-label={label}>
    <div className="aie-modal aie-modal-pdf" onClick={(e) => e.stopPropagation()}>
      <div className="aie-modal-head">
        <div>{head}</div>
        <button type="button" className="aie-btn-ghost" onClick={onClose} aria-label={`Close ${label.toLowerCase()}`} autoFocus>✕</button>
      </div>
      <div className="aie-modal-body aie-times-body">{children}</div>
    </div>
  </div>;
}

/** What Gemini read, page by page, exactly as it was saved. It is shown as plain text only. */
function ReadText({ job, student, onClose }) {
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${API}/${encodeURIComponent(job.id)}/extraction?${new URLSearchParams({ workId: student.workId, studentId: student.studentId })}`, { signal: controller.signal, cache: 'no-store' })
      .then(setData).catch((e) => { if (!controller.signal.aborted) setError(e.message); });
    return () => controller.abort();
  }, [job.id, student.workId, student.studentId]);
  return <Modal label="Text read by Gemini" onClose={onClose} head={<><strong>Text read by Gemini</strong>
    <div className="aie-muted-sm">{student.studentId}{data ? ` · ${data.model} · ${data.pageCount} ${data.pageCount === 1 ? 'page' : 'pages'}` : ''}</div></>}>
    <Notice error>{error}</Notice>
    {!data && !error && <div className="aie-muted-state">Loading the text…</div>}
    {data && <p className="aie-muted-sm">Copied automatically, with the student's mistakes. [?] marks what could not be read. Compare doubtful places with the record.</p>}
    {data?.pages.map((page) => <section key={page.page} className="aie-v3-page">
      <h4>Page {page.page}</h4>
      {PAGE_STATES[page.state] && <p className="aie-muted-sm">{PAGE_STATES[page.state]}</p>}
      {page.blocks.map((block, i) => <div key={i}><span className="aie-muted-sm">{KINDS[block.kind] || block.kind}</span><pre>{block.text}</pre></div>)}
      {page.unclear.length > 0 && <Notice>Not clear: {page.unclear.join(' · ')}</Notice>}
    </section>)}
  </Modal>;
}

function Student({ student: s, busy, onRetry, onText }) {
  const unread = s.pages?.unread || 0;
  const needsText = s.ocrState === 'FAILED' || (s.outcome === 'NEEDS_REVIEW' && unread > 0);
  const calls = (stage) => (s.modelStages || []).filter(stage).reduce((all, x) => all + x.seconds, 0);
  const measured = (s.modelStages || []).length > 0;
  return <details className="aie-report-item">
    <summary>
      <div className="aie-report-summary-left">
        <strong>{s.studentId}</strong>
        <span className="aie-muted-sm">Gemini <Status tone={tone(s.ocrState)}>{STATES[s.ocrState] || s.ocrState}</Status></span>
        <span className="aie-muted-sm">Qwen <Status tone={tone(s.evaluationState)}>{STATES[s.evaluationState] || s.evaluationState}</Status></span>
        {s.outcome === 'NEEDS_REVIEW' && <Status tone="warn">Needs review</Status>}
      </div>
      <span className="aie-times-short"><span className="aie-muted-sm">{s.stage || s.message}</span></span>
    </summary>
    {s.message && <p className="aie-v3-note">{s.message}</p>}
    <dl className="aie-times-facts">
      <div><dt>Waited for Gemini</dt><dd>{duration(s.ocrWaitSeconds)}</dd></div>
      <div><dt>Separating the PDF pages</dt><dd>{duration(s.pdfSeconds)}</dd></div>
      <div><dt>Reading by Gemini</dt><dd>{s.ocrReused ? 'Earlier reading used again' : duration(s.ocrSeconds)}</dd></div>
      <div><dt>Pages</dt><dd>{s.pages ? `${s.pages.read} of ${s.pages.all} read${unread ? ` · ${unread} not readable` : ''}${s.pages.failed ? ` · ${s.pages.failed} failed` : ''}` : '—'}</dd></div>
      <div><dt>Requests to Gemini</dt><dd>{s.gemini ? `${s.gemini.requests} · ${s.gemini.retries} tried again` : '—'}</dd></div>
      <div><dt>Gemini tokens</dt><dd>{s.gemini ? `${s.gemini.inputTokens} read · ${s.gemini.outputTokens} written` : '—'}</dd></div>
      <div><dt>Waited for Qwen</dt><dd>{duration(s.evaluationWaitSeconds)}</dd></div>
      <div><dt>Evaluation</dt><dd>{duration(s.evaluationSeconds)}{s.evaluationAttempts > 1 ? ` · try ${s.evaluationAttempts}` : ''}</dd></div>
      <div><dt>Code analysis</dt><dd>{measured ? duration(calls((x) => x.stage === 'code_reader')) : '—'}</dd></div>
      <div><dt>Questions and checks</dt><dd>{measured ? duration(calls((x) => !['code_reader', 'evaluator'].includes(x.stage))) : '—'}</dd></div>
      <div><dt>Marks by Qwen</dt><dd>{measured ? duration(calls((x) => x.stage === 'evaluator')) : '—'}</dd></div>
      <div><dt>Adding up and report</dt><dd>{duration(s.reportSeconds)}</dd></div>
      <div><dt>Qwen tried again</dt><dd>{measured ? s.modelRetries : '—'}</dd></div>
      <div><dt>Not used in V3</dt><dd>{s.skippedStages.join(', ')}: SKIPPED</dd></div>
      <div><dt>Reading started</dt><dd>{at(s.ocrStartedAt)}</dd></div>
      <div><dt>Reading finished</dt><dd>{at(s.ocrFinishedAt)}</dd></div>
      <div><dt>Evaluation started</dt><dd>{at(s.evaluationStartedAt)}</dd></div>
      <div><dt>Report saved</dt><dd>{at(s.reportSavedAt)}</dd></div>
    </dl>
    <div className="aie-v3-actions">
      {s.pages && <button type="button" className="aie-btn-ghost" onClick={() => onText(s)}>Show the text</button>}
      {needsText && <button type="button" className="aie-btn-outline" disabled={busy} onClick={() => onRetry('OCR', s)}>Read again with Gemini</button>}
      {s.evaluationState === 'FAILED' && <button type="button" className="aie-btn-outline" disabled={busy} onClick={() => onRetry('EVALUATION', s)}>Evaluate again (keeps the text)</button>}
    </div>
  </details>;
}

/** A V3 job while it runs and afterwards: both stages of every student, and retry for the stage that failed. */
export default function V3Progress({ job, onClose, onChanged }) {
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [text, setText] = useState(null);
  const [round, setRound] = useState(0);
  const active = isActive(job);
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${API}/${encodeURIComponent(job.id)}/progress`, { signal: controller.signal, cache: 'no-store' })
      .then((value) => { setData(value); setError(''); }).catch((e) => { if (!controller.signal.aborted) setError(e.message || 'Unable to load the progress.'); });
    return () => controller.abort();
  }, [job.id, job.status, round]);
  useEffect(() => {
    if (!active) return undefined;
    const timer = setInterval(() => setRound((n) => n + 1), 5000);
    return () => clearInterval(timer);
  }, [active]);

  const retry = async (stage, student) => {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const done = await sendAcademic(`${API}/${encodeURIComponent(job.id)}/retry`, {
        stage, ...(student && { students: [{ workId: student.workId, studentId: student.studentId }] }) }, 'POST');
      setNotice(`${done.studentCount} ${done.studentCount === 1 ? 'student' : 'students'} queued again.`);
      setRound((n) => n + 1);
      onChanged?.();
    } catch (e) {
      setError(e.message || 'Could not try again.');
    } finally {
      setBusy(false);
    }
  };

  const students = data?.students || [];
  const outcomes = (state) => students.filter((s) => s.outcome === state).length;
  const end = job.finishedAt ? new Date(job.finishedAt) : new Date();
  const evaluationFailed = sum(data?.evaluation, ['FAILED']);
  return <><Modal label="V3 progress" onClose={() => (text ? setText(null) : onClose())} head={<><strong>V3 progress</strong>
    <div className="aie-muted-sm">{job.workMeta?.map((w) => `${w.courseName}, week ${w.weekNumber}`).join(' · ')} · OCR provider: {job.config?.ocrProvider || 'Gemini API'} ({job.config?.ocrModel}) · Evaluation model: {job.config?.evaluationModel}</div></>}>
    <Notice error>{error}</Notice>
    <Notice>{notice}</Notice>
    {!data ? !error && <div className="aie-muted-state">Loading the progress…</div> : <>
      <dl className="aie-times-facts">
        <div><dt>Reading by Gemini</dt><dd>{sum(data.ocr, ['QUEUED', 'RETRYING'])} waiting · {sum(data.ocr, ['PROCESSING'])} working · {sum(data.ocr, ['COMPLETED'])} done · {sum(data.ocr, ['FAILED'])} failed</dd></div>
        <div><dt>Evaluation by Qwen</dt><dd>{sum(data.evaluation, ['QUEUED', 'RETRYING'])} waiting · {sum(data.evaluation, ['PROCESSING'])} working · {sum(data.evaluation, ['COMPLETED'])} done · {evaluationFailed} failed</dd></div>
        <div><dt>Reports</dt><dd>{outcomes('EVALUATED')} ready · {outcomes('NEEDS_REVIEW')} need review · {outcomes('FAILED')} failed</dd></div>
        <div><dt>Started</dt><dd>{at(job.startedAt)}</dd></div>
        <div><dt>Finished</dt><dd>{at(job.finishedAt)}</dd></div>
        <div><dt>Total time</dt><dd>{job.startedAt ? duration((end - new Date(job.startedAt)) / 1000) : '—'}</dd></div>
      </dl>
      <div className="aie-v3-actions">
        {sum(data.ocr, ['FAILED']) > 0 && <button type="button" className="aie-btn-outline" disabled={busy} onClick={() => retry('OCR')}>Retry failed OCR</button>}
        {evaluationFailed > 0 && <button type="button" className="aie-btn-outline" disabled={busy} onClick={() => retry('EVALUATION')}>Retry failed evaluation</button>}
      </div>
      <div className="aie-report-list">{students.map((s) => <Student key={`${s.workId}/${s.studentId}`} student={s} busy={busy} onRetry={retry} onText={setText} />)}</div>
    </>}
  </Modal>
  {text && <ReadText job={job} student={text} onClose={() => setText(null)} />}</>;
}

/** Real numbers of finished evaluations. It says nothing about which version marks better. */
export function VersionComparison({ onClose }) {
  const [rows, setRows] = useState(null);
  const [error, setError] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${API}/comparison`, { signal: controller.signal, cache: 'no-store' })
      .then(setRows).catch((e) => { if (!controller.signal.aborted) setError(e.message || 'Unable to load the comparison.'); });
    return () => controller.abort();
  }, []);
  return <Modal label="Compare versions" onClose={onClose} head={<><strong>Compare versions</strong><div className="aie-muted-sm">Finished evaluations only. Times are for one submission.</div></>}>
    <Notice error>{error}</Notice>
    {!rows ? !error && <div className="aie-muted-state">Loading the comparison…</div> : <>
      <table className="aie-table" aria-label="Versions">
        <thead><tr>{['Version', 'Submissions', 'Reports', 'Need review', 'Failed', 'Average', 'Fastest', 'Slowest', 'Reading', 'Evaluation', 'Tried again', 'Measured'].map((name) => <th key={name} scope="col">{name}</th>)}</tr></thead>
        <tbody>{rows.map((r) => <tr key={r.evaluatorName}>
          <td data-label="Version"><strong>{r.evaluatorName}</strong></td><td data-label="Submissions">{r.submissions}</td><td data-label="Reports">{r.reports}</td>
          <td data-label="Need review">{r.needReview}</td><td data-label="Failed">{r.failed}{r.failurePercent == null ? '' : ` (${r.failurePercent}%)`}</td>
          <td data-label="Average">{duration(r.averageSeconds)}</td><td data-label="Fastest">{duration(r.fastestSeconds)}</td><td data-label="Slowest">{duration(r.slowestSeconds)}</td>
          <td data-label="Reading">{duration(r.averageOcrSeconds)}</td><td data-label="Evaluation">{duration(r.averageEvaluationSeconds)}</td><td data-label="Tried again">{r.measured + r.reusedReadings ? r.retries : '—'}</td>
          <td data-label="Measured">{r.measured}{r.reusedReadings ? ` (+${r.reusedReadings} with an earlier reading)` : ''}</td>
        </tr>)}</tbody>
      </table>
      {!rows.length && <div className="aie-empty-state">No finished evaluations yet.</div>}
      <p className="aie-muted-sm">Averages use only reports whose times were kept and whose record was read in the same evaluation. Different subjects and page counts change the times. A faster version is not a better one: for that, compare the marks with checked pages.</p>
    </>}
  </Modal>;
}
