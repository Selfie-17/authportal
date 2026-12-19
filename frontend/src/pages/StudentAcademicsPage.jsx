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

            return (
              <Link
                key={lab.id}
                to={`/student/labs/${lab.id}`}
                className="student-lab-card"
                role="listitem"
              >
                <div className="student-lab-card-head">
                  <div>
                    <h2 className="student-lab-card-title">{lab.name}</h2>
                    <p className="student-lab-card-sub">{labLabel(lab)}</p>
                    {lab.facultyLabel && (
                      <p className="student-lab-card-sub" style={{ marginTop: '0.2rem', fontSize: '0.8rem', color: '#475569' }}>
                        Faculty: {lab.facultyLabel}
                      </p>
                    )}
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
function rowWeekStatus(week) {
  if (week.marks != null || (week.feedback && week.feedback.trim())) {
    return { label: 'Reviewed', tone: 'good', pastDue: false };
  }
  if (week.submitted) {
    return week.late
      ? { label: 'Submitted Late', tone: 'warn', pastDue: false }
      : { label: 'Submitted', tone: 'info', pastDue: false };
  }
  const pastDue = week.deadline != null && Date.now() > week.deadline;
  return pastDue
    ? { label: 'Pending', tone: 'bad', pastDue: true }
    : { label: 'Pending', tone: 'neutral', pastDue: false };
}

function MaterialFileIcon({ filename }) {
  const isPdf = String(filename || '').toLowerCase().endsWith('.pdf');
  return (
    <svg
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke={isPdf ? '#dc2626' : '#64748b'}
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      style={{ flexShrink: 0 }}
    >
      <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
      <polyline points="14 2 14 8 20 8" />
      <line x1="16" y1="13" x2="8" y2="13" />
      <line x1="16" y1="17" x2="8" y2="17" />
    </svg>
  );
}

function LabMaterialsSection({ week, resources = [], loading = false }) {
  const filenames = [
    ...(week.workbookName ? [week.workbookName] : []),
    ...resources.map((res) => res.originalFilename || res.displayName).filter(Boolean),
  ];

  return (
    <div className="student-materials-card">
      <div className="student-materials-heading">LAB MATERIALS</div>
      {loading && filenames.length === 0 ? (
        <p className="academic-muted" style={{ margin: 0 }}>Loading lab materials…</p>
      ) : filenames.length === 0 ? (
        <p className="academic-muted" style={{ margin: 0 }}>No lab materials available.</p>
      ) : (
        <>
          <ul className="student-materials-list">
            {filenames.map((name, idx) => (
              <li key={`${name}-${idx}`} className="student-materials-item">
                <MaterialFileIcon filename={name} />
                <span>{name}</span>
              </li>
            ))}
          </ul>
          <DownloadButton
            path={`${ACADEMIC_API}/weeks/${week.id}/resources/zip`}
            filename={`week-${week.week}-materials.zip`}
            className="student-download-all-btn"
          >
            ↓ Download All
          </DownloadButton>
        </>
      )}
    </div>
  );
}

function ExpandableWeekPanel({ week, onSubmitted }) {
  const fileInputRef = useRef(null);
  const [selectedFiles, setSelectedFiles] = useState([]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [detailRevision, setDetailRevision] = useState(0);

  const resourcesResult = useAcademicResource(`${ACADEMIC_API}/weeks/${week.id}/resources`, detailRevision);
  const resources = Array.isArray(resourcesResult.data) ? resourcesResult.data : [];
  const canSubmitWindow = week.deadline == null || Date.now() <= week.deadline || week.allowLate;

  const handleAddFiles = (fileList) => {
    const incoming = Array.from(fileList || []);
    if (!incoming.length) return;
    setError('');
    setNotice('');
    setSelectedFiles((prev) => {
      const existing = new Set(prev.map(getFileKey));
      const next = [...prev];
      for (const file of incoming) {
        if (next.length >= MAX_HANDIN_FILES) break;
        const key = getFileKey(file);
        if (!existing.has(key)) {
          existing.add(key);
          next.push(file);
        }
      }
      return next;
    });
  };

  const handleRemoveFile = (key) => {
    setSelectedFiles((prev) => prev.filter((f) => getFileKey(f) !== key));
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!selectedFiles.length) {
      setError('Please select at least one file to upload.');
      return;
    }
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const form = new FormData();
      selectedFiles.forEach((f) => form.append('files', f));
      await sendAcademic(`${ACADEMIC_API}/student/weeks/${week.id}/submission`, form, 'POST');
      setSelectedFiles([]);
      setNotice('Assignment submitted successfully.');
      setDetailRevision((r) => r + 1);
      onSubmitted();
    } catch (failure) {
      setError(failure.message || 'Submission failed.');
    } finally {
      setBusy(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
    }
  };

  return (
    <div className="student-week-row-body">
      {week.instructions?.trim() && (
        <p className="student-week-row-instructions">{week.instructions}</p>
      )}

      <LabMaterialsSection
        week={week}
        resources={resources}
        loading={Boolean(resourcesResult.loading)}
      />

      <Notice>{notice}</Notice>
      <Notice error>{error}</Notice>

      {canSubmitWindow ? (
        <form className="student-week-upload-box" onSubmit={handleSubmit}>
          <div className="student-week-upload-actions">
            <input
              ref={fileInputRef}
              type="file"
              multiple
              disabled={busy}
              style={{ display: 'none' }}
              onChange={(e) => {
                handleAddFiles(e.target.files);
                e.target.value = '';
              }}
            />
            <button
              type="button"
              className="btn-secondary"
              disabled={busy}
              onClick={() => fileInputRef.current?.click()}
            >
              Upload Files
            </button>

            <button
              type="submit"
              className="btn-primary"
              disabled={busy || selectedFiles.length === 0}
            >
              {busy ? 'Submitting…' : week.submitted ? 'Resubmit Assignment' : 'Submit Assignment'}
            </button>
          </div>

          {selectedFiles.length > 0 && (
            <ul className="student-week-selected-files">
              {selectedFiles.map((file) => {
                const key = getFileKey(file);
                return (
                  <li key={key} className="student-week-selected-file">
                    <span>
                      <strong>{file.name}</strong>{' '}
                      <span className="academic-muted">({formatBytes(file.size)})</span>
                    </span>
                    <button
                      type="button"
                      className="student-week-remove-file"
                      disabled={busy}
                      onClick={() => handleRemoveFile(key)}
                      aria-label={`Remove ${file.name}`}
                    >
                      Remove
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </form>
      ) : (
        <Notice error>The submission deadline has passed and late submissions are disabled for this week.</Notice>
      )}

      {week.submitted && (
        <div style={{ marginTop: '0.75rem' }}>
          <SubmissionHistory workId={week.id} revision={detailRevision} />
        </div>
      )}
    </div>
  );
}

function LabWorkspacePage({ lab, weeksResult, onRefreshWeeks }) {
  const [expandedWeekId, setExpandedWeekId] = useState(null);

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
          <span aria-hidden="true">/</span>
          <span>{lab.name}</span>
        </>
      )}
    >
      <Resource result={weeksResult} loadingText={`Loading ${lab.name} assignments…`}>
        {(weeks) => (
          <div className="student-academics-stack">
            {!weeks.length ? (
              <Panel>
                <p className="academic-state">No weekly assignments have been published for this lab yet.</p>
              </Panel>
            ) : (
              <div className="student-weeks-list" role="list">
                {weeks.map((week) => {
                  const status = rowWeekStatus(week);
                  const isExpanded = expandedWeekId === week.id;
                  return (
                    <div key={week.id} className={`student-week-row-card ${isExpanded ? 'expanded' : ''}`} role="listitem">
                      <button
                        type="button"
                        className="student-week-row-btn"
                        aria-expanded={isExpanded}
                        onClick={() => setExpandedWeekId((prev) => (prev === week.id ? null : week.id))}
                      >
                        <div className="student-week-row-left">
                          <span className="student-week-row-icon" aria-hidden="true">
                            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                              <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
                              <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
                            </svg>
                          </span>
                          <div className="student-week-row-text">
                            <span className="student-week-row-title">
                              Week {week.week} – {week.title || 'Lab Assignment'}
                            </span>
                            <span className="student-week-row-sub">
                              {lab.name} · Week {week.week}
                              {week.deadline != null ? ` · Due ${istTime(week.deadline)} IST` : ''}
                            </span>
                          </div>
                        </div>

                        <div className="student-week-row-right">
                          <Status tone={status.tone}>{status.label}</Status>
                          <svg
                            className={`student-week-chevron ${isExpanded ? 'open' : ''}`}
                            width="16"
                            height="16"
                            viewBox="0 0 24 24"
                            fill="none"
                            stroke="currentColor"
                            strokeWidth="2.2"
                            strokeLinecap="round"
                            strokeLinejoin="round"
                            aria-hidden="true"
                          >
                            <polyline points="9 18 15 12 9 6" />
                          </svg>
                        </div>
                      </button>

                      {isExpanded && (
                        <ExpandableWeekPanel week={week} onSubmitted={onRefreshWeeks} />
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        )}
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

        {/* Section 2: Lab Materials */}
        <LabMaterialsSection
          week={week}
          resources={resources}
          loading={Boolean(resourcesResult.loading)}
        />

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
  const [weekRevision, setWeekRevision] = useState(0);
  const weeksResult = useAcademicResource(`${ACADEMIC_API}/student/labs/${lab.id}/weeks`, weekRevision);
  return <LabWorkspacePage lab={lab} weeksResult={weeksResult} onRefreshWeeks={() => setWeekRevision((r) => r + 1)} />;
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
