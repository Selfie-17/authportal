import React, { lazy, Suspense, useEffect, useMemo, useRef, useState } from 'react';
import { ACADEMIC_API, academicData, downloadEvaluations, sendAcademic } from '../../services/academicsService';
import AiExportPanel from './AiExportPanel';
import { Draft, EVALUATORS, EvaluatorSelect, V3_NOTICE, evaluatorFor, useEvaluators } from './EvaluationJobs';
import ReportPages from './ReportPages';
import TimeReport, { duration } from './TimeReport';
import V3Progress, { VersionComparison } from './V3Progress';
import SubmittedFiles from '../files/SubmittedFiles';
import { pollJobs } from '../../utils/pollJobs';
import Pagination from '../admin/Pagination';
import { Notice, Status, currentTerm, formatSectionLabel, istTime, sessionLabel } from './AcademicUI';

const FileViewer = lazy(() => import('../files/FileViewer'));
const EVAL_API = `${ACADEMIC_API}/ai-evaluations`;
const PAGE_SIZE = 25;

const PROFILES = [
  { key: 'data_structures_lab', label: 'Data Structures (C)', match: /\b(ds|data\s*structures|26cs1282)\b/i },
  { key: 'oop_java_lab', label: 'Object-Oriented Programming (Java)', match: /\b(oop|oops|java|26cs2181)\b/i },
  { key: 'data_science_python_lab', label: 'Data Science (Python)', match: /\b(dsp|data\s*science|23cs2282)\b/i },
  { key: 'web_technologies_lab', label: 'Web Technologies', match: /\b(wt|web\s*tech|23cs2283)\b/i },
  { key: 'ann_lab', label: 'Artificial Neural Networks', match: /\b(ann|neural|26da1182)\b/i },
  { key: 'ads_python_lab', label: 'Advanced Data Structures (Python)', match: /\b(ads|advanced\s*data|26da1181)\b/i },
];

function guessProfile(labName = '') {
  const hit = PROFILES.find((p) => p.match.test(labName));
  return hit ? hit.key : '';
}

function profileLabel(key) {
  return PROFILES.find((p) => p.key === key)?.label || 'Select profile';
}

function isPdfFile(f) {
  return String(f?.filename || '').toLowerCase().endsWith('.pdf');
}

function isActiveJob(job) {
  return job.status === 'QUEUED' || job.status === 'RUNNING';
}

/** What was done with evaluations that are not finished. */
const DONE = { PAUSE: 'Paused', CONTINUE: 'Back in the queue', CANCEL: 'Cancelled' };
const canPause = (job) => job.canControl && isActiveJob(job);
const isPaused = (job) => job.canControl && job.status === 'PAUSED';
const evaluationCount = (n) => `${n} ${n === 1 ? 'evaluation' : 'evaluations'}`;

function CircleCheck({ checked, disabled, indeterminate, onChange, label }) {
  return (
    <button
      type="button"
      role="checkbox"
      aria-checked={indeterminate ? 'mixed' : checked}
      aria-label={label}
      disabled={disabled}
      onClick={(e) => {
        e.stopPropagation();
        if (!disabled) onChange();
      }}
      className={`aie-check${checked ? ' checked' : ''}${indeterminate ? ' mixed' : ''}${disabled ? ' disabled' : ''}`}
    >
      {checked ? (
        <svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3.2" strokeLinecap="round" strokeLinejoin="round">
          <polyline points="20 6 9 17 4 12" />
        </svg>
      ) : indeterminate ? (
        <span className="aie-check-dash" />
      ) : null}
    </button>
  );
}

/** Three-dot menu of a job. Closes on Escape, on a click elsewhere and after a choice. */
function JobMenu({ label, items }) {
  const [place, setPlace] = useState(null);
  const box = useRef(null);
  const trigger = useRef(null);

  useEffect(() => {
    if (!place) return undefined;
    box.current?.querySelector('[role="menuitem"]:not(:disabled)')?.focus();
    const close = () => setPlace(null);
    const outside = (e) => {
      if (!box.current?.contains(e.target) && !trigger.current?.contains(e.target)) close();
    };
    document.addEventListener('mousedown', outside);
    // The menu stands at a fixed place, so it must not stay behind when the table moves.
    window.addEventListener('scroll', close, true);
    window.addEventListener('resize', close);
    return () => {
      document.removeEventListener('mousedown', outside);
      window.removeEventListener('scroll', close, true);
      window.removeEventListener('resize', close);
    };
  }, [place]);

  const onKeyDown = (e) => {
    if (e.key === 'Escape' || e.key === 'Tab') {
      if (e.key === 'Escape') e.preventDefault();
      setPlace(null);
      trigger.current?.focus();
      return;
    }
    const step = { ArrowDown: 1, ArrowUp: -1 }[e.key];
    if (!step) return;
    e.preventDefault();
    const options = [...box.current.querySelectorAll('[role="menuitem"]:not(:disabled)')];
    options[(options.indexOf(document.activeElement) + step + options.length) % options.length]?.focus();
  };

  const toggle = () => {
    if (place) { setPlace(null); return; }
    const at = trigger.current.getBoundingClientRect();
    const height = items.length * 40 + 16;
    setPlace({
      right: Math.max(8, document.documentElement.clientWidth - at.right),
      top: at.bottom + height > window.innerHeight ? Math.max(8, at.top - height) : at.bottom + 4,
    });
  };

  return (
    <>
      <button type="button" ref={trigger} className="aie-btn-ghost aie-menu-trigger" aria-label={label}
        aria-haspopup="menu" aria-expanded={Boolean(place)} onClick={toggle}>
        <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <circle cx="12" cy="5" r="2" /><circle cx="12" cy="12" r="2" /><circle cx="12" cy="19" r="2" />
        </svg>
      </button>
      {place && (
        <div className="aie-menu" role="menu" aria-label={label} ref={box} style={place} onKeyDown={onKeyDown}>
          {items.map((item) => (
            <button key={item.label} type="button" role="menuitem" disabled={item.disabled}
              onClick={() => { setPlace(null); item.onSelect(); }}>
              {item.label}
            </button>
          ))}
        </div>
      )}
    </>
  );
}

function JobDialog({ title, busy, ready = true, error, confirmLabel, closeLabel = 'Cancel', onConfirm, onClose, children }) {
  const cancel = useRef(null);
  useEffect(() => {
    const before = document.activeElement;
    cancel.current?.focus();
    return () => before?.focus?.();
  }, []);
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape' && !busy) onClose(); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [busy, onClose]);
  return (
    <div className="aie-modal-backdrop" onClick={() => !busy && onClose()} role="dialog" aria-modal="true" aria-label={title}>
      <div className="aie-modal" onClick={(e) => e.stopPropagation()}>
        <div className="aie-modal-head"><strong>{title}</strong></div>
        <div className="aie-modal-body">
          {children}
          <Notice error>{error}</Notice>
        </div>
        <div className="aie-modal-foot">
          <button type="button" ref={cancel} className="aie-btn-outline" disabled={busy} onClick={onClose}>{closeLabel}</button>
          <button type="button" className="aie-send-btn" disabled={busy || !ready} onClick={onConfirm}>{busy ? 'Please wait…' : confirmLabel}</button>
        </div>
      </div>
    </div>
  );
}

function ReportsTab({ refreshSignal, onJobCountChange }) {
  const [jobs, setJobs] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [selectedJobId, setSelectedJobId] = useState(null);
  const [jobDetail, setJobDetail] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [reportFilter, setReportFilter] = useState('');
  const [retryingId, setRetryingId] = useState(null);
  const [controlling, setControlling] = useState(false);
  const [reloadTick, setReloadTick] = useState(0);
  // The open dialog: { kind: 'rerun' | 'export', job, student? } or { kind: 'cancel', jobs }
  const [dialog, setDialog] = useState(null);
  const [dialogBusy, setDialogBusy] = useState(false);
  const sending = useRef(false); // two quick clicks arrive before the state changes
  const [dialogError, setDialogError] = useState('');
  const evaluators = useEvaluators();
  const [chosenRerun, setRerunWith] = useState('');
  const [timesOf, setTimesOf] = useState(null); // the job whose time report is open
  const [progressOf, setProgressOf] = useState(null); // the ID of the V3 job whose stages are open
  const [comparing, setComparing] = useState(false);

  useEffect(() => pollJobs({
    load: (signal) => academicData(EVAL_API, { signal, cache: 'no-store' }),
    isRunning: (job) => isActiveJob(job) || job.notification === 'PENDING',
    onData: (list) => {
      setJobs(list);
      onJobCountChange?.(list.length);
      setError('');
      setLoading(false);
    },
    onError: (e) => {
      setError(`${e.message || 'Unable to load evaluation jobs.'} Trying again shortly.`);
      setLoading(false);
    },
  }), [refreshSignal, reloadTick, onJobCountChange]);

  // The large report is loaded when a job is opened, and again once that job finishes.
  const selectedStatus = jobs.find((j) => j.id === selectedJobId)?.status;

  useEffect(() => {
    if (!selectedJobId) {
      setJobDetail(null);
      return undefined;
    }
    const controller = new AbortController();
    setDetailLoading(true);
    academicData(`${EVAL_API}/${encodeURIComponent(selectedJobId)}`, { signal: controller.signal, cache: 'no-store' })
      .then((res) => { if (!controller.signal.aborted) setJobDetail(res); })
      .catch((e) => { if (!controller.signal.aborted) setError(e.message); })
      .finally(() => { if (!controller.signal.aborted) setDetailLoading(false); });
    return () => controller.abort();
  }, [selectedJobId, selectedStatus, reloadTick]);

  const handleRetry = async (jobId) => {
    setRetryingId(jobId);
    setError('');
    setNotice('');
    try {
      await sendAcademic(`${EVAL_API}/${encodeURIComponent(jobId)}/retry-failed`, {}, 'POST');
      setNotice('Retry queued for failed students only.');
      setReloadTick((v) => v + 1);
    } catch (e) {
      setError(e.message || 'Could not retry failed evaluations.');
    } finally {
      setRetryingId(null);
    }
  };

  /** Pause, continue or cancel. An evaluation that has finished in the meantime stays as it is. */
  const control = async (action, chosen) => {
    const { changed, unchanged } = await sendAcademic(`${EVAL_API}/control`, { action, ids: chosen.map((j) => j.id) }, 'POST');
    setNotice(`${DONE[action]}: ${evaluationCount(changed)}.${unchanged ? ` ${evaluationCount(unchanged)} had changed already and stayed the same.` : ''}${
      action === 'PAUSE' && changed ? ' The workstation stops within 15 seconds. Finished students are kept for one day.' : ''}`);
    setReloadTick((v) => v + 1);
  };

  const handleControl = async (action, chosen) => {
    if (sending.current) return;
    sending.current = true;
    setControlling(true);
    setError('');
    setNotice('');
    try {
      await control(action, chosen);
    } catch (e) {
      setError(e.message || 'That did not work. Try again.');
    } finally {
      sending.current = false;
      setControlling(false);
    }
  };

  const openDialog = (next) => {
    setDialogError('');
    setRerunWith('');
    setDialog(next);
  };

  const profiled = dialog?.job?.workMeta?.length > 0 && dialog.job.workMeta.every((w) => w.v2Profile);
  const rerunWith = evaluatorFor(chosenRerun, evaluators, profiled);

  const confirmDialog = async () => {
    if (sending.current) return;
    sending.current = true;
    const { kind, job, student } = dialog;
    setDialogBusy(true);
    setDialogError('');
    setNotice('');
    try {
      if (kind === 'export') {
        await downloadEvaluations({ jobId: job.id });
        setNotice('Evaluation ZIP downloaded.');
      } else if (kind === 'cancel') {
        await control('CANCEL', dialog.jobs);
      } else {
        const body = { evaluator: rerunWith, ...(student && { students: [{ workId: student.workId, studentId: student.studentId }] }) };
        const queued = await sendAcademic(`${EVAL_API}/${encodeURIComponent(job.id)}/force-rerun`, body, 'POST');
        setNotice(`Re-run with ${EVALUATORS[queued.evaluator]} queued for ${queued.studentCount} ${queued.studentCount === 1 ? 'student' : 'students'}. No email will be sent.${
          queued.leftOut ? ` ${queued.leftOut} left out because the submission no longer exists.` : ''}`);
        setReloadTick((v) => v + 1);
      }
      setDialog(null);
    } catch (e) {
      setDialogError(e.message || 'That did not work. Try again.');
    } finally {
      sending.current = false;
      setDialogBusy(false);
    }
  };

  const downloadReportJson = (row) => {
    const blob = new Blob([JSON.stringify(row.evaluation, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `${row.studentId}-week${row.workId}-evaluation.json`;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const matches = useMemo(() => {
    if (!jobDetail?.results) return [];
    const q = reportFilter.trim().toLowerCase();
    return q
      ? jobDetail.results.filter((r) => `${r.studentId} ${r.workId} ${r.status}`.toLowerCase().includes(q))
      : jobDetail.results;
  }, [jobDetail, reportFilter]);

  const running = jobs.filter(canPause);
  const paused = jobs.filter(isPaused);
  const open = [...running, ...paused];

  return (
    <div className="aie-reports-wrap">
      <div className="aie-section-bar">
        <div>
          <h2 className="aie-section-title">Evaluation Jobs</h2>
          <p className="aie-section-sub">Private drafts visible only to the requesting administrator.</p>
        </div>
        <div className="aie-job-controls">
          {running.length > 1 && <button type="button" className="aie-btn-pause" disabled={controlling} onClick={() => handleControl('PAUSE', running)}>Pause all ({running.length})</button>}
          {paused.length > 1 && <button type="button" className="aie-btn-continue" disabled={controlling} onClick={() => handleControl('CONTINUE', paused)}>Continue all ({paused.length})</button>}
          {open.length > 1 && <button type="button" className="aie-btn-stop" disabled={controlling} onClick={() => openDialog({ kind: 'cancel', jobs: open })}>Cancel all ({open.length})</button>}
          <button type="button" className="aie-btn-ghost" onClick={() => setComparing(true)}>Compare versions</button>
          <button type="button" className="aie-btn-ghost" onClick={() => setReloadTick((v) => v + 1)}>
            Refresh
          </button>
        </div>
      </div>

      <Notice error>{error}</Notice>
      <Notice>{notice}</Notice>

      {loading ? (
        <div className="aie-muted-state">Loading evaluation jobs…</div>
      ) : jobs.length === 0 ? (
        <div className="aie-empty-state">No evaluation jobs yet. Use the Evaluate tab to send student submissions.</div>
      ) : (
        <div className="aie-jobs">
          <table className="aie-table" aria-label="Evaluation jobs">
            <thead>
              <tr>
                <th>Subject / Lab</th>
                <th>Section</th>
                <th>Week</th>
                <th>Evaluator</th>
                <th>Students</th>
                <th>Reports</th>
                <th>Result</th>
                <th>Status</th>
                <th>Created</th>
                <th>Email</th>
                <th style={{ textAlign: 'right' }}>Actions</th>
              </tr>
            </thead>
            <tbody>
              {jobs.map((job) => {
                const meta = job.workMeta?.[0];
                const total = job.totalStudents || 0;
                const pct = total > 0 ? Math.min(100, Math.round(((job.reportCount || 0) / total) * 100)) : 0;
                const isSelected = selectedJobId === job.id;
                const tone = job.status === 'COMPLETED' ? 'good' : isActiveJob(job) ? 'info' : job.status === 'CANCELLED' ? 'neutral'
                  : ['PARTIAL', 'NEEDS_REVIEW', 'PAUSED'].includes(job.status) ? 'warn' : 'bad';
                return (
                  <tr key={job.id} className={isSelected ? 'aie-row-selected' : ''}>
                    <td data-label="Subject / Lab"><strong>{meta ? meta.courseName : job.workIds.map((id) => `#${id}`).join(', ')}</strong></td>
                    <td data-label="Section">{meta ? formatSectionLabel(meta.sectionName, meta.branch) : '—'}</td>
                    <td data-label="Week">
                      {meta ? `Week ${meta.weekNumber}` : '—'}
                      {job.runNo > 1 && <span className="aie-muted-sm"> · Run {job.runNo}</span>}
                    </td>
                    <td data-label="Evaluator">{job.evaluatorName}</td>
                    <td data-label="Students">{total || '—'}</td>
                    <td data-label="Reports">{job.reportCount}</td>
                    <td data-label="Result">
                      {isActiveJob(job) || job.status === 'PAUSED' ? (
                        <span className="aie-job-stage">{job.message || 'Waiting for worker'}</span>
                      ) : (
                        <div className="aie-progress-wrap">
                          <div className="aie-progress-bar">
                            <div className={`aie-progress-fill ${tone}`} style={{ width: `${pct}%` }} />
                          </div>
                          <span className="aie-progress-text">
                            {[[job.reportCount, 'generated'], [job.skipped, job.evaluator !== 'V1' ? 'need review' : 'skipped'], [job.failed, 'failed']]
                              .filter(([count]) => count > 0).map(([count, name]) => `${count} ${name}`).join(' · ') || 'No results'}
                          </span>
                        </div>
                      )}
                    </td>
                    <td data-label="Status"><Status tone={tone}>{job.status}</Status></td>
                    <td data-label="Created" className="aie-job-created">{istTime(new Date(job.createdAt))}
                      {job.startedAt && job.finishedAt && <span className="aie-muted-sm"> · took {duration((new Date(job.finishedAt) - new Date(job.startedAt)) / 1000)}</span>}</td>
                    <td data-label="Email"><span className="aie-muted-sm">{job.silent ? 'Off' : job.notification}</span></td>
                    <td data-label="Actions" className="aie-job-actions">
                      {job.canRetry && (
                        <button
                          type="button"
                          className="aie-btn-ghost"
                          disabled={retryingId === job.id}
                          onClick={() => handleRetry(job.id)}
                        >
                          {retryingId === job.id ? 'Retrying…' : 'Retry failed'}
                        </button>
                      )}
                      {job.evaluator === 'V3' && (
                        <button type="button" className="aie-btn-ghost" onClick={() => setProgressOf(job.id)}>Progress</button>
                      )}
                      {job.canControl ? (
                        <>
                          {isPaused(job)
                            ? <button type="button" className="aie-btn-continue" disabled={controlling} onClick={() => handleControl('CONTINUE', [job])}>Continue</button>
                            : <button type="button" className="aie-btn-pause" disabled={controlling} onClick={() => handleControl('PAUSE', [job])}>Pause</button>}
                          <button type="button" className="aie-btn-stop" disabled={controlling} onClick={() => openDialog({ kind: 'cancel', jobs: [job] })}>Cancel</button>
                        </>
                      ) : isActiveJob(job) && !(job.evaluator === 'V3' && job.reportCount > 0) ? (
                        <span className="aie-muted-sm">Processing…</span>
                      ) : (
                        <button
                          type="button"
                          className="aie-btn-outline"
                          onClick={() => setSelectedJobId(isSelected ? null : job.id)}
                        >
                          {isSelected ? 'Close' : 'View Results'}
                        </button>
                      )}
                      <JobMenu
                        label={`More actions for ${meta ? `${meta.courseName}, week ${meta.weekNumber}` : 'this job'}`}
                        items={[
                          { label: 'Force re-run', disabled: !job.canRerun, onSelect: () => openDialog({ kind: 'rerun', job }) },
                          { label: 'Time report', onSelect: () => setTimesOf(job) },
                          { label: 'Export evaluation ZIP', disabled: !job.canRerun, onSelect: () => openDialog({ kind: 'export', job }) },
                        ]}
                      />
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      {timesOf && <TimeReport job={timesOf} onClose={() => setTimesOf(null)} />}
      {progressOf && jobs.some((j) => j.id === progressOf) && (
        <V3Progress job={jobs.find((j) => j.id === progressOf)} onClose={() => setProgressOf(null)} onChanged={() => setReloadTick((v) => v + 1)} />
      )}
      {comparing && <VersionComparison onClose={() => setComparing(false)} />}

      {selectedJobId && (
        <div className="aie-results-drawer">
          <div className="aie-section-bar">
            <div>
              <h3 className="aie-section-title" style={{ fontSize: '1rem' }}>Student Reports</h3>
              {jobDetail && (
                <p className="aie-section-sub">
                  Evaluator {jobDetail.evaluatorName} · {jobDetail.reportCount} generated · {jobDetail.skipped} {jobDetail.evaluator !== 'V1' ? 'need review' : 'skipped'} · {jobDetail.failed} failed · Email: {jobDetail.silent ? 'Off' : jobDetail.notification}
                </p>
              )}
            </div>
            <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'center' }}>
              <input
                type="search"
                className="aie-search-input"
                placeholder="Search student ID…"
                value={reportFilter}
                onChange={(e) => setReportFilter(e.target.value)}
              />
              {jobDetail && <button type="button" className="aie-btn-ghost" onClick={() => setTimesOf(jobDetail)}>Time report</button>}
              <button type="button" className="aie-btn-ghost" onClick={() => setSelectedJobId(null)}>Close</button>
            </div>
          </div>

          {detailLoading ? (
            <div className="aie-muted-state">Loading reports…</div>
          ) : matches.length === 0 ? (
            <div className="aie-empty-state">No reports available for this job.</div>
          ) : (
            <div className="aie-report-list">
              {matches.map((row) => (
                <details key={`${row.workId}-${row.studentId}`} className="aie-report-item">
                  <summary>
                    <div className="aie-report-summary-left">
                      <strong>{row.studentId}</strong>
                      <span className="aie-muted-sm">Week #{row.workId}{row.revision ? ` · Rev ${row.revision}` : ''} · Evaluator {jobDetail.evaluatorName}</span>
                    </div>
                    <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'center' }}>
                      {row.handinId && jobDetail.canRerun && (
                        <button
                          type="button"
                          className="aie-btn-ghost"
                          onClick={(e) => {
                            e.preventDefault();
                            e.stopPropagation();
                            openDialog({ kind: 'rerun', job: jobDetail, student: row });
                          }}
                        >
                          Re-run
                        </button>
                      )}
                      <ReportPages
                        pages={jobDetail.reportPages?.[`${row.workId}/${row.studentId}`]}
                        pathOf={(view) => `${EVAL_API}/${encodeURIComponent(jobDetail.id)}/report?${new URLSearchParams({ workId: row.workId, studentId: row.studentId, view })}`}
                        about={`${row.studentId} · Evaluator ${jobDetail.evaluatorName}`}
                      />
                      {row.evaluation && (
                        <button
                          type="button"
                          className="aie-btn-ghost"
                          onClick={(e) => {
                            e.preventDefault();
                            e.stopPropagation();
                            downloadReportJson(row);
                          }}
                        >
                          Download JSON
                        </button>
                      )}
                      <Status tone={row.status === 'DRAFT' ? 'good' : row.status === 'FAILED' ? 'bad' : row.status === 'NEEDS_REVIEW' ? 'warn' : 'neutral'}>
                        {row.status.replace('_', ' ')}
                      </Status>
                    </div>
                  </summary>
                  <div className="aie-report-body">
                    {row.message && <p className="aie-muted-sm" style={{ marginTop: 0 }}>{row.message}</p>}
                    {row.evaluation && <Draft data={row.evaluation} />}
                  </div>
                </details>
              ))}
            </div>
          )}
        </div>
      )}

      {dialog?.kind === 'rerun' && (
        <JobDialog title="Force re-run?" busy={dialogBusy} ready={Boolean(rerunWith)} error={dialogError} onConfirm={confirmDialog} onClose={() => setDialog(null)}
          confirmLabel={dialog.student ? 'Re-run 1 student' : 'Re-run all students'}>
          <p style={{ marginTop: 0 }}>
            {dialog.student
              ? <><strong>{dialog.student.studentId}</strong> will be evaluated again.</>
              : <>All <strong>{dialog.job.totalStudents}</strong> students in this job will be evaluated again, including those who already have a report.</>}
          </p>
          <EvaluatorSelect evaluators={evaluators} value={rerunWith} onChange={setRerunWith} disabled={dialogBusy} v2={profiled}
            v3Off={dialog.job.workMeta?.find((w) => w.v3Unavailable)?.v3Unavailable} />
          {rerunWith === 'V3' && <p className="aie-muted-sm">{V3_NOTICE}</p>}
          <ul className="aie-dialog-list">
            <li>Only the selected evaluator runs. If it cannot finish, the other one is not used instead.</li>
            <li>The result is saved as a new run. Earlier reports stay.</li>
            <li>No email is sent.</li>
            <li>The latest submission of each student is used.</li>
            <li>Marks that a teacher already approved do not change. The new draft waits for the teacher.</li>
          </ul>
        </JobDialog>
      )}
      {dialog?.kind === 'cancel' && (
        <JobDialog title={dialog.jobs.length === 1 ? 'Cancel this evaluation?' : `Cancel ${dialog.jobs.length} evaluations?`} busy={dialogBusy} error={dialogError}
          onConfirm={confirmDialog} onClose={() => setDialog(null)} closeLabel="Keep" confirmLabel={`Yes, cancel ${evaluationCount(dialog.jobs.length)}`}>
          <p style={{ marginTop: 0 }}>
            {dialog.jobs.length === 1 && dialog.jobs[0].workMeta?.[0] ? <><strong>{dialog.jobs[0].workMeta[0].courseName}, week {dialog.jobs[0].workMeta[0].weekNumber}</strong>: </> : null}
            <strong>{dialog.jobs.reduce((sum, j) => sum + (j.totalStudents || 0), 0)}</strong> students will get no report from {dialog.jobs.length === 1 ? 'this evaluation' : 'these evaluations'}.
          </p>
          <ul className="aie-dialog-list">
            <li>This cannot be undone. To stop only for a while, use Pause.</li>
            <li>Earlier reports and approved marks stay.</li>
            <li>The students are free again, so you can start a new evaluation at once.</li>
          </ul>
        </JobDialog>
      )}
      {dialog?.kind === 'export' && (
        <JobDialog title="Export evaluation ZIP" busy={dialogBusy} error={dialogError} onConfirm={confirmDialog} onClose={() => setDialog(null)}
          confirmLabel="Download ZIP">
          <p style={{ marginTop: 0 }}>For each student: the evaluation, the OCR text, the report pages (HTML) and all files that the student handed in (PDF, code and others). The lab manual PDF of the week is included.</p>
          <p className="aie-muted-sm" style={{ marginBottom: 0 }}>Older evaluations have no stored OCR text or report page. Re-run them to add these.</p>
        </JobDialog>
      )}
    </div>
  );
}

export default function AiEvaluationsWorkspace({ initialWorkId = null }) {
  const defaultTerm = useMemo(() => currentTerm(), []);
  const [activeTab, setActiveTab] = useState('evaluate');
  const [showExport, setShowExport] = useState(false);

  const [sessionYear, setSessionYear] = useState(String(defaultTerm.year));
  const [semester, setSemester] = useState(String(defaultTerm.semester));
  const [showTermPicker, setShowTermPicker] = useState(false);

  const [allLabs, setAllLabs] = useState([]);
  const [allWeeks, setAllWeeks] = useState([]);
  const [metaLoaded, setMetaLoaded] = useState(false);

  const [selectedSubject, setSelectedSubject] = useState('');
  const [selectedLabId, setSelectedLabId] = useState('');
  const [selectedWorkId, setSelectedWorkId] = useState(initialWorkId ? String(initialWorkId) : '');

  const [allRows, setAllRows] = useState([]);
  const [evalStatuses, setEvalStatuses] = useState({});
  const [weekMeta, setWeekMeta] = useState(null);
  const [loadingRows, setLoadingRows] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  const [searchQuery, setSearchQuery] = useState('');
  const [showAllStudents, setShowAllStudents] = useState(false);
  const [page, setPage] = useState(0);
  const [expandedStudentId, setExpandedStudentId] = useState(null);
  const [selectedIds, setSelectedIds] = useState(() => new Set());
  const [previewFile, setPreviewFile] = useState(null);

  const evaluators = useEvaluators();
  const [chosenEvaluator, setEvaluator] = useState(''); // empty: the default of the portal
  const [profileOverride, setProfileOverride] = useState('');
  const [experimentIdsText, setExperimentIdsText] = useState('');
  const [manualText, setManualText] = useState('');
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [jobsRefresh, setJobsRefresh] = useState(0);
  const [jobCount, setJobCount] = useState(0);
  const [statusTick, setStatusTick] = useState(0);
  const autoSelectedWorkRef = useRef(null);
  const openedWorkRef = useRef(null);
  const loadedWorkRef = useRef(null);

  // Load authorized labs/weeks for current session & semester (single lightweight query)
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${ACADEMIC_API}/submissions/filters`, { signal: controller.signal })
      .then((res) => {
        if (controller.signal.aborted) return;
        const labs = res?.labs || [];
        const weeks = res?.weeks || [];
        setAllLabs(labs);
        setAllWeeks(weeks);
        setMetaLoaded(true);

        // The week from the link is opened once; after that the person's own choices count.
        if (initialWorkId && openedWorkRef.current !== initialWorkId) {
          openedWorkRef.current = initialWorkId;
          const hitWeek = weeks.find((w) => String(w.workId) === String(initialWorkId));
          const hitLab = hitWeek && labs.find((l) => String(l.labId) === String(hitWeek.labId));
          if (hitLab) {
            setSelectedSubject(hitLab.labName);
            setSelectedLabId(String(hitLab.labId));
            setSelectedWorkId(String(hitWeek.workId));
          }
        }
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message || 'Unable to load subjects and labs.');
      });
    return () => controller.abort();
  }, [sessionYear, semester, initialWorkId]);

  const subjectOptions = useMemo(() => {
    const filtered = allLabs.filter((l) => (
      (!sessionYear || String(l.sessionYear) === sessionYear)
      && (!semester || String(l.semester) === semester)
    ));
    return Array.from(new Set(filtered.map((l) => l.labName))).sort((a, b) => a.localeCompare(b));
  }, [allLabs, sessionYear, semester]);

  const sectionOptions = useMemo(() => {
    if (!selectedSubject) return [];
    return allLabs
      .filter((l) => (
        l.labName === selectedSubject
        && (!sessionYear || String(l.sessionYear) === sessionYear)
        && (!semester || String(l.semester) === semester)
      ))
      .sort((a, b) => `${a.engineeringYear}-${a.section}`.localeCompare(`${b.engineeringYear}-${b.section}`));
  }, [allLabs, selectedSubject, sessionYear, semester]);

  const weekOptions = useMemo(() => {
    if (!selectedLabId) return [];
    return allWeeks
      .filter((w) => String(w.labId) === String(selectedLabId))
      .sort((a, b) => Number(a.weekNumber) - Number(b.weekNumber));
  }, [allWeeks, selectedLabId]);

  const selectedLabObj = useMemo(
    () => sectionOptions.find((l) => String(l.labId) === String(selectedLabId)) || null,
    [sectionOptions, selectedLabId],
  );
  const selectedWeekObj = useMemo(
    () => weekOptions.find((w) => String(w.workId) === String(selectedWorkId)) || null,
    [weekOptions, selectedWorkId],
  );

  // Fetch all student submissions + evaluation statuses for selected week
  useEffect(() => {
    if (!selectedWorkId) {
      setAllRows([]);
      setEvalStatuses({});
      setWeekMeta(null);
      return undefined;
    }
    const controller = new AbortController();
    setLoadingRows(true);
    setError('');

    Promise.all([
      academicData(`${ACADEMIC_API}/submissions/students?workId=${encodeURIComponent(selectedWorkId)}&page=0&size=100`, { signal: controller.signal }),
      academicData(`${EVAL_API}/student-statuses?workId=${encodeURIComponent(selectedWorkId)}`, { signal: controller.signal, cache: 'no-store' }),
    ])
      .then(async ([subRes, statRes]) => {
        if (controller.signal.aborted) return;
        let rows = subRes?.rows || [];
        const totalPages = subRes?.totalPages || 1;
        // Fetch remaining pages only if class exceeds 100 students
        if (totalPages > 1) {
          const extras = await Promise.all(
            Array.from({ length: totalPages - 1 }, (_, i) =>
              academicData(`${ACADEMIC_API}/submissions/students?workId=${encodeURIComponent(selectedWorkId)}&page=${i + 1}&size=100`, { signal: controller.signal })),
          );
          if (controller.signal.aborted) return;
          extras.forEach((p) => { rows = rows.concat(p?.rows || []); });
        }

        const statuses = statRes?.statuses || {};
        setAllRows(rows);
        setEvalStatuses(statuses);
        loadedWorkRef.current = selectedWorkId;
        setWeekMeta(statRes?.weekMeta || null);

        // Auto-select complete, unevaluated, non-active students on first load of this week
        if (autoSelectedWorkRef.current !== selectedWorkId) {
          autoSelectedWorkRef.current = selectedWorkId;
          const auto = new Set();
          rows.forEach((r) => {
            const st = statuses[r.studentId]?.status;
            const hasPdf = (r.files || []).some(isPdfFile);
            const hasCode = (r.files || []).some((f) => !isPdfFile(f));
            // A newer hand-in than the evaluated one counts as not evaluated yet.
            const outdated = st === 'EVALUATED' && statuses[r.studentId].revision !== r.revision;
            if (r.handinId && hasPdf && hasCode && (!st || outdated)) {
              auto.add(r.studentId);
            }
          });
          setSelectedIds(auto);
        }
      })
      .catch((e) => {
        if (controller.signal.aborted) return;
        setError(e.message || 'Failed to load student submissions.');
        // Students of another week must not stand under this one. A failed refresh keeps the list.
        if (loadedWorkRef.current !== selectedWorkId) {
          loadedWorkRef.current = null;
          setAllRows([]);
          setEvalStatuses({});
          setSelectedIds(new Set());
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoadingRows(false);
      });

    return () => controller.abort();
  }, [selectedWorkId, statusTick]);

  // Clear downstream state when academic filters change
  const handleSubjectChange = (val) => {
    setSelectedSubject(val);
    setSelectedLabId('');
    setSelectedWorkId('');
    setSelectedIds(new Set());
    setExpandedStudentId(null);
    setPage(0);
    setSearchQuery('');
    setNotice('');
    autoSelectedWorkRef.current = null;
    setEvaluator('');
    setProfileOverride('');
    setExperimentIdsText('');
    setManualText('');
  };

  const handleSectionChange = (val) => {
    setSelectedLabId(val);
    setSelectedWorkId('');
    setSelectedIds(new Set());
    setExpandedStudentId(null);
    setPage(0);
    setSearchQuery('');
    setNotice('');
    autoSelectedWorkRef.current = null;
  };

  const handleWeekChange = (val) => {
    setSelectedWorkId(val);
    setSelectedIds(new Set());
    setExpandedStudentId(null);
    setPage(0);
    setSearchQuery('');
    setNotice('');
    autoSelectedWorkRef.current = null;
    setExperimentIdsText('');
    setManualText('');
  };

  // Enrich rows with code/PDF split & evaluation status
  const enrichedRows = useMemo(() => allRows.map((r) => {
    const files = r.files || [];
    const pdfFiles = files.filter(isPdfFile);
    const codeFiles = files.filter((f) => !isPdfFile(f));
    const submitted = Boolean(r.handinId);
    const complete = submitted && pdfFiles.length > 0 && codeFiles.length > 0;
    const evalInfo = evalStatuses[r.studentId];
    let evalLabel = 'Not Evaluated';
    let evalTone = 'neutral';
    let locked = false;
    let eligible = complete;
    if (!submitted) {
      evalLabel = 'Missing';
      evalTone = 'neutral';
      eligible = false;
    } else if (!complete) {
      evalLabel = 'Incomplete';
      evalTone = 'warn';
      eligible = false;
    } else if (evalInfo?.status === 'QUEUED') {
      evalLabel = 'Queued';
      evalTone = 'info';
      locked = true;
      eligible = false;
    } else if (evalInfo?.status === 'RUNNING') {
      evalLabel = 'Running';
      evalTone = 'info';
      locked = true;
      eligible = false;
    } else if (evalInfo?.status === 'PAUSED') {
      evalLabel = 'Paused';
      evalTone = 'warn';
      locked = true;
      eligible = false;
    } else if (evalInfo?.status === 'EVALUATED') {
      evalLabel = 'Evaluated';
      evalTone = 'good';
    } else if (evalInfo?.status === 'FAILED') {
      evalLabel = 'Failed';
      evalTone = 'bad';
    } else if (evalInfo?.status === 'NEEDS_REVIEW') {
      evalLabel = 'Needs review';
      evalTone = 'warn';
    }
    return { ...r, pdfFiles, codeFiles, submitted, complete, evalInfo, evalLabel, evalTone, locked, eligible };
  }), [allRows, evalStatuses]);

  const stats = useMemo(() => {
    const total = enrichedRows.length;
    const submitted = enrichedRows.filter((r) => r.submitted).length;
    const evaluated = enrichedRows.filter((r) => r.evalLabel === 'Evaluated').length;
    const pending = enrichedRows.filter((r) => r.complete && !r.evalInfo).length;
    return { total, submitted, evaluated, pending };
  }, [enrichedRows]);

  const visibleRows = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return enrichedRows.filter((r) => {
      if (!showAllStudents && !r.submitted) return false;
      if (q && !`${r.studentId} ${r.studentName}`.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [enrichedRows, showAllStudents, searchQuery]);

  const pagedRows = useMemo(
    () => visibleRows.slice(page * PAGE_SIZE, page * PAGE_SIZE + PAGE_SIZE),
    [visibleRows, page],
  );
  const totalPages = Math.max(1, Math.ceil(visibleRows.length / PAGE_SIZE));

  const selectableRows = useMemo(() => visibleRows.filter((r) => r.complete && !r.locked), [visibleRows]);
  const selectedCount = selectedIds.size;
  const allSelectableChecked = selectableRows.length > 0 && selectableRows.every((r) => selectedIds.has(r.studentId));
  const someSelectableChecked = selectableRows.some((r) => selectedIds.has(r.studentId));

  const toggleOne = (studentId) => {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(studentId)) next.delete(studentId);
      else next.add(studentId);
      return next;
    });
  };

  const toggleSelectAll = () => {
    setSelectedIds((prev) => {
      if (allSelectableChecked) {
        const next = new Set(prev);
        selectableRows.forEach((r) => next.delete(r.studentId));
        return next;
      }
      const next = new Set(prev);
      selectableRows.forEach((r) => next.add(r.studentId));
      return next;
    });
  };

  const deselectAll = () => setSelectedIds(new Set());

  const autoMatchedProfile = useMemo(() => guessProfile(selectedSubject || weekMeta?.courseName || ''), [selectedSubject, weekMeta]);
  const activeProfile = profileOverride || autoMatchedProfile;
  const defaultExpId = selectedWeekObj ? `Week ${selectedWeekObj.weekNumber}` : 'Experiment 1';
  const effectiveExpIds = useMemo(() => {
    const parsed = experimentIdsText.split(',').map((s) => s.trim()).filter(Boolean);
    return parsed.length > 0 ? Array.from(new Set(parsed)) : [defaultExpId];
  }, [experimentIdsText, defaultExpId]);

  const evaluator = evaluatorFor(chosenEvaluator, evaluators, Boolean(weekMeta?.v2Profile));
  const v2 = evaluator !== 'V1'; // v0 and V3 mark like V2.2: the same profiles, and the manual PDF
  const chosenProfile = v2 ? weekMeta?.v2Profile : activeProfile && profileLabel(activeProfile);

  const canOpenConfirm = Boolean(selectedWorkId && selectedCount > 0 && evaluator && chosenProfile && !submitting);

  const handleConfirmSend = async () => {
    if (!canOpenConfirm) return;
    if (v2 && !weekMeta?.manualAvailable) {
      setError(`Evaluator ${EVALUATORS[evaluator]} needs the lab manual PDF of this week. Attach it or choose V1.`);
      return;
    }
    if (weekMeta && !weekMeta.manualAvailable && !manualText.trim()) {
      setError('No lab manual PDF is attached for this week. Paste manual text in the field below before sending.');
      return;
    }
    setSubmitting(true);
    setError('');
    setNotice('');
    try {
      const wid = Number(selectedWorkId);
      const selectedStudents = Array.from(selectedIds).map((sid) => ({ workId: wid, studentId: sid }));
      await sendAcademic(EVAL_API, {
        filters: { workIds: [wid] },
        selectedWorkIds: [wid],
        selectedStudents,
        evaluator,
        assignments: [{
          workId: wid,
          profile: activeProfile || null,
          manual: v2 ? '' : manualText.trim(),
          experimentIds: effectiveExpIds,
        }],
      });
      setConfirmOpen(false);
      setSelectedIds(new Set());
      setJobsRefresh((v) => v + 1);
      setStatusTick((v) => v + 1);
      setNotice(`Queued ${selectedStudents.length} ${selectedStudents.length === 1 ? 'student' : 'students'} for AI evaluation with ${EVALUATORS[evaluator]}. ${v2 ? 'No email will be sent.' : 'Only your admin email will be notified when ready.'}`);
    } catch (e) {
      setError(e.message || 'Could not queue evaluation job.');
    } finally {
      setSubmitting(false);
    }
  };

  if (showExport) {
    return (
      <div className="aie-shell">
        <div className="aie-header">
          <div>
            <h1 className="aie-title">Export ZIP</h1>
            <p className="aie-subtitle">Download filtered submission archives for offline review.</p>
          </div>
          <button type="button" className="aie-btn-outline" onClick={() => setShowExport(false)}>
            ← Back to AI Evaluations
          </button>
        </div>
        <AiExportPanel initialWorkId={selectedWorkId || null} />
      </div>
    );
  }

  return (
    <div className="aie-shell">
      {/* Header */}
      <header className="aie-header">
        <div>
          <h1 className="aie-title">AI Evaluations</h1>
          <p className="aie-subtitle">Manage and evaluate student lab submissions.</p>
        </div>
        <button type="button" className="aie-btn-outline aie-export-btn" onClick={() => setShowExport(true)}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
            <polyline points="7 10 12 15 17 10" />
            <line x1="12" y1="15" x2="12" y2="3" />
          </svg>
          Export ZIP
        </button>
      </header>

      {/* Underline Tabs */}
      <nav className="aie-tabs" role="tablist" aria-label="AI Evaluation views">
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'evaluate'}
          className={`aie-tab${activeTab === 'evaluate' ? ' active' : ''}`}
          onClick={() => setActiveTab('evaluate')}
        >
          Evaluate
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={activeTab === 'reports'}
          className={`aie-tab${activeTab === 'reports' ? ' active' : ''}`}
          onClick={() => setActiveTab('reports')}
        >
          Evaluation Reports{jobCount > 0 ? ` (${jobCount})` : ''}
        </button>
      </nav>

      {activeTab === 'reports' ? (
        <ReportsTab refreshSignal={jobsRefresh} onJobCountChange={setJobCount} />
      ) : (
        <div className="aie-evaluate-body">
          {/* 1. Dependent Filter Row */}
          <div className="aie-filter-row">
            <label className="aie-filter-field">
              <span>Subject / Lab</span>
              <select className="aie-select" value={selectedSubject} onChange={(e) => handleSubjectChange(e.target.value)}>
                <option value="">{metaLoaded ? 'Select subject / lab' : 'Loading…'}</option>
                {subjectOptions.map((name) => <option key={name} value={name}>{name}</option>)}
              </select>
            </label>

            <label className="aie-filter-field">
              <span>Section</span>
              <select
                className="aie-select"
                value={selectedLabId}
                disabled={!selectedSubject}
                onChange={(e) => handleSectionChange(e.target.value)}
              >
                <option value="">{selectedSubject ? 'Select section' : 'Choose subject first'}</option>
                {sectionOptions.map((l) => (
                  <option key={l.labId} value={l.labId}>
                    {formatSectionLabel(l.section, l.branch)} ({l.engineeringYear})
                  </option>
                ))}
              </select>
            </label>

            <label className="aie-filter-field">
              <span>Week</span>
              <select
                className="aie-select"
                value={selectedWorkId}
                disabled={!selectedLabId}
                onChange={(e) => handleWeekChange(e.target.value)}
              >
                <option value="">{selectedLabId ? 'Select week' : 'Choose section first'}</option>
                {weekOptions.map((w) => (
                  <option key={w.workId} value={w.workId}>
                    Week {w.weekNumber}{w.title ? ` — ${w.title}` : ''}
                  </option>
                ))}
              </select>
            </label>

            <div className="aie-term-wrap">
              <button
                type="button"
                className="aie-term-pill"
                onClick={() => setShowTermPicker((v) => !v)}
                title="Change academic session or semester"
              >
                {sessionLabel(Number(sessionYear))} · Sem {semester} ▾
              </button>
              {showTermPicker && (
                <div className="aie-term-popover">
                  <label className="aie-filter-field">
                    <span>Session</span>
                    <select
                      className="aie-select"
                      value={sessionYear}
                      onChange={(e) => {
                        setSessionYear(e.target.value);
                        handleSubjectChange('');
                      }}
                    >
                      {[defaultTerm.year + 1, defaultTerm.year, defaultTerm.year - 1, defaultTerm.year - 2].map((y) => (
                        <option key={y} value={y}>{sessionLabel(y)}</option>
                      ))}
                    </select>
                  </label>
                  <label className="aie-filter-field">
                    <span>Semester</span>
                    <select
                      className="aie-select"
                      value={semester}
                      onChange={(e) => {
                        setSemester(e.target.value);
                        handleSubjectChange('');
                      }}
                    >
                      <option value="1">Sem 1</option>
                      <option value="2">Sem 2</option>
                    </select>
                  </label>
                </div>
              )}
            </div>
          </div>

          <Notice error>{error}</Notice>
          {notice && (
            <div className="aie-notice-ok" role="status">
              <span>{notice}</span>
              <button type="button" className="aie-link-btn" onClick={() => setActiveTab('reports')}>
                View Reports →
              </button>
            </div>
          )}

          {/* 2. Student Submissions Section */}
          <div className="aie-divider" />

          <div className="aie-section-bar">
            <div>
              <h2 className="aie-section-title">Student Submissions</h2>
              {selectedWorkId ? (
                <p className="aie-section-sub">
                  {stats.total} students · {stats.submitted} submitted · {stats.pending} pending evaluation · {stats.evaluated} evaluated
                </p>
              ) : (
                <p className="aie-section-sub">Choose a subject, section, and week above to load submissions.</p>
              )}
            </div>

            {selectedWorkId && (
              <div className="aie-table-controls">
                <label className="aie-toggle-missing">
                  <input
                    type="checkbox"
                    checked={showAllStudents}
                    onChange={(e) => {
                      setShowAllStudents(e.target.checked);
                      setPage(0);
                    }}
                  />
                  Show missing
                </label>
                <input
                  type="search"
                  className="aie-search-input"
                  placeholder="Search students"
                  value={searchQuery}
                  onChange={(e) => {
                    setSearchQuery(e.target.value);
                    setPage(0);
                  }}
                />
              </div>
            )}
          </div>

          {!selectedWorkId ? (
            <div className="aie-empty-state">Select a Subject / Lab, Section, and Week to view submitted students.</div>
          ) : loadingRows ? (
            <div className="aie-muted-state">Loading student submissions…</div>
          ) : visibleRows.length === 0 ? (
            <div className="aie-empty-state">
              {stats.total === 0
                ? 'No students enrolled in this week.'
                : searchQuery
                  ? 'No students match your search.'
                  : 'No submitted work for this week yet.'}
            </div>
          ) : (
            <>
              <div className="aie-table-scroll">
                <table className="aie-table">
                  <thead>
                    <tr>
                      <th className="aie-col-check">
                        <CircleCheck
                          checked={allSelectableChecked}
                          indeterminate={!allSelectableChecked && someSelectableChecked}
                          disabled={selectableRows.length === 0}
                          onChange={toggleSelectAll}
                          label="Select all eligible students"
                        />
                      </th>
                      <th>Student</th>
                      <th>Code</th>
                      <th>Report</th>
                      <th>Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    {pagedRows.map((row) => {
                      const isChecked = selectedIds.has(row.studentId);
                      const isExpanded = expandedStudentId === row.studentId;
                      const primaryPdf = row.pdfFiles[0];
                      return (
                        <React.Fragment key={row.studentId}>
                          <tr
                            className={`aie-student-row${isChecked ? ' checked' : ''}${row.locked ? ' locked' : ''}`}
                            onClick={() => {
                              if (row.complete && !row.locked) toggleOne(row.studentId);
                            }}
                          >
                            <td className="aie-col-check">
                              <CircleCheck
                                checked={isChecked}
                                disabled={!row.complete || row.locked}
                                onChange={() => toggleOne(row.studentId)}
                                label={`Select ${row.studentId}`}
                              />
                            </td>
                            <td>
                              <div className="aie-student-cell">
                                <strong>{row.studentId}</strong>
                                <span>{row.studentName}{row.late ? ' · Late' : ''}</span>
                              </div>
                            </td>
                            <td>
                              {row.codeFiles.length > 0 ? (
                                <button
                                  type="button"
                                  className="aie-files-link"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    setExpandedStudentId(isExpanded ? null : row.studentId);
                                  }}
                                >
                                  {row.codeFiles.length} {row.codeFiles.length === 1 ? 'file' : 'files'} {isExpanded ? '▴' : '▾'}
                                </button>
                              ) : (
                                <span className="aie-muted-sm">—</span>
                              )}
                            </td>
                            <td>
                              {primaryPdf ? (
                                <button
                                  type="button"
                                  className="aie-pdf-btn"
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    setPreviewFile({ id: primaryPdf.id, files: row.pdfFiles, studentId: row.studentId });
                                  }}
                                >
                                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                                    <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                                    <polyline points="14 2 14 8 20 8" />
                                  </svg>
                                  {row.pdfFiles.length > 1 ? `PDF (${row.pdfFiles.length})` : 'PDF'}
                                </button>
                              ) : (
                                <span className="aie-muted-sm">—</span>
                              )}
                            </td>
                            <td>
                              <span className={`aie-status-text ${row.evalTone}`}>
                                {row.evalLabel}{row.evalInfo?.evaluator ? ` · ${row.evalInfo.evaluator}` : ''}
                                {row.evalInfo?.marks?.length ? ` (${row.evalInfo.marks.map((mark) => mark ?? '—').join(', ')})` : ''}
                              </span>
                              {row.evalInfo?.status === 'NEEDS_REVIEW' && <div className="aie-muted-sm">{row.evalInfo.message}</div>}
                              {row.evalInfo?.decision && (
                                <div className="aie-muted-sm" title={row.evalInfo.note || undefined}>
                                  {{ APPROVED: 'Approved by teacher', REJECTED: 'Rejected by teacher', REEVALUATE: 'Reevaluation requested' }[row.evalInfo.decision]}
                                  {row.evalInfo.note && `: ${row.evalInfo.note}`}
                                </div>
                              )}
                            </td>
                          </tr>
                          {isExpanded && (
                            <tr className="aie-expand-row">
                              <td colSpan={5}>
                                <div className="aie-expand-files" onClick={(e) => e.stopPropagation()}>
                                  <SubmittedFiles files={[...row.codeFiles, ...row.pdfFiles]} details={row.studentId} />
                                </div>
                              </td>
                            </tr>
                          )}
                        </React.Fragment>
                      );
                    })}
                  </tbody>
                </table>
              </div>

              <div className="aie-table-footer">
                <span className="aie-section-sub">
                  {selectedCount} of {visibleRows.length} {visibleRows.length === 1 ? 'student' : 'students'} selected
                </span>
                <div style={{ display: 'flex', gap: '1rem', alignItems: 'center' }}>
                  {selectedCount > 0 ? (
                    <button type="button" className="aie-link-btn muted" onClick={deselectAll}>
                      Deselect all
                    </button>
                  ) : (
                    selectableRows.length > 0 && (
                      <button type="button" className="aie-link-btn muted" onClick={toggleSelectAll}>
                        Select all
                      </button>
                    )
                  )}
                </div>
              </div>

              {totalPages > 1 && (
                <div style={{ marginTop: '0.75rem' }}>
                  <Pagination
                    currentPage={page + 1}
                    totalItems={visibleRows.length}
                    itemsPerPage={PAGE_SIZE}
                    onPageChange={(next) => setPage(next - 1)}
                  />
                </div>
              )}
            </>
          )}

          {/* 3. Sticky Bottom Action Bar */}
          {selectedWorkId && (
            <div className="aie-sticky-bar">
              <div className="aie-sticky-left">
                <span className="aie-profile-kicker">Evaluation profile</span>
                <strong className="aie-profile-name">
                  {chosenProfile || (evaluator ? 'Choose a profile in Advanced settings' : weekMeta && evaluators.list.length ? 'Choose an evaluator' : '…')}
                </strong>
                <div className="aie-profile-sub">
                  <span>{!evaluator ? weekMeta && evaluators.standard && `${EVALUATORS[evaluators.standard]} has no profile for this subject` : v2 ? 'Set for this subject' : profileOverride ? 'Custom override' : autoMatchedProfile ? 'Automatically matched' : 'No auto-match'}</span>
                  <button
                    type="button"
                    className="aie-adv-toggle"
                    onClick={() => setShowAdvanced((v) => !v)}
                  >
                    {showAdvanced ? '▾ Hide advanced' : '▸ Advanced settings'}
                  </button>
                </div>
              </div>

              <EvaluatorSelect evaluators={evaluators} value={evaluator} onChange={setEvaluator} disabled={submitting} v2={Boolean(weekMeta?.v2Profile)} v3Off={weekMeta?.v3Unavailable} />
              <button
                type="button"
                className="aie-send-btn"
                disabled={!canOpenConfirm}
                onClick={() => {
                  setError('');
                  setConfirmOpen(true);
                }}
              >
                {selectedCount === 1
                  ? 'Send 1 Student to Evaluation →'
                  : `Send ${selectedCount} to Evaluation →`}
              </button>
            </div>
          )}

          {showAdvanced && selectedWorkId && (
            <div className="aie-advanced-box">
              {!v2 && <label className="aie-filter-field">
                <span>Profile override</span>
                <select className="aie-select" value={profileOverride} onChange={(e) => setProfileOverride(e.target.value)}>
                  <option value="">Auto ({autoMatchedProfile ? profileLabel(autoMatchedProfile) : 'none'})</option>
                  {PROFILES.map((p) => <option key={p.key} value={p.key}>{p.label}</option>)}
                </select>
              </label>}
              <label className="aie-filter-field">
                <span>Experiment IDs (comma-separated)</span>
                <input
                  type="text"
                  className="aie-select"
                  placeholder={defaultExpId}
                  value={experimentIdsText}
                  onChange={(e) => setExperimentIdsText(e.target.value)}
                />
              </label>
              {!v2 && <label className="aie-filter-field aie-adv-full">
                <span>Manual text {weekMeta?.manualAvailable ? '(optional — PDF attached)' : '(required — no PDF manual found)'}</span>
                <textarea
                  rows={2}
                  className="aie-select"
                  placeholder="Paste lab requirements or expected observations if the manual PDF is scanned."
                  value={manualText}
                  onChange={(e) => setManualText(e.target.value)}
                />
              </label>}
            </div>
          )}
        </div>
      )}

      {/* Confirmation Modal */}
      {confirmOpen && (
        <div className="aie-modal-backdrop" onClick={() => !submitting && setConfirmOpen(false)} role="dialog" aria-modal="true" aria-label="Confirm AI evaluation">
          <div className="aie-modal" onClick={(e) => e.stopPropagation()}>
            <div className="aie-modal-head">
              <strong>Confirm Evaluation</strong>
              <button type="button" className="aie-btn-ghost" onClick={() => !submitting && setConfirmOpen(false)}>✕</button>
            </div>
            <div className="aie-modal-body">
              <dl className="aie-confirm-grid">
                <dt>Subject / Lab</dt><dd>{selectedSubject}</dd>
                <dt>Section</dt><dd>{selectedLabObj ? formatSectionLabel(selectedLabObj.section, selectedLabObj.branch) : '—'}</dd>
                <dt>Week</dt><dd>Week {selectedWeekObj?.weekNumber}{selectedWeekObj?.title ? ` — ${selectedWeekObj.title}` : ''}</dd>
                <dt>Selected students</dt><dd>{selectedCount}</dd>
                <dt>Evaluator</dt><dd>{EVALUATORS[evaluator]}</dd>
                <dt>Evaluation profile</dt><dd>{chosenProfile}</dd>
              </dl>
              {weekMeta && !weekMeta.manualAvailable && !v2 && (
                <label className="aie-filter-field" style={{ marginTop: '0.75rem' }}>
                  <span>Lab manual text (no PDF manual found for this week)</span>
                  <textarea
                    rows={3}
                    className="aie-select"
                    value={manualText}
                    onChange={(e) => setManualText(e.target.value)}
                    placeholder="Paste experiment requirements and expected output…"
                  />
                </label>
              )}
              <Notice error>{error}</Notice>
              <p className="aie-muted-sm" style={{ margin: '0.5rem 0 0' }}>
                {evaluator === 'V3' ? V3_NOTICE : v2 ? 'No email is sent.' : 'Only your admin email will be notified when reports are ready.'} Students receive nothing.
                Every report is a draft until a teacher checks it.
              </p>
            </div>
            <div className="aie-modal-foot">
              <button type="button" className="aie-btn-outline" disabled={submitting} onClick={() => setConfirmOpen(false)}>Cancel</button>
              <button type="button" className="aie-send-btn" disabled={submitting} onClick={handleConfirmSend}>
                {submitting ? 'Sending…' : `Confirm & Send (${selectedCount})`}
              </button>
            </div>
          </div>
        </div>
      )}

      {previewFile && (
        <Suspense fallback={null}>
          <FileViewer files={previewFile.files.map((f) => ({ id: f.id, name: f.filename, path: `${ACADEMIC_API}/files/${f.id}` }))}
            initialId={previewFile.id} details={previewFile.studentId} onClose={() => setPreviewFile(null)} />
        </Suspense>
      )}
    </div>
  );
}
