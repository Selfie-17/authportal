import React, { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { ACADEMIC_API, downloadAcademic } from '../../services/academicsService';
import { draftForm } from '../../utils/aiDraft';
import { ending } from '../../utils/highlight';
import { isPdf } from '../../utils/fileContent';
import { labInsights, labMarks, labOcr, labRuns, shortSection } from '../../utils/labReport';
import { unsaved } from '../../utils/unsaved';
import { useDraft } from '../../utils/useDraft';
import { keepLayout, readLayout, within } from '../../utils/viewerLayout';
import MathText from '../../utils/mathRenderer';
import { Notice, istTime, useAcademicResource } from '../academics/AcademicUI';
import { Draft } from '../academics/EvaluationJobs';
import { useFileBytes } from '../files/useFileBytes';
import ContextPanel from './ContextPanel';
import ExtractedTextViewer from './ExtractedTextViewer';
import { Decided, DecisionForm, useDecision } from './LabDecision';
import { ReportInsights } from './ReportViewer';
import '../../styles/academics.css';
import '../../styles/file-viewer.css';
import '../../styles/lab-viewer.css';

const PdfDocument = lazy(() => import('./UploadedPdfViewer').then((module) => ({ default: module.PdfDocument })));
const FileContent = lazy(() => import('../files/FileContent'));

const VIEW = {
  faculty: { icon: '📋', label: 'Teacher report' },
  student: { icon: '🎓', label: 'Student report' },
  pdf: { icon: '📕', label: 'PDF' },
  files: { icon: '📁', label: 'Files' },
  ocr: { icon: '🔎', label: 'Text read from the record' },
  ai: { icon: '🤖', label: 'AI draft with evidence' },
  context: { icon: '🧭', label: 'What it is based on' },
};
const MAIN = ['faculty', 'student', 'pdf', 'files'];
const NARROW = '(max-width: 900px)';
const pdfOf = (files) => files.filter((file) => ending(file.filename) === 'pdf');

function State({ icon, title, children, role }) {
  return <div className="lv-state" role={role}>
    <div className="lv-state-icon">{icon}</div>
    <h3>{title}</h3>
    {children}
  </div>;
}

const Loading = ({ children }) => <State icon={<div className="spinner" />} title={children} role="status" />;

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

/** An uploaded file. Nothing in it is ever run. */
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
      <div className="lv-file-head">
        <span className="lab-file-name">{file.filename}</span>
        <button type="button" className="btn-header-action primary" onClick={download} title={`Download ${file.filename}`}><span>⬇</span><span>Download</span></button>
      </div>
      <div className="lab-file-scroll"><FileContent key={path} name={file.filename} bytes={bytes} onProblem={problem} /></div>
    </>}
  </Suspense>;
}

/** The files as a strip, and the chosen one below it. */
function FileList({ files, chosen, onChoose, name }) {
  const file = files.find((item) => item.id === chosen) || files[0];
  return <>
    {files.length > 1 && <div className="lv-files" role="group" aria-label={name}>
      {files.map((item) => <button key={item.id} type="button" className="lv-file" aria-pressed={item === file} title={item.filename} onClick={() => onChoose(item.id)}>
        <span className="lv-kind" data-kind={ending(item.filename)}>{ending(item.filename).slice(0, 5) || 'file'}</span>
        <span className="lv-file-name">{item.filename}</span>
      </button>)}
    </div>}
    <SubmittedFile key={file.id} file={file} />
  </>;
}

/** One half of the viewer. What was opened once stays as it is, so the place in a report is kept while another part is shown. */
function Panel({ side, place, view, extra, fileCount, onView, alone, onAlone, narrow, hidden, render }) {
  const [opened, setOpened] = useState([view]);
  useEffect(() => { setOpened((before) => (before.includes(view) ? before : [...before, view])); }, [view]);
  return <section className="lv-panel" data-side={side} data-place={place} data-view={view} aria-label={place === 'left' ? 'Left panel' : 'Right panel'} aria-hidden={hidden || undefined}>
    <header className="lv-tabs">
      <div className="lv-tab-group" role="group" aria-label="Show in this panel">
        {MAIN.map((key) => <button key={key} type="button" className="lv-tab" data-view={key} aria-pressed={view === key} onClick={() => onView(key)}>
          <span aria-hidden="true">{VIEW[key].icon}</span> {VIEW[key].label}{key === 'files' && <> <b>{fileCount}</b></>}
        </button>)}
        {extra.length > 0 && <select className={`lv-more${extra.includes(view) ? ' active' : ''}`} aria-label="More to show" value={extra.includes(view) ? view : ''} onChange={(event) => onView(event.target.value)}>
          <option value="" disabled>More</option>
          {extra.map((key) => <option key={key} value={key}>{VIEW[key].icon} {VIEW[key].label}</option>)}
        </select>}
      </div>
      {!narrow && <button type="button" className="lv-icon" onClick={onAlone} aria-pressed={alone} aria-label={alone ? 'Show both panels' : 'Show only this panel'} title={alone ? 'Show both panels' : 'Show only this panel'}>
        {alone ? '◫' : '⤢'}</button>}
    </header>
    <div className="lv-body">
      {[...new Set([...opened, view])].map((key) => <div key={key} className={`lv-view${key === view ? ' shown' : ''}`} data-view={key}>{render(key)}</div>)}
    </div>
  </section>;
}

/** The line between the panels: dragged with the pointer, or moved with the arrow keys. */
function Divider({ split, onSplit, onEnd }) {
  const [dragging, setDragging] = useState(false);
  const move = (event) => {
    if (!dragging) return;
    const box = event.currentTarget.parentElement.getBoundingClientRect();
    onSplit(within(((event.clientX - box.left) / box.width) * 100));
  };
  const stop = () => { if (dragging) { setDragging(false); onEnd(); } };
  const onKey = (event) => {
    const step = { ArrowLeft: -2, ArrowRight: 2 }[event.key];
    if (!step) return;
    event.preventDefault();
    onSplit(within(split + step));
  };
  return <div className={`lv-divider${dragging ? ' dragging' : ''}`} role="separator" tabIndex={0} aria-orientation="vertical" aria-label="Width of the panels"
    aria-valuenow={Math.round(split)} aria-valuemin={25} aria-valuemax={75} title="Drag to change the width. Double-click for equal halves."
    onPointerDown={(event) => { event.preventDefault(); event.currentTarget.setPointerCapture(event.pointerId); event.currentTarget.focus(); setDragging(true); }}
    onPointerMove={move} onPointerUp={stop} onPointerCancel={stop} onKeyDown={onKey} onKeyUp={onEnd} onDoubleClick={() => { onSplit(50); onEnd(); }}><span /></div>;
}

/** The final mark. Only a teacher who can decide changes it, and it is saved with the approval. */
function FinalMark({ marks, edit }) {
  const value = edit ? edit.value : marks.total == null ? '' : String(marks.total);
  const number = value.trim() === '' ? NaN : Number(value);
  const step = (by) => edit.set(String(Math.min(marks.max, Math.max(0, Math.round((number + by) * 100) / 100))));
  return <div className="lv-mark">
    <span className="lv-mark-label">Marks</span>
    {edit && <button type="button" className="marks-stepper-btn decrement" onClick={() => step(-1)} disabled={!(number > 0)} aria-label="Decrease mark by 1">−</button>}
    <input type="text" inputMode="decimal" placeholder="—" value={value} readOnly={!edit} aria-label={`Awarded marks out of ${marks.max}`} onChange={(event) => edit?.set(event.target.value)} />
    <span className="lv-mark-max">/ {marks.max}</span>
    {edit && <button type="button" className="marks-stepper-btn increment" onClick={() => step(1)} disabled={!(number < marks.max)} aria-label="Increase mark by 1">+</button>}
  </div>;
}

/** The five parts of one experiment. */
function Sections({ sections, full }) {
  return <ul className={`lv-sections${full ? ' full' : ''}`}>{sections.map((section, i) => <li key={section.id} data-part={i % 5} title={section.name}>
    <span>{full ? section.name : shortSection(section)}</span>
    <strong>{section.score ?? '—'}<small> / {section.max}</small></strong>
    <i style={{ width: `${Math.min(100, ((section.score || 0) / section.max) * 100)}%` }} />
  </li>)}</ul>;
}

/** One evaluation of the submission. Its key is the job, so what was typed always belongs to this draft. */
function Run({ run, data, files, workId, studentId, week, layout, arrange, chosen, setChosen, narrow, admin, onDecided }) {
  const { evaluation } = run;
  const draftKey = `ai:${run.jobId}:${workId}:${studentId}`;
  const { value: form, change: setForm } = useDraft(draftKey, () => (evaluation ? draftForm(evaluation) : null));
  const [alone, setAlone] = useState(null); // 'first' or 'second' when only one panel is shown
  const [more, setMore] = useState(false);
  const decision = useDecision({ workId, studentId, draft: run, handin: data.handin, evaluationReport: data.evaluationReport, form, onDecided: () => { unsaved.drop(draftKey); onDecided(); } });
  const marks = labMarks(run);
  const open = run.state === 'WAITING';
  const canDecide = open && data.canDecide && Boolean(form);
  const single = marks.experiments.length === 1 && marks.experiments[0].id;
  const edit = canDecide && {
    value: form.marks,
    set: (mark) => setForm({ marks: mark, ...(single && { items: { ...form.items, [single]: { ...form.items[single], mark } } }) }),
  };
  const pdfs = pdfOf(files);
  const extra = ['ocr', 'ai', 'context'].filter((key) => (key === 'ocr' ? run.pages.includes('ocr') : key === 'ai' ? evaluation : run.evaluator?.startsWith('v0')));
  // What was open for another student may not exist here. The four main parts always have their place and say what is missing.
  const viewOf = (side) => (MAIN.includes(layout[side]) || extra.includes(layout[side]) ? layout[side] : side === 'first' ? 'faculty' : 'pdf');
  const show = (side, view) => arrange({ [side]: view });

  useEffect(() => {
    if (!more) return undefined;
    const onKey = (event) => { if (event.key === 'Escape') setMore(false); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [more]);

  const pagePath = (name) => `${ACADEMIC_API}/weeks/${workId}/ai-drafts/page?${new URLSearchParams({ studentId, jobId: run.jobId, view: name })}`;
  const content = (side) => (view) => {
    const choose = (kind) => (id) => setChosen({ ...chosen, [side]: { ...chosen[side], [kind]: id } });
    if (view === 'faculty' || view === 'student') {
      if (run.pages.includes(view)) return <ReportPage path={pagePath(view)} title={`${VIEW[view].label} · ${studentId} · ${week}`} />;
      return <State icon={VIEW[view].icon} title={`${VIEW[view].label} not available`}>
        <p>{run.message || `Evaluator ${run.evaluator || ''} saved no ${VIEW[view].label.toLowerCase()} for this submission.`}</p>
        {evaluation && <button type="button" className="btn-secondary" onClick={() => show(side, 'ai')}>Show the AI draft</button>}
      </State>;
    }
    if (view === 'pdf') return pdfs.length ? <FileList files={pdfs} chosen={chosen[side].pdf} onChoose={choose('pdf')} name="PDF files" />
      : <State icon="📕" title="No PDF was handed in">{files.length > 0 && <button type="button" className="btn-secondary" onClick={() => show(side, 'files')}>Show the other files</button>}</State>;
    if (view === 'files') return files.length ? <FileList files={files} chosen={chosen[side].file ?? files.find((file) => !pdfs.includes(file))?.id} onChoose={choose('file')} name="Uploaded files" />
      : <State icon="📁" title="No submitted files"><p>No files are stored for this submission.</p></State>;
    if (view === 'ocr') return <StoredPage path={pagePath('ocr')}>{(page) => <div className="lv-scroll"><ExtractedTextViewer studentId={studentId} week={week} report={{ ocr: labOcr(page.text) }} plain /></div>}</StoredPage>;
    if (view === 'ai') return evaluation && <div className="lv-scroll lv-paper"><Draft data={evaluation} /></div>;
    return <div className="lv-scroll lv-paper"><ContextPanel workId={workId} studentId={studentId} jobId={run.jobId} admin={admin} opened /></div>;
  };

  const sides = narrow ? [layout.swapped ? 'second' : 'first'] : ['first', 'second'];
  const only = narrow ? null : alone;
  const { assessment, strengths, recommendations } = evaluation ? labInsights(evaluation) : {};
  const approve = async () => { if (!(await decision.decide('APPROVED'))) setMore(true); };

  return <>
    <div className="lv-panels" data-only={only ? 'yes' : undefined} style={narrow || only ? undefined : { gridTemplateColumns: `minmax(0, ${layout.split}fr) 14px minmax(0, ${100 - layout.split}fr)` }}>
      {sides.map((side) => <Panel key={side} {...{ side, narrow, extra }} place={(side === 'first') !== layout.swapped ? 'left' : 'right'} view={viewOf(side)} fileCount={files.length}
        onView={(view) => show(side, view)} alone={only === side} hidden={Boolean(only) && only !== side} onAlone={() => setAlone(only ? null : side)} render={content(side)} />)}
      {!narrow && !only && <Divider split={layout.split} onSplit={(split) => arrange({ split }, false)} onEnd={() => arrange({})} />}
    </div>

    <footer className="lv-bottom">
      {more && <div className="lv-sheet" role="region" aria-label="Review">
        <div className="lv-sheet-part">
          <h3>📊 Marks of each part</h3>
          {marks.experiments.length ? marks.experiments.map((item) => <div key={item.id} className="lab-experiment">
            {marks.experiments.length > 1 && <h4>{item.id} · {item.title} · {item.total} / 100</h4>}
            <Sections sections={item.sections} full />
          </div>) : <p>{run.message || 'There are no marks for this submission.'}</p>}
          {evaluation && <div className="lv-assessment"><h4>Overall assessment</h4><p><MathText text={assessment || 'No summary was written.'} /></p></div>}
          <ReportInsights strengths={strengths} recommendations={recommendations} />
        </div>
        <div className="lv-sheet-part">
          <h3>📝 Teacher review</h3>
          <p className="feedback-hint">These marks become official only when a teacher of this lab approves them.</p>
          {run.review ? <Decided review={run.review} />
            : canDecide ? <DecisionForm draft={run} handin={data.handin} evaluationReport={data.evaluationReport} form={form} setForm={setForm} decision={decision} />
              : <Notice>{run.state === 'OUTDATED' ? 'The student submitted newer work or a newer evaluation exists, so this draft can no longer be approved.'
                : open ? 'A teacher of this lab has to approve it.' : 'There is no draft to approve. Please check this submission yourself.'}</Notice>}
        </div>
      </div>}
      <div className="lv-bar">
        <FinalMark marks={marks} edit={edit} />
        {marks.experiments.length === 1 && marks.experiments[0].sections.length > 0 ? <Sections sections={marks.experiments[0].sections} />
          : <span className="lv-drafted">{marks.experiments.map((item) => `${item.id}: ${item.total} / ${marks.max}`).join(' · ')}</span>}
        <div className="lv-actions">
          <button type="button" className="lv-more-button" aria-expanded={more} onClick={() => setMore(!more)}>{canDecide ? 'Feedback and more' : 'Details'} <span aria-hidden="true">{more ? '▾' : '▴'}</span></button>
          {canDecide && <button type="button" className="lv-approve" disabled={Boolean(decision.busy)} onClick={approve}>{decision.busy === 'APPROVED' ? 'Saving…' : '✓ Approve and save marks'}</button>}
        </div>
      </div>
    </footer>
  </>;
}

/** Whether the screen is too narrow for two panels. */
function useNarrow() {
  const [narrow, setNarrow] = useState(() => window.matchMedia(NARROW).matches);
  useEffect(() => {
    const media = window.matchMedia(NARROW);
    const changed = () => setNarrow(media.matches);
    media.addEventListener('change', changed);
    return () => media.removeEventListener('change', changed);
  }, []);
  return narrow;
}

/**
 * The report viewer for the evaluations of a lab submission: two panels, and each one shows the teacher report, the student report,
 * the PDF or an uploaded file. Administrators read; only the lab's teachers decide.
 */
export default function LabReportView({ workId, studentId, week, subject, section, admin = false, onBack, onDecided }) {
  const [reload, setReload] = useState(0);
  const [jobId, setJobId] = useState(null);
  const [layout, setLayout] = useState(() => readLayout());
  const [chosen, setChosen] = useState({ first: {}, second: {} });
  const narrow = useNarrow();
  const latest = useRef(layout);
  /** keep: whether the browser remembers it. While the line is dragged it does not. */
  const arrange = (change, keep = true) => {
    latest.current = { ...latest.current, ...change };
    setLayout(latest.current);
    if (keep) keepLayout(latest.current);
  };
  const query = `studentId=${encodeURIComponent(studentId)}`;
  const { data, error } = useAcademicResource(`${ACADEMIC_API}/weeks/${workId}/ai-drafts?${query}`, reload);
  const runs = data ? labRuns(data) : [];
  const run = runs.find((item) => item.jobId === jobId) || runs[0];
  // An evaluation of an earlier hand-in belongs to the files of that hand-in.
  const newest = !run || run.revision === data.handin?.revision;
  const earlier = useAcademicResource(newest ? null : `${ACADEMIC_API}/weeks/${workId}/history?${query}`);
  const files = (newest ? data?.handin : earlier.data?.find((item) => item.revision === run.revision))?.files || [];

  if (!run) {
    return <div className="lab-viewer"><div className="lv-empty">
      {!data && !error ? <Loading>Loading the evaluation…</Loading>
        : <State icon={error ? '⚠️' : '📋'} title={error ? 'Failed to load the report' : 'Report not available yet'} role={error ? 'alert' : undefined}>
          <p>{error ? error.message : 'No evaluation is stored for this submission yet.'}</p>
          {error && <><button type="button" className="btn-secondary" onClick={() => setReload((now) => now + 1)}>Try again</button>{' '}</>}
        </State>}
      <button type="button" className="btn-secondary" onClick={onBack}>← Back to Table</button>
    </div></div>;
  }

  const marks = labMarks(run);
  return <div className="lab-viewer">
    <header className="lv-top">
      <button type="button" className="lv-back" onClick={onBack} aria-label="Back to the table">←<span> Back</span></button>
      <div className="lv-who"><strong>{studentId}</strong><span>{[subject, section].filter(Boolean).join(' · ')}</span></div>
      <span className="lv-chip">{week}</span>
      {runs.length > 1 ? <label className="lv-chip lv-run"><span>Evaluation</span>
        <select value={run.jobId} onChange={(event) => setJobId(event.target.value)}>
          {runs.map((item) => <option key={item.jobId} value={item.jobId}>{[item.evaluator, istTime(item.createdMs), item.label].filter(Boolean).join(' · ')}</option>)}
        </select>
      </label> : run.evaluator && <span className="lv-chip">Evaluator {run.evaluator}</span>}
      <span className="lv-space" />
      {marks.total != null && <span className={`lv-total${marks.total >= 50 ? '' : ' low'}`}><strong>{marks.total}</strong> / {marks.max}</span>}
      <span className={`lv-state-chip ${run.review ? run.tone : 'open'}`}>{run.label}</span>
      <button type="button" className="lv-swap" onClick={() => arrange({ swapped: !layout.swapped })}>⇄ {narrow ? 'Other panel' : 'Swap sides'}</button>
    </header>
    <Run key={run.jobId} {...{ run, data, files, workId, studentId, week, layout, arrange, chosen, setChosen, narrow, admin }}
      onDecided={() => { setReload((now) => now + 1); onDecided?.(); }} />
  </div>;
}
