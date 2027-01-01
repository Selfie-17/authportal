import React, { lazy, Suspense, useEffect, useState } from 'react';
import { ACADEMIC_API, downloadAcademic } from '../../services/academicsService';
import { draftForm } from '../../utils/aiDraft';
import { ending } from '../../utils/highlight';
import { isPdf } from '../../utils/fileContent';
import { firstFile, labInsights, labMarks, labOcr, labRuns } from '../../utils/labReport';
import { unsaved } from '../../utils/unsaved';
import { useDraft } from '../../utils/useDraft';
import MathText from '../../utils/mathRenderer';
import { istTime, useAcademicResource } from '../academics/AcademicUI';
import { Draft } from '../academics/EvaluationJobs';
import { useFileBytes } from '../files/useFileBytes';
import ContextPanel from './ContextPanel';
import ExtractedTextViewer from './ExtractedTextViewer';
import { Decided, DecisionForm } from './LabDecision';
import { PaneHeader, ReportHeader, ReportInsights, ReportSelector, ReportTabs } from './ReportViewer';
import '../../styles/academics.css';
import '../../styles/file-viewer.css';

const PdfDocument = lazy(() => import('./UploadedPdfViewer').then((module) => ({ default: module.PdfDocument })));
const FileContent = lazy(() => import('../files/FileContent'));

const REPORTS = {
  ocr: { icon: '📄', label: 'OCR Text', title: 'OCR Extracted Text' },
  faculty: { icon: '📋', label: 'Faculty Report', title: 'Faculty Evaluation Report' },
  student: { icon: '🎓', label: 'Student Report', title: 'Student Evaluation Report' },
  ai: { icon: '🤖', label: 'AI Draft', title: 'AI Draft with Evidence' },
};
const pill = (key) => ({ key, label: `${REPORTS[key].icon} ${REPORTS[key].label}`, title: `View: ${REPORTS[key].title}` });

function State({ icon, title, children, role }) {
  return <div className="portal-card side-by-side-empty-report" role={role}>
    <div className="empty-state-icon">{icon}</div>
    <h3>{title}</h3>
    {children}
  </div>;
}

const Loading = ({ children }) => <State icon={<div className="spinner" style={{ margin: '0 auto' }} />} title={children} role="status" />;

/** One stored page of an evaluation, loaded when it is opened. */
function StoredPage({ path, children }) {
  const [attempt, setAttempt] = useState(0);
  const { data, error } = useAcademicResource(path, attempt);
  if (error) return <State icon="⚠️" title="The report could not be loaded" role="alert">
    <p>{error.message}</p>
    <button type="button" className="btn-secondary" onClick={() => setAttempt((now) => now + 1)}>Try again</button>
  </State>;
  return data ? children(data) : <Loading>Loading the report…</Loading>;
}

/** The empty sandbox keeps a report from running anything or reaching the portal. */
const ReportPage = ({ path, title }) => <StoredPage path={path}>{(page) => (
  <iframe title={title} sandbox="" srcDoc={page.html} className="lab-report-frame" />)}</StoredPage>;

/** An uploaded file inside a pane. Nothing in it is ever run. */
function SubmittedFile({ file }) {
  const path = `${ACADEMIC_API}/files/${file.id}`;
  const { bytes, error, problem, retry } = useFileBytes(path);
  const [url, setUrl] = useState(null);
  const pdf = Boolean(bytes) && ending(file.filename) === 'pdf' && isPdf(bytes);
  useEffect(() => {
    if (!pdf) return undefined;
    const made = URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }));
    setUrl(made);
    return () => { URL.revokeObjectURL(made); setUrl(null); };
  }, [pdf, bytes]);
  const download = () => downloadAcademic(path, file.filename).catch((failure) => problem(`The file could not be downloaded: ${failure.message}`));

  if (error) return <State icon="📑" title="Preview not available" role="alert">
    <p>{error}</p>
    <button type="button" className="btn-secondary" onClick={retry}>Try again</button>{' '}
    <button type="button" className="btn-secondary" onClick={download}>Download instead</button>
  </State>;
  if (!bytes || (pdf && !url)) return <Loading>Opening the file…</Loading>;
  return <Suspense fallback={<Loading>Opening the file…</Loading>}>
    {pdf ? <PdfDocument blobUrl={url} title={file.filename} filename={file.filename} onDownload={download} fitted /> : <>
      <div className="side-by-side-col-header">
        <div className="col-header-left">
          <span className="side-col-title">📁 <span className="lab-file-name">{file.filename}</span></span>
          <span className="col-header-badge">{ending(file.filename).toUpperCase() || 'FILE'}</span>
        </div>
        <div className="col-header-actions">
          <button type="button" className="btn-header-action primary" onClick={download} title={`Download ${file.filename}`}><span>⬇</span><span>Download</span></button>
        </div>
      </div>
      <div className="lab-file-scroll"><FileContent key={path} name={file.filename} bytes={bytes} onProblem={problem} /></div>
    </>}
  </Suspense>;
}

/** The final mark. A teacher who can decide changes it here or below; it is saved with the approval. */
function FinalScore({ marks, run, edit }) {
  const value = edit ? edit.value : marks.total == null ? '' : String(marks.total);
  const number = value.trim() === '' ? NaN : Number(value);
  const step = (by) => edit.set(String(Math.min(marks.max, Math.max(0, Math.round((number + by) * 100) / 100))));
  const drafted = marks.experiments.map((item) => `${marks.experiments.length > 1 ? `${item.id}: ` : ''}${item.total} / ${marks.max}`).join(' · ');
  return <div className="report-score-box">
    <span className="score-label">FINAL SCORE</span>
    <div className="marks-stepper-widget">
      {edit && <button type="button" className="marks-stepper-btn decrement" onClick={() => step(-1)} disabled={!(number > 0)} aria-label="Decrease mark by 1">−</button>}
      <div className="marks-input-wrapper">
        <input type="text" inputMode="decimal" className="marks-stepper-input" placeholder="—" value={value} readOnly={!edit}
          aria-label={`Awarded marks out of ${marks.max}`} onChange={(event) => edit?.set(event.target.value)} />
        <span className="marks-stepper-scale">/ {marks.max}</span>
      </div>
      {edit && <button type="button" className="marks-stepper-btn increment" onClick={() => step(1)} disabled={!(number < marks.max)} aria-label="Increase mark by 1">+</button>}
    </div>
    {drafted && <div className="marks-total-raw-text">AI draft: {drafted}</div>}
    {run.state === 'WAITING' && <div className="marks-status-area"><span className="marks-status-pill saving">Saved on approval</span></div>}
  </div>;
}

function ScoreBreakdown({ experiments }) {
  if (!experiments.some((item) => item.sections.length)) return null;
  return <div className="score-breakdown-section">
    <div className="score-breakdown-header">
      <span className="score-breakdown-title"><span className="breakdown-icon">📊</span> Section-by-Section Score Breakdown</span>
    </div>
    {experiments.map((item) => <div key={item.id} className="lab-experiment">
      {experiments.length > 1 && <h4>{item.id} · {item.title} · {item.total} / 100</h4>}
      <div className="score-cards-grid">{item.sections.map((section, i) => <div key={section.id} className="score-card">
        <div className="score-card-header">
          <span className="score-card-number">{i + 1}</span>
          <span className="score-card-label" title={section.name}>{section.name}</span>
        </div>
        <div className="section-stepper-widget"><div className="sec-step-pill">
          <strong className="sec-step-input">{section.score ?? '—'}</strong><span className="sec-step-denom">/ {section.max}</span>
        </div></div>
      </div>)}</div>
    </div>)}
  </div>;
}

/** One evaluation of the submission. Its key is the job, so what was typed always belongs to this draft. */
function Run({ run, runs, data, files, workId, studentId, week, tab, setTab, view, setView, panes, setPanes, admin, onRun, onDecided }) {
  const { evaluation } = run;
  const draftKey = `ai:${run.jobId}:${workId}:${studentId}`;
  const { value: form, change: setForm } = useDraft(draftKey, () => (evaluation ? draftForm(evaluation) : null));
  const marks = labMarks(run);
  const open = run.state === 'WAITING';
  const canDecide = open && data.canDecide;
  const single = marks.experiments.length === 1 && marks.experiments[0].id;
  const edit = canDecide && {
    value: form.marks,
    set: (mark) => setForm({ marks: mark, ...(single && { items: { ...form.items, [single]: { ...form.items[single], mark } } }) }),
  };
  const pagePath = (name) => `${ACADEMIC_API}/weeks/${workId}/ai-drafts/page?${new URLSearchParams({ studentId, jobId: run.jobId, view: name })}`;
  const has = (name) => (name === 'ai' ? Boolean(evaluation) : run.pages.includes(name));
  // The faculty report always has its place, also when there is none.
  const reports = ['faculty', 'student', 'ai'].filter((name) => name === 'faculty' || has(name));

  const missing = (name) => {
    const others = ['ai', 'ocr'].filter((other) => other !== name && has(other));
    return <State icon={REPORTS[name].icon} title={`${REPORTS[name].label} not available`}>
      <p>{run.message || `Evaluator ${run.evaluator || ''} saved no ${REPORTS[name].label.toLowerCase()} for this submission.`}</p>
      {others.length > 0 && <p className="empty-state-hint">Also available for this evaluation: <strong>{others.map((other) => REPORTS[other].label).join(', ')}</strong></p>}
    </State>;
  };

  const review = (open || run.review || run.state === 'OUTDATED') && <div className="report-feedback-section">
    <div className="feedback-section-header">
      <h3>📝 Teacher Review</h3>
      <p className="feedback-hint">These marks become official only when a teacher of this lab approves them.</p>
    </div>
    {run.review ? <Decided review={run.review} />
      : !open ? <p>The student submitted newer work or a newer evaluation exists, so this draft can no longer be approved.</p>
        : canDecide ? <DecisionForm workId={workId} studentId={studentId} draft={run} handin={data.handin} evaluationReport={data.evaluationReport}
          form={form} setForm={setForm} onDecided={() => { unsaved.drop(draftKey); onDecided(); }} />
          : <p>A teacher of this lab has to approve it.</p>}
  </div>;

  const report = (name) => {
    const { assessment, strengths, recommendations } = evaluation ? labInsights(evaluation) : {};
    return <>
      {name === 'faculty' && evaluation && <>
        <div className="report-summary-banner">
          <FinalScore marks={marks} run={run} edit={edit} />
          <div className="report-assessment-box">
            <span className="assessment-label">Overall Assessment</span>
            <p className="assessment-text"><MathText text={assessment || 'No summary was written.'} /></p>
          </div>
        </div>
        <ScoreBreakdown experiments={marks.experiments} />
        <ReportInsights strengths={strengths} recommendations={recommendations} />
      </>}
      <div className="report-section-block">
        <h3 className="section-title">{name === 'faculty' ? '🔬 Detailed Faculty Report' : `${REPORTS[name].icon} ${REPORTS[name].title}`}</h3>
        {!has(name) ? missing(name) : name === 'ai' ? <Draft data={evaluation} />
          : <ReportPage path={pagePath(name)} title={`${REPORTS[name].label} · ${studentId} · ${week}`} />}
      </div>
      {name !== 'student' && run.evaluator?.startsWith('v0') && <ContextPanel workId={workId} studentId={studentId} jobId={run.jobId} admin={admin} />}
      {name !== 'student' && review}
    </>;
  };

  const shown = reports.includes(view) ? view : 'faculty';
  const tabs = <ReportTabs active={tab} onSelect={setTab} sideBySideTitle="Compare the reports with the submitted files">
    <div className="lab-selectors">
      {runs.length > 1 && <label className="report-select-model-group">
        <span className="report-select-model-label">Evaluation:</span>
        <select className="pane-file-select" value={run.jobId} onChange={(event) => onRun(event.target.value)}>
          {runs.map((item) => <option key={item.jobId} value={item.jobId}>
            {[item.evaluator, istTime(item.createdMs), item.label].filter(Boolean).join(' · ')}
          </option>)}
        </select>
      </label>}
      {tab === 'evaluation' && <ReportSelector items={reports.map(pill)} current={shown} onSelect={setView} />}
    </div>
  </ReportTabs>;

  if (tab === 'evaluation') return <>{tabs}<div className="report-main-card">{report(shown)}</div></>;

  const choices = [...(has('ocr') ? ['ocr'] : []), ...reports];
  const pane = (side) => {
    const chosen = panes[side];
    const wanted = files.find((file) => `file:${file.id}` === chosen);
    const name = choices.includes(chosen) ? chosen : null;
    // The report stands on the left and the student's PDF on the right until something else is chosen.
    const file = name ? null : wanted || (side === 'right' ? firstFile(files) : null);
    const current = name || (file ? `file:${file.id}` : side === 'left' ? 'faculty' : 'none');
    const select = (key) => setPanes({ ...panes, [side]: key });
    return <div className={`side-by-side-column ${side === 'left' ? 'ocr-column' : 'pdf-column'}`} aria-label={side === 'left' ? 'Left panel' : 'Right panel'} role="region">
      <PaneHeader icon={file || current === 'none' ? '📁' : REPORTS[current].icon} title={file || current === 'none' ? 'Submitted File' : REPORTS[current].title}
        items={choices.map(pill)} current={current} onSelect={select}>
        {files.length > 0 && <select className={`pane-file-select ${file ? 'active' : ''}`} aria-label="Submitted file" value={file ? current : ''}
          onChange={(event) => select(event.target.value)}>
          <option value="" disabled>📁 Submitted files ({files.length})</option>
          {files.map((item) => <option key={item.id} value={`file:${item.id}`}>{item.filename}</option>)}
        </select>}
      </PaneHeader>
      {file ? <SubmittedFile key={file.id} file={file} />
        : current === 'none' ? <State icon="📁" title="No submitted files"><p>No files are stored for this submission.</p></State>
          : current === 'ocr' ? <StoredPage path={pagePath('ocr')}>{(page) => <ExtractedTextViewer studentId={studentId} week={week} report={{ ocr: labOcr(page.text) }} plain />}</StoredPage>
            : <div className="side-by-side-report-scroll-view">{report(current)}</div>}
    </div>;
  };
  return <>{tabs}<div className="report-side-by-side-layout">{pane('left')}{pane('right')}</div></>;
}

/**
 * The report viewer for the evaluations of a lab submission. It opens with the faculty report, and every report, the OCR
 * text and every uploaded file can stand beside another one. Administrators read; only the lab's teachers decide.
 */
export default function LabReportView({ workId, studentId, week, subject, section, admin = false, onBack, onDecided }) {
  const [reload, setReload] = useState(0);
  const [jobId, setJobId] = useState(null);
  const [tab, setTab] = useState('evaluation');
  const [view, setView] = useState('faculty');
  const [panes, setPanes] = useState({ left: 'faculty', right: null });
  const query = `studentId=${encodeURIComponent(studentId)}`;
  const { data, error } = useAcademicResource(`${ACADEMIC_API}/weeks/${workId}/ai-drafts?${query}`, reload);
  const runs = data ? labRuns(data) : [];
  const run = runs.find((item) => item.jobId === jobId) || runs[0];
  // An evaluation of an earlier hand-in belongs to the files of that hand-in.
  const newest = !run || run.revision === data.handin?.revision;
  const earlier = useAcademicResource(newest ? null : `${ACADEMIC_API}/weeks/${workId}/history?${query}`);
  const files = (newest ? data?.handin : earlier.data?.find((item) => item.revision === run.revision))?.files || [];

  if (!run) {
    return <div className="portal-card" style={{ padding: '3rem', textAlign: 'center' }}>
      {!data && !error ? <><div className="spinner" style={{ margin: '0 auto 1rem' }} /><h3>Loading Evaluation Report...</h3></> : <>
        <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>{error ? '⚠️' : '📋'}</div>
        <h3>{error ? 'Failed to Load Report' : 'Report Not Available Yet'}</h3>
        <p style={{ color: '#64748b', margin: '0.5rem 0 1.5rem' }}>{error ? error.message : 'No evaluation is stored for this submission yet.'}</p>
        {error && <button type="button" className="btn-secondary" onClick={() => setReload((now) => now + 1)}>Try again</button>}{' '}
      </>}
      <button type="button" className="btn-secondary" onClick={onBack}>← Back to Table</button>
    </div>;
  }

  const marks = labMarks(run);
  return <div className="teacher-report-container lab-report">
    <ReportHeader onBack={onBack} studentId={studentId} week={week} section={section}>
      {subject && <span className="section-badge">{subject}</span>}
      {run.evaluator && <span className="provider-model-badge ollama">Evaluator {run.evaluator}</span>}
      {marks.total != null && <span className={`academic-grade-badge ${marks.total >= 50 ? 'grade-good' : 'grade-fail'}`}>Marks: <strong>{marks.total} / {marks.max}</strong></span>}
      <span className={`approval-status-badge ${run.tone}`}>{run.label}</span>
      <span className={`review-badge-header ${run.review ? 'reviewed' : 'not-reviewed'}`}>{run.review ? 'Reviewed ✓' : 'Not Reviewed'}</span>
    </ReportHeader>
    <Run key={run.jobId} {...{ run, runs, data, files, workId, studentId, week, tab, setTab, view, setView, panes, setPanes, admin }} onRun={setJobId}
      onDecided={() => { setReload((now) => now + 1); onDecided?.(); }} />
  </div>;
}
