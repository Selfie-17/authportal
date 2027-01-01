import React, { useEffect, useState } from 'react';
import { ACADEMIC_API, academicData } from '../../services/academicsService';
import { Notice, Status, istTime } from './AcademicUI';

const STEPS = {
  download: 'Files downloaded to the workstation', prepare: 'Files checked and unpacked', gpu_wait: 'Waited for a free GPU',
  ocr: 'Page reading (OCR), all pages', ocr_page: 'Page read (OCR)', second_reading: 'Page read a second time', third_reading: 'Page read a third time as proof',
  evaluation: 'Evaluation, from the first model call to the report',
  ocr_queue: 'Waited for Gemini', pdf_pages: 'PDF pages separated', model_queue: 'Waited for the workstation', report: 'Checks, marks added up, report built',
  knowledge: 'Course material prepared', context: 'Course knowledge looked up',
  paddle_ocr: 'PaddleOCR', model_page_reading: 'Page reading by the local model',
};
const STAGES = {
  code_reader: 'Reading the code', manual_match: 'Matching the manual', question_goal: 'Goal of a question', upload_finder: 'Checking the code', record_finder: 'Checking the record',
  second_look: 'Second look at a mistake', mark_look: 'Second look at a mark', program_test: 'Working out the output', output_test: 'Checking the output',
  output_choice: 'Choosing the right output', line_repair: 'Correcting a line', viva_task: 'Viva task', evaluator: 'Marks and report',
  question: 'Reviewing a question', verification: 'Verifying a question',
};
const RESULTS = {
  ok: 'Accepted', ok_after_repair: 'Accepted after a small correction', failed_checks: 'Not accepted', not_json: 'Not accepted: wrong form',
  stopped_early: 'Not accepted: answer stopped early', does_not_fit: 'Too long for the model', prompt_not_confirmed: 'The model did not read everything',
  skipped: 'SKIPPED: not used in V3', failed: 'Failed', timeout: 'No answer in time', no_connection: 'Not reached', rate_limited: 'Rate limit reached',
  unavailable: 'Overloaded or not available', recitation: 'Not copied by Gemini', blocked: 'Not read by Gemini', refused: 'Refused by Gemini', free_tier: 'The key is on the free tier', interrupted: 'Interrupted',
  no_answer: 'The model did not answer', unread: 'Could not be read', reused: 'Earlier reading used again',
};
const PHASES = new Set(['ocr', 'evaluation']);

const words = (key) => { const text = String(key || '').replaceAll('_', ' '); return text.charAt(0).toUpperCase() + text.slice(1); };
const clock = new Intl.DateTimeFormat('en-IN', { timeZone: 'Asia/Kolkata', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
const dayAndClock = new Intl.DateTimeFormat('en-IN', { timeZone: 'Asia/Kolkata', dateStyle: 'medium', timeStyle: 'medium', hour12: false });
const exact = (value) => (value == null ? '' : dayAndClock.format(new Date(value)));
const at = (value) => (value == null ? '—' : istTime(new Date(value)));

/** 75.4 → "1 min 15 s". A time that is not known is a dash. */
export function duration(seconds) {
  if (seconds == null) return '—';
  if (seconds < 60) return `${seconds < 10 ? Math.round(seconds * 10) / 10 : Math.round(seconds)} s`;
  const all = Math.round(seconds);
  const [hours, minutes, rest] = [Math.floor(all / 3600), Math.floor(all / 60) % 60, all % 60];
  return hours ? `${hours} h ${minutes} min` : `${minutes} min${rest ? ` ${rest} s` : ''}`;
}

export function describe(event) {
  if (event.step !== 'model') return `${STEPS[event.step] || words(event.step)}${event.page ? ` · page ${event.page}` : ''}`;
  return `${STAGES[event.stage] || words(event.stage)}${event.attempt > 1 ? ` · tried again (${event.attempt})` : ''}`;
}

export function outcome(event) {
  if (event.page && event.result === 'ok') return event.attempt > 1 ? 'Read, at the second try' : 'Read';
  const text = RESULTS[event.result] || (event.result ? words(event.result) : event.step === 'model' ? '' : 'Done');
  return event.problems && event.result === 'failed_checks' ? `${text}: ${event.problems} ${event.problems === 1 ? 'problem' : 'problems'}` : text;
}

const weekOf = (report, workId) => {
  const meta = report.workMeta?.find((w) => w.workId === workId);
  return meta ? `${meta.courseName}, week ${meta.weekNumber}` : `#${workId}`;
};

const cell = (value) => {
  let text = value == null ? '' : String(value);
  if (/^[=+\-@\t\r]/.test(text)) text = `'${text}`; // a spreadsheet must not run it
  return /[",\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
};

/** The whole report as one table file: the job, one line per submission, then every step in order. */
export function timeReportCsv(report) {
  const students = report.students || [];
  const rows = [
    ['Evaluation', report.id], ['Evaluator', report.evaluatorName], ['Status', report.status],
    ['Created (IST)', exact(report.createdAt)], ['Started (IST)', exact(report.startedAt)], ['Finished (IST)', exact(report.finishedAt)],
    ['Waited in the queue (s)', report.waitedSeconds], ['Worked (s)', report.workedSeconds], ['Total time (s)', report.elapsedSeconds], [],
    ['Student', 'Lab week', 'Result', 'Started (IST)', 'Finished (IST)', 'Total (s)', 'OCR (s)', 'Pages', 'Second reading (s)', 'Model answers (s)',
      'Model calls', 'Tried again', 'Time for trying again (s)', 'Tokens written', 'Checks and loading (s)'],
    ...students.map((s) => [s.studentId, weekOf(report, s.workId), s.status, exact(s.startedAt), exact(s.finishedAt), s.totalSeconds, s.ocrSeconds, s.ocrPages,
      s.secondReadingSeconds, s.modelSeconds, s.modelCalls, s.retries, s.retrySeconds, s.outputTokens, s.otherSeconds]), [],
    ['Student', 'Lab week', 'Time (IST)', 'What happened', 'Seconds', 'Loading before it (s)', 'Tokens read', 'Tokens written', 'Outcome'],
    ...(report.steps || []).map((e) => ['Whole job', '', exact(e.at), describe(e), e.seconds, e.load, e.input, e.output, outcome(e)]),
    ...students.flatMap((s) => s.events.map((e) => [s.studentId, weekOf(report, s.workId), exact(e.at), describe(e), e.seconds, e.load, e.input, e.output, outcome(e)])),
  ];
  return `\uFEFF${rows.map((row) => row.map(cell).join(',')).join('\r\n')}\r\n`;
}

function Events({ events }) {
  return <table className="aie-table aie-times-events">
    <thead><tr><th scope="col">Time</th><th scope="col">What happened</th><th scope="col">Took</th><th scope="col">Result</th></tr></thead>
    <tbody>{events.map((e, i) => <tr key={i} className={PHASES.has(e.step) ? 'aie-times-phase' : ''}>
      <td>{clock.format(new Date(e.at))}</td>
      <td>{describe(e)}{e.output ? <span className="aie-muted-sm"> · {e.output} tokens</span> : null}</td>
      <td>{duration(e.seconds)}</td>
      <td className={['failed_checks', 'not_json', 'stopped_early', 'unread', 'no_answer', 'failed', 'timeout', 'no_connection', 'rate_limited', 'unavailable', 'recitation', 'blocked', 'refused', 'free_tier'].includes(e.result) ? 'aie-times-again' : ''}>{outcome(e)}</td>
    </tr>)}</tbody>
  </table>;
}

function Submission({ report, student: s }) {
  const [open, setOpen] = useState(false);
  return <details className="aie-report-item" onToggle={(e) => setOpen(e.currentTarget.open)}>
    <summary>
      <div className="aie-report-summary-left">
        <strong>{s.studentId}</strong>
        <span className="aie-muted-sm">{weekOf(report, s.workId)}</span>
        <Status tone={s.status === 'EVALUATED' ? 'good' : s.status === 'FAILED' ? 'bad' : 'warn'}>{words(s.status.toLowerCase())}</Status>
      </div>
      <span className="aie-times-short">
        <span className="aie-muted-sm">OCR {s.ocrReused ? 'used again' : duration(s.ocrSeconds)} · Model {duration(s.modelSeconds)}{s.retries ? ` · tried again ${s.retries}×` : ''}</span>
        <strong>{duration(s.totalSeconds)}</strong>
      </span>
    </summary>
    <dl className="aie-times-facts">
      <div><dt>OCR</dt><dd>{s.ocrReused ? 'Used again' : duration(s.ocrSeconds)}{s.ocrPages ? ` · ${s.ocrPages} ${s.ocrPages === 1 ? 'page' : 'pages'}` : ''}</dd></div>
      {s.secondReadingSeconds > 0 && <div><dt>Second reading</dt><dd>{duration(s.secondReadingSeconds)}</dd></div>}
      <div><dt>Model answers</dt><dd>{duration(s.modelSeconds)} · {s.modelCalls} {s.modelCalls === 1 ? 'call' : 'calls'}</dd></div>
      <div><dt>Model tried again</dt><dd>{s.retries ? `${s.retries} ${s.retries === 1 ? 'time' : 'times'} · ${duration(s.retrySeconds)}` : 'Never'}</dd></div>
      <div><dt>Checks and loading</dt><dd>{duration(s.otherSeconds)}</dd></div>
    </dl>
    {open && <div className="aie-report-body">
      {s.stages.length > 0 && <table className="aie-table aie-times-events">
        <thead><tr><th scope="col">Model work</th><th scope="col">Calls</th><th scope="col">Tried again</th><th scope="col">Took</th></tr></thead>
        <tbody>{s.stages.map((stage) => <tr key={stage.stage}>
          <td>{STAGES[stage.stage] || words(stage.stage)}</td><td>{stage.calls}</td><td>{stage.retries || '—'}</td><td>{duration(stage.seconds)}</td>
        </tr>)}</tbody>
      </table>}
      <h4>Step by step</h4>
      <Events events={s.events} />
    </div>}
  </details>;
}

/** Created, started, finished, and what happened for each submission. Only for the administrator who started the evaluation. */
export default function TimeReport({ job, onClose }) {
  const [report, setReport] = useState(null);
  const [error, setError] = useState('');
  const active = report && ['QUEUED', 'RUNNING', 'PAUSED'].includes(report.status);
  const [round, setRound] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${ACADEMIC_API}/ai-evaluations/${encodeURIComponent(job.id)}/times`, { signal: controller.signal, cache: 'no-store' })
      .then((data) => { setReport(data); setError(''); })
      .catch((e) => { if (!controller.signal.aborted) setError(e.message || 'Unable to load the time report.'); });
    return () => controller.abort();
  }, [job.id, round]);
  useEffect(() => {
    if (!active) return undefined;
    const timer = setInterval(() => setRound((n) => n + 1), 15_000);
    return () => clearInterval(timer);
  }, [active]);
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);

  const download = () => {
    const url = URL.createObjectURL(new Blob([timeReportCsv(report)], { type: 'text/csv;charset=utf-8' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = `evaluation-time-report-${report.id.slice(0, 8)}.csv`;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  return <div className="aie-modal-backdrop" onClick={onClose} role="dialog" aria-modal="true" aria-label="Time report">
    <div className="aie-modal aie-modal-pdf" onClick={(e) => e.stopPropagation()}>
      <div className="aie-modal-head">
        <div>
          <strong>Time report</strong>
          <div className="aie-muted-sm">{job.workMeta?.length ? job.workMeta.map((w) => `${w.courseName}, week ${w.weekNumber}`).join(' · ') : 'Evaluation'} · {job.evaluatorName}{job.runNo > 1 ? ` · Run ${job.runNo}` : ''}</div>
        </div>
        <div className="aie-modal-head-actions">
          {report?.recorded && <button type="button" className="aie-btn-ghost" onClick={download}>Download (CSV)</button>}
          <button type="button" className="aie-btn-ghost" onClick={onClose} aria-label="Close time report" autoFocus>✕</button>
        </div>
      </div>
      <div className="aie-modal-body aie-times-body">
        <Notice error>{error}</Notice>
        {!report ? !error && <div className="aie-muted-state">Loading the time report…</div> : <>
          <dl className="aie-times-facts">
            <div><dt>Created</dt><dd>{at(report.createdAt)}</dd></div>
            <div><dt>Started</dt><dd>{report.startedAt ? at(report.startedAt) : report.status === 'QUEUED' ? 'Not yet' : 'Not recorded'}</dd></div>
            <div><dt>Finished</dt><dd>{report.finishedAt ? at(report.finishedAt) : active ? 'Not yet' : 'Not recorded'}</dd></div>
            <div><dt>Waited in the queue</dt><dd>{duration(report.waitedSeconds)}</dd></div>
            <div><dt>Worked</dt><dd>{duration(report.workedSeconds)}</dd></div>
            <div><dt>Total time</dt><dd>{duration(report.elapsedSeconds)}</dd></div>
          </dl>
          {report.starts > 1 && <p className="aie-muted-sm">The workstation had to start this evaluation {report.starts} times.</p>}
          {active ? <Notice>{report.message || 'Waiting for the workstation.'} The times of each submission appear here when the evaluation ends.</Notice>
            : !report.recorded && <Notice>The times of each submission were not kept for this evaluation.</Notice>}
          {report.students.length > 0 && <>
            <h4>Submissions</h4>
            <div className="aie-report-list">{report.students.map((s) => <Submission key={`${s.workId}/${s.studentId}`} report={report} student={s} />)}</div>
          </>}
          {report.steps.length > 0 && <><h4>Steps for the whole evaluation</h4><Events events={report.steps} /></>}
        </>}
      </div>
    </div>
  </div>;
}
