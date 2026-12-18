import React, { useState, useRef } from 'react';
import { Link, useParams } from 'react-router-dom';
import { API_ENDPOINTS } from '../config/api';
import { authService } from '../services/authService';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import { SubmissionHistory } from '../components/academics/AcademicTracker';
import {
  AcademicLayout,
  DownloadButton,
  Field,
  Notice,
  Panel,
  Resource,
  Status,
  istTime,
  labLabel,
  sessionLabel,
  useAcademicResource,
} from '../components/academics/AcademicUI';

const CODE_EXTENSIONS = [
  '.c', '.h', '.cpp', '.cc', '.py', '.java', '.js', '.jsx', '.ts', '.tsx', '.html', '.css', '.sql', '.zip',
];
const CODE_ACCEPT = CODE_EXTENSIONS.join(',');
const MAX_HANDIN_FILES = 20;

function formatBytes(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function weekStatus(week) {
  const hasDeadline = week.deadline != null;
  const pastDue = hasDeadline && Date.now() > week.deadline;
  if (week.submitted) {
    return week.late
      ? { label: 'Submitted Late', tone: 'warn', late: true, summary: 'Submitted late' }
      : { label: 'Submitted', tone: 'good', late: false, summary: 'Submitted' };
  }
  if (!hasDeadline) {
    return { label: 'Not Started', tone: 'neutral', late: false, summary: 'Open submission', pastDue: false };
  }
  return pastDue
    ? { label: 'Overdue', tone: 'bad', late: false, summary: `Was due ${istTime(week.deadline)} IST`, pastDue: true }
    : { label: 'Not Started', tone: 'neutral', late: false, summary: `Due ${istTime(week.deadline)} IST`, pastDue: false };
}

function getFileKey(file) {
  return `${file.name}::${file.size}::${file.lastModified}`;
}

function getExt(name) {
  const idx = name.lastIndexOf('.');
  return idx >= 0 ? name.slice(idx).toLowerCase() : '';
}

function VerifyInstitutionalEmail({ onVerified }) {
  const [sent, setSent] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const path = `${ACADEMIC_API}/student/email-verification`;

  async function send() {
    setBusy(true);
    setError('');
    try {
      await sendAcademic(path, {});
      setSent(true);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function confirm(event) {
    event.preventDefault();
    const code = new FormData(event.currentTarget).get('code');
    setBusy(true);
    setError('');
    try {
      const auth = await sendAcademic(`${path}/confirm`, { code });
      authService.saveAuth(auth);
      onVerified();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title="Verify your email">
      <div className="academic-panel-body academic-detail">
        <p>Verify your email to access assigned labs.</p>
        <Notice error>{error}</Notice>
        {sent && (
          <>
            <p className="academic-muted">
              Enter the 8-digit verification code sent to your inbox (expires in 10 minutes).
            </p>
            <form className="academic-row" onSubmit={confirm}>
              <Field label="Eight-digit code">
                <input
                  className="form-input"
                  name="code"
                  inputMode="numeric"
                  autoComplete="one-time-code"
                  pattern="[0-9]{8}"
                  maxLength={8}
                  required
                />
              </Field>
              <button type="submit" className="btn-admin-add-user" disabled={busy}>
                Verify email
              </button>
            </form>
          </>
        )}
        <div className="academic-row">
          <button type="button" className="btn-secondary" disabled={busy} onClick={send}>
            {sent ? 'Resend code' : 'Send email code'}
          </button>
          <a
            className="btn-admin-add-user"
            href={API_ENDPOINTS.GOOGLE_AUTH}
            onClick={() => sessionStorage.setItem('resume_assigned_labs', 'true')}
          >
            Continue with Google
          </a>
        </div>
      </div>
    </Panel>
  );
}

/* ============================================================================
   PAGE 1: My Assigned Labs (/student/labs)
   ============================================================================ */
function AssignedLabsDashboard({ labs, classContext }) {
  return (
    <AcademicLayout
      title="My Assigned Labs"
      metaLine={classContext}
      navigation={<span>My Assigned Labs</span>}
    >
      {!labs.length ? (
        <Panel>
          <p className="academic-state">
            Your labs will appear here once your section and labs are assigned.
          </p>
        </Panel>
      ) : (
        <div className="student-labs-grid" role="list">
          {labs.map((lab) => {
            const assigned = Number(lab.assignedWeeks ?? 0);
            const completed = Number(lab.completedWeeks ?? 0);
            const pending = Number(lab.pendingWeeks ?? Math.max(0, assigned - completed));
            const progress = assigned > 0 ? Math.round((completed / assigned) * 100) : 0;

            return (
              <Link
                key={lab.id}
                to={`/student/labs/${lab.id}`}
                className="student-lab-card"
                role="listitem"
              >
                <div>
                  <div className="student-lab-card-head">
                    <div>
                      <h2 className="student-lab-card-title">{lab.name}</h2>
                      <p className="student-lab-card-sub">{labLabel(lab)}</p>
                    </div>
                    <Status tone={progress === 100 && assigned > 0 ? 'good' : 'info'}>
                      {progress}%
                    </Status>
                  </div>
                </div>

                <div className="student-progress-wrap">
                  <div className="student-progress-label-row">
                    <span>Course Progress</span>
                    <span>{completed} / {assigned} Completed</span>
                  </div>
                  <div className="student-progress-track" aria-hidden="true">
                    <div className="student-progress-fill" style={{ width: `${progress}%` }} />
                  </div>
                </div>

                <div className="student-lab-metrics">
                  <div className="student-lab-metric">
                    <span>Assigned Weeks</span>
                    <strong>{assigned}</strong>
                  </div>
                  <div className="student-lab-metric">
                    <span>Completed</span>
                    <strong>{completed}</strong>
                  </div>
                  <div className="student-lab-metric">
                    <span>Pending</span>
                    <strong>{pending}</strong>
                  </div>
                </div>

                <div className="student-lab-card-cta">
                  <span>View Lab</span>
                  <span aria-hidden="true">→</span>
                </div>
              </Link>
            );
          })}
        </div>
      )}
    </AcademicLayout>
  );
}

/* ============================================================================
   PAGE 2: Individual Lab Workspace (/student/labs/:labId)
   ============================================================================ */
function LabWorkspacePage({ lab, weeksResult }) {
  return (
    <AcademicLayout
      title={lab.name}
      metaLine={labLabel(lab)}
      actions={(
        <Link className="btn-secondary" to="/student/labs">
          ← Back to My Assigned Labs
        </Link>
      )}
      navigation={(
        <>
          <Link to="/student/labs">My Assigned Labs</Link>
          <span aria-hidden="true">›</span>
          <span>{lab.name}</span>
        </>
      )}
    >
      <Resource result={weeksResult} loadingText={`Loading ${lab.name} assignments…`}>
        {(weeks) => {
          const total = weeks.length;
          const completed = weeks.filter((w) => Boolean(w.submitted)).length;
          const pending = Math.max(0, total - completed);
          const progress = total > 0 ? Math.round((completed / total) * 100) : 0;

          return (
            <div className="student-academics-stack">
              {/* Lab Overall Progress & Stats */}
              <section className="student-workspace-overview" aria-label="Lab progress overview">
                <div className="student-workspace-progress">
                  <div className="student-progress-label-row" style={{ marginBottom: '0.4rem' }}>
                    <span>Overall Progress</span>
                    <strong>{progress}%</strong>
                  </div>
                  <div className="student-progress-track" aria-hidden="true">
                    <div className="student-progress-fill" style={{ width: `${progress}%` }} />
                  </div>
                </div>

                <div className="student-workspace-stats">
                  <div className="student-workspace-stat">
                    <span>Assigned Weeks</span>
                    <strong>{total}</strong>
                  </div>
                  <div className="student-workspace-stat">
                    <span>Completed</span>
                    <strong>{completed}</strong>
                  </div>
                  <div className="student-workspace-stat">
                    <span>Pending</span>
                    <strong>{pending}</strong>
                  </div>
                </div>
              </section>

              {!total ? (
                <Panel>
                  <p className="academic-state">No weekly assignments have been published for this lab yet.</p>
                </Panel>
              ) : (
                <div className="student-weeks-grid" role="list">
                  {weeks.map((week) => {
                    const status = weekStatus(week);
                    return (
                      <Link
                        key={week.id}
                        to={`/student/labs/${lab.id}/weeks/${week.id}`}
                        className="student-week-card"
                        role="listitem"
                      >
                        <div style={{ display: 'grid', gap: '0.55rem' }}>
                          <div className="student-week-item-top">
                            <span className="student-week-badge">Week {week.week}</span>
                            <Status dot tone={status.tone}>{status.label}</Status>
                          </div>

                          <h2 className="student-week-card-title">
                            Week {week.week} – {week.title}
                          </h2>

                          <p className="student-week-card-desc">
                            {week.instructions?.trim() || 'Open assignment to view instructions, reference files, and upload your work.'}
                          </p>
                        </div>

                        <div className="student-week-card-footer">
                          <span className={`student-header-deadline ${status.pastDue ? 'overdue' : ''}`}>
                            {week.deadline != null ? `Due ${istTime(week.deadline)} IST` : 'Open submission'}
                          </span>
                          <span style={{ color: '#2563eb', fontWeight: 700 }}>
                            View Assignment →
                          </span>
                        </div>
                      </Link>
                    );
                  })}
                </div>
              )}
            </div>
          );
        }}
      </Resource>
    </AcademicLayout>
  );
}

/* ============================================================================
   PAGE 3: Weekly Assignment Details (/student/labs/:labId/weeks/:weekId)
   ============================================================================ */
function MultiFileUploadSection({
  title,
  buttonLabel,
  hint,
  required,
  accept,
  files,
  onAddFiles,
  onRemoveFile,
  disabled,
  errorText,
}) {
  const inputRef = useRef(null);
  const [dragging, setDragging] = useState(false);

  const handleDragOver = (event) => {
    event.preventDefault();
    if (!disabled) setDragging(true);
  };

  const handleDrop = (event) => {
    event.preventDefault();
    setDragging(false);
    if (disabled) return;
    const dropped = Array.from(event.dataTransfer?.files || []);
    if (dropped.length) onAddFiles(dropped);
  };

  return (
    <div
      className={`student-multi-dropzone ${dragging ? 'dragging' : ''} ${files.length > 0 ? 'has-files' : ''}`}
      onDragOver={handleDragOver}
      onDragLeave={() => setDragging(false)}
      onDrop={handleDrop}
    >
      <div className="student-multi-dropzone-head">
        <div>
          <strong style={{ color: '#0f172a', fontSize: '0.94rem' }}>{title}</strong>
          <p className="academic-muted" style={{ margin: '0.15rem 0 0', fontSize: '0.8rem' }}>
            {hint}
          </p>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
          <span className={`student-file-slot-state ${files.length > 0 ? 'attached' : ''}`}>
            {files.length > 0 ? `${files.length} attached` : required ? 'Required' : 'Optional'}
          </span>
          <input
            ref={inputRef}
            type="file"
            multiple
            accept={accept}
            disabled={disabled}
            className="student-multi-file-input"
            onChange={(event) => {
              const chosen = Array.from(event.target.files || []);
              if (chosen.length) onAddFiles(chosen);
              event.target.value = '';
            }}
          />
          <button
            type="button"
            className="btn-secondary"
            disabled={disabled}
            onClick={() => inputRef.current?.click()}
          >
            {buttonLabel}
          </button>
        </div>
      </div>

      {errorText && <Notice error>{errorText}</Notice>}

      {files.length === 0 ? (
        <div style={{ fontSize: '0.82rem', color: '#64748b' }}>
          Drag &amp; drop files here or click <strong>{buttonLabel}</strong>.
        </div>
      ) : (
        <div className="student-file-list" role="list">
          {files.map((file) => {
            const key = getFileKey(file);
            return (
              <div key={key} className="student-file-chip" role="listitem">
                <div className="student-file-chip-meta">
                  <span className="student-file-chip-name" title={file.name}>{file.name}</span>
                  <span className="student-file-chip-size">{formatBytes(file.size)}</span>
                </div>
                <button
                  type="button"
                  className="student-file-remove-btn"
                  aria-label={`Remove ${file.name}`}
                  onClick={() => onRemoveFile(key)}
                >
                  ×
                </button>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

function WeeklyAssignmentPage({ lab, week, onSubmitted }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [codeError, setCodeError] = useState('');
  const [pdfError, setPdfError] = useState('');
  const [revision, setRevision] = useState(0);
  const [codeFiles, setCodeFiles] = useState([]);
  const [pdfFiles, setPdfFiles] = useState([]);

  const resourcesResult = useAcademicResource(`${ACADEMIC_API}/weeks/${week.id}/resources`);
  const resources = Array.isArray(resourcesResult.data) ? resourcesResult.data : [];
  const hasReferenceMaterials = Boolean(week.workbookName) || resources.length > 0;

  const status = weekStatus(week);
  const pastDue = week.deadline != null && Date.now() > week.deadline;
  const canSubmitWindow = !pastDue || Boolean(week.allowLate);
  const needsCode = Boolean(week.requireCode);
  const needsPdf = Boolean(week.requirePdf);

  const totalFiles = codeFiles.length + pdfFiles.length;
  const meetsRequirements =
    totalFiles > 0 &&
    totalFiles <= MAX_HANDIN_FILES &&
    (!needsCode || codeFiles.length > 0) &&
    (!needsPdf || pdfFiles.length > 0);

  const addCodeFiles = (incoming) => {
    setCodeError('');
    setError('');
    const accepted = [];
    const rejected = [];

    incoming.forEach((file) => {
      const ext = getExt(file.name);
      if (CODE_EXTENSIONS.includes(ext)) accepted.push(file);
      else rejected.push(file.name);
    });

    if (rejected.length > 0) {
      setCodeError(`Unsupported code file(s): ${rejected.join(', ')}. Allowed: ${CODE_EXTENSIONS.join(', ')}`);
    }

    if (accepted.length > 0) {
      setCodeFiles((prev) => {
        const seen = new Set(prev.map(getFileKey));
        const merged = [...prev];
        accepted.forEach((file) => {
          const key = getFileKey(file);
          if (!seen.has(key)) {
            seen.add(key);
            merged.push(file);
          }
        });
        return merged;
      });
    }
  };

  const addPdfFiles = (incoming) => {
    setPdfError('');
    setError('');
    const accepted = [];
    const rejected = [];

    incoming.forEach((file) => {
      const ext = getExt(file.name);
      if (ext === '.pdf' || file.type === 'application/pdf') accepted.push(file);
      else rejected.push(file.name);
    });

    if (rejected.length > 0) {
      setPdfError(`Only .pdf files are allowed in PDF Report Upload. Skipped: ${rejected.join(', ')}`);
    }

    if (accepted.length > 0) {
      setPdfFiles((prev) => {
        const seen = new Set(prev.map(getFileKey));
        const merged = [...prev];
        accepted.forEach((file) => {
          const key = getFileKey(file);
          if (!seen.has(key)) {
            seen.add(key);
            merged.push(file);
          }
        });
        return merged;
      });
    }
  };

  const handleSubmit = async (event) => {
    event.preventDefault();
    if (!meetsRequirements || busy) return;

    const data = new FormData();
    codeFiles.forEach((file) => data.append('files', file));
    pdfFiles.forEach((file) => data.append('files', file));

    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(`${ACADEMIC_API}/student/weeks/${week.id}/submission`, data);
      setCodeFiles([]);
      setPdfFiles([]);
      setRevision((v) => v + 1);
      setNotice('Assignment submitted successfully.');
      onSubmitted();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <AcademicLayout
      title={`Week ${week.week} – ${week.title}`}
      metaLine={`${lab.name} · ${labLabel(lab)}`}
      actions={(
        <div className="student-header-status-group">
          <span className={`student-header-deadline ${pastDue && !week.submitted ? 'overdue' : ''}`}>
            {week.deadline != null ? `Due ${istTime(week.deadline)} IST` : 'Open submission'}
          </span>
          <Status dot tone={status.tone}>{status.label}</Status>
          <Link className="btn-secondary" to={`/student/labs/${lab.id}`}>
            ← Back to {lab.name}
          </Link>
        </div>
      )}
      navigation={(
        <>
          <Link to="/student/labs">My Assigned Labs</Link>
          <span aria-hidden="true">›</span>
          <Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>
          <span aria-hidden="true">›</span>
          <span>Week {week.week}</span>
        </>
      )}
    >
      <div className="student-academics-stack">
        {/* Section 1: Instructions */}
        <Panel title="Instructions">
          <div className="academic-panel-body academic-detail">
            <p className="academic-instructions">
              {week.instructions?.trim() || 'Follow the lab manual guidelines and submit your solution before the deadline.'}
            </p>
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.5rem' }}>
              <Status tone={needsCode ? 'info' : 'neutral'}>
                Code Files: {needsCode ? 'Required' : 'Optional'}
              </Status>
              <Status tone={needsPdf ? 'info' : 'neutral'}>
                PDF Report: {needsPdf ? 'Required' : 'Optional'}
              </Status>
              <Status tone={week.allowLate ? 'warn' : 'neutral'}>
                {week.allowLate ? 'Late submission allowed' : 'Strict deadline'}
              </Status>
            </div>
          </div>
        </Panel>

        {/* Section 2: Reference Materials (Hidden when none exist) */}
        {hasReferenceMaterials && (
          <Panel title="Reference Materials" badge={`${resources.length + (week.workbookName ? 1 : 0)} files`}>
            <div className="academic-panel-body academic-detail">
              {week.workbookName && (
                <div className="student-resource-box">
                  <div>
                    <strong>{week.workbookName}</strong>
                    <p className="academic-muted" style={{ margin: '0.15rem 0 0' }}>Reference Excel Workbook</p>
                  </div>
                  <DownloadButton path={`${ACADEMIC_API}/weeks/${week.id}/workbook`} filename={week.workbookName}>
                    Download
                  </DownloadButton>
                </div>
              )}

              {resources.map((res) => (
                <div key={res.id} className="student-resource-box">
                  <div>
                    <strong>{res.displayName}</strong>
                    <p className="academic-muted" style={{ margin: '0.15rem 0 0' }}>
                      {res.originalFilename} · {res.resourceType} · {formatBytes(res.fileSize)}
                    </p>
                  </div>
                  <DownloadButton path={`${ACADEMIC_API}/resources/${res.id}/download`} filename={res.originalFilename}>
                    Download
                  </DownloadButton>
                </div>
              ))}
            </div>
          </Panel>
        )}

        {/* Sections 3, 4 & 5: Code Upload + PDF Upload + Submission */}
        <Panel title={week.submitted ? 'Resubmit Assignment' : 'Submit Assignment'}>
          <div className="academic-panel-body academic-detail">
            <Notice>{notice}</Notice>
            <Notice error>{error}</Notice>

            {canSubmitWindow ? (
              <form className="academic-detail" onSubmit={handleSubmit}>
                {/* Section 3: Code File Upload */}
                <MultiFileUploadSection
                  title="Code File Upload"
                  buttonLabel="+ Add Code Files"
                  hint="Supports multiple source files (.c, .h, .cpp, .py, .java, .js, .zip, etc.)."
                  required={needsCode}
                  accept={CODE_ACCEPT}
                  files={codeFiles}
                  onAddFiles={addCodeFiles}
                  onRemoveFile={(key) => setCodeFiles((prev) => prev.filter((f) => getFileKey(f) !== key))}
                  disabled={busy}
                  errorText={codeError}
                />

                {/* Section 4: PDF Report Upload */}
                <MultiFileUploadSection
                  title="PDF Report Upload"
                  buttonLabel="+ Add PDF Reports"
                  hint="Accepts one or more .pdf lab observation reports."
                  required={needsPdf}
                  accept=".pdf,application/pdf"
                  files={pdfFiles}
                  onAddFiles={addPdfFiles}
                  onRemoveFile={(key) => setPdfFiles((prev) => prev.filter((f) => getFileKey(f) !== key))}
                  disabled={busy}
                  errorText={pdfError}
                />

                {/* Section 5: Submission Summary & Action */}
                <div className="student-submission-summary">
                  <div className="student-submission-counts">
                    <span>Code files: <strong>{codeFiles.length}</strong></span>
                    <span>PDF files: <strong>{pdfFiles.length}</strong></span>
                    <span>Total selected: <strong>{totalFiles}</strong>{totalFiles > MAX_HANDIN_FILES ? ` (max ${MAX_HANDIN_FILES})` : ''}</span>
                  </div>

                  <button
                    type="submit"
                    className="btn-admin-add-user student-submit-cta"
                    disabled={busy || !meetsRequirements}
                  >
                    {busy ? 'Submitting…' : week.submitted ? 'Resubmit Assignment' : 'Submit Assignment'}
                  </button>
                </div>
              </form>
            ) : (
              <p className="student-closed-banner">Submissions are closed for this week.</p>
            )}
          </div>
        </Panel>

        {/* Submitted Work & History */}
        {(week.submitted || revision > 0) && (
          <Panel title="Submitted Files & Feedback">
            <div className="academic-panel-body">
              <SubmissionHistory workId={week.id} revision={revision} />
            </div>
          </Panel>
        )}
      </div>
    </AcademicLayout>
  );
}

/* ============================================================================
   Route Controller: Level 1 -> Level 2 -> Level 3
   ============================================================================ */
function LabWorkspaceRouteView({ lab }) {
  const weeksResult = useAcademicResource(`${ACADEMIC_API}/student/labs/${lab.id}/weeks`);
  return <LabWorkspacePage lab={lab} weeksResult={weeksResult} />;
}

export default function StudentAcademicsPage() {
  const { labId, weekId } = useParams();
  const [revision, setRevision] = useState(0);
  const labsResult = useAcademicResource(`${ACADEMIC_API}/student/labs`, revision);

  if (labsResult.error?.status === 403) {
    return (
      <AcademicLayout title="My Assigned Labs">
        <VerifyInstitutionalEmail onVerified={() => setRevision((value) => value + 1)} />
      </AcademicLayout>
    );
  }

  const allLabs = Array.isArray(labsResult.data) ? labsResult.data : [];
  const labs = allLabs.filter((item) => item.id != null);
  const latest = allLabs[0];
  const classContext = latest
    ? `${latest.branch} · ${latest.year} · Section ${latest.section} · ${sessionLabel(latest.sessionYear)} · Sem ${latest.semester}`
    : null;

  // Level 1: /student/labs
  if (!labId) {
    if (labsResult.loading || labsResult.error) {
      return (
        <AcademicLayout title="My Assigned Labs" metaLine={classContext} navigation={<span>My Assigned Labs</span>}>
          <Resource result={labsResult} loadingText="Loading your assigned labs…">{() => null}</Resource>
        </AcademicLayout>
      );
    }
    return <AssignedLabsDashboard labs={labs} classContext={classContext} />;
  }

  // Wait for labs to resolve for Level 2 or Level 3
  if (labsResult.loading || labsResult.error) {
    return (
      <AcademicLayout
        title="Assigned Lab"
        actions={<Link className="btn-secondary" to="/student/labs">← Back to My Assigned Labs</Link>}
      >
        <Resource result={labsResult} loadingText="Loading lab details…">{() => null}</Resource>
      </AcademicLayout>
    );
  }

  const parsedLabId = Number(labId);
  const lab = Number.isInteger(parsedLabId) && parsedLabId > 0 ? labs.find((l) => l.id === parsedLabId) : null;

  if (!lab) {
    return (
      <AcademicLayout
        title="Lab Not Found"
        actions={<Link className="btn-secondary" to="/student/labs">← Back to My Assigned Labs</Link>}
        navigation={(
          <>
            <Link to="/student/labs">My Assigned Labs</Link>
            <span aria-hidden="true">›</span>
            <span>Not Found</span>
          </>
        )}
      >
        <Panel>
          <div className="academic-panel-body academic-detail">
            <p className="academic-state error">
              The requested lab does not exist or is not assigned to your account.
            </p>
            <div>
              <Link className="btn-secondary" to="/student/labs">← Back to My Assigned Labs</Link>
            </div>
          </div>
        </Panel>
      </AcademicLayout>
    );
  }

  // Level 2 & Level 3
  if (!weekId) {
    return <LabWorkspaceRouteView lab={lab} />;
  }

  return (
    <StudentWeekRouteView
      lab={lab}
      weekIdParam={weekId}
      onWorkSubmitted={() => setRevision((v) => v + 1)}
    />
  );
}

function StudentWeekRouteView({ lab, weekIdParam, onWorkSubmitted }) {
  const [weekRevision, setWeekRevision] = useState(0);
  const weeksResult = useAcademicResource(`${ACADEMIC_API}/student/labs/${lab.id}/weeks`, weekRevision);
  const parsedWeekId = Number(weekIdParam);

  if (!Number.isInteger(parsedWeekId) || parsedWeekId <= 0) {
    return (
      <AcademicLayout
        title="Assignment Not Found"
        actions={<Link className="btn-secondary" to={`/student/labs/${lab.id}`}>← Back to {lab.name}</Link>}
      >
        <Panel>
          <p className="academic-state error">Invalid assignment ID.</p>
        </Panel>
      </AcademicLayout>
    );
  }

  if (weeksResult.loading || weeksResult.error) {
    return (
      <AcademicLayout
        title={lab.name}
        metaLine={labLabel(lab)}
        actions={<Link className="btn-secondary" to={`/student/labs/${lab.id}`}>← Back to {lab.name}</Link>}
        navigation={(
          <>
            <Link to="/student/labs">My Assigned Labs</Link>
            <span aria-hidden="true">›</span>
            <Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>
            <span aria-hidden="true">›</span>
            <span>Loading…</span>
          </>
        )}
      >
        <Resource result={weeksResult} loadingText="Loading assignment details…">{() => null}</Resource>
      </AcademicLayout>
    );
  }

  const week = (Array.isArray(weeksResult.data) ? weeksResult.data : []).find((w) => w.id === parsedWeekId);
  if (!week) {
    return (
      <AcademicLayout
        title="Assignment Not Found"
        metaLine={labLabel(lab)}
        actions={<Link className="btn-secondary" to={`/student/labs/${lab.id}`}>← Back to {lab.name}</Link>}
        navigation={(
          <>
            <Link to="/student/labs">My Assigned Labs</Link>
            <span aria-hidden="true">›</span>
            <Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>
            <span aria-hidden="true">›</span>
            <span>Not Found</span>
          </>
        )}
      >
        <Panel>
          <div className="academic-panel-body academic-detail">
            <p className="academic-state error">
              The requested weekly assignment does not exist or is not assigned to you.
            </p>
            <div>
              <Link className="btn-secondary" to={`/student/labs/${lab.id}`}>← Back to {lab.name}</Link>
            </div>
          </div>
        </Panel>
      </AcademicLayout>
    );
  }

  return (
    <WeeklyAssignmentPage
      key={week.id}
      lab={lab}
      week={week}
      onSubmitted={() => {
        setWeekRevision((v) => v + 1);
        onWorkSubmitted();
      }}
    />
  );
}
