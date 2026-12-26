import React, { useState, useRef, useMemo } from 'react';
import { checkFiles, weekRules } from '../utils/weekRules';
import { WeekRuleList, usePortalTime } from '../components/academics/WeekRules';
import { Link, useParams } from 'react-router-dom';
import { API_ENDPOINTS } from '../config/api';
import { authService } from '../services/authService';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import { SubmissionHistory } from '../components/academics/AcademicTracker';
import {
  AcademicLayout,
  AcademicTable,
  DownloadButton,
  Field,
  Notice,
  Panel,
  Resource,
  Status,
  formatSectionLabel,
  istTime,
  labLabel,
  sessionLabel,
  useAcademicResource,
  portalNow,
} from '../components/academics/AcademicUI';

const FALLBACK_CODE_EXTENSIONS = [
  '.c', '.h', '.cpp', '.hpp', '.cc', '.java', '.py', '.js', '.jsx', '.ts', '.tsx', '.html', '.css', '.sql', '.ipynb', '.zip',
];
const FALLBACK_DOC_EXTENSIONS = [
  '.pdf', '.doc', '.docx', '.txt', '.md', '.ppt', '.pptx', '.xls', '.xlsx', '.csv',
];
const MAX_HANDIN_FILES = 20;

function formatBytes(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function weekStatus(week) {
  const hasDeadline = week.deadline != null;
  const pastDue = hasDeadline && portalNow() > week.deadline;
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
function Chevron({ open = false }) {
  return (
    <svg className={`lab-chevron ${open ? 'open' : ''}`} width="18" height="18" viewBox="0 0 24 24"
      fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="m9 6 6 6-6 6" />
    </svg>
  );
}

function LabFolder({ hasWork = false }) {
  return (
    <svg className="lab-folder" width="48" height="42" viewBox="0 0 48 42" fill="none" aria-hidden="true">
      <path d="M3 8a4 4 0 0 1 4-4h11l5 5h18a4 4 0 0 1 4 4v20a4 4 0 0 1-4 4H7a4 4 0 0 1-4-4z" fill="currentColor" />
      {hasWork && (
        <>
          <rect x="8" y="11" width="32" height="22" rx="2" fill="#fff" />
          <path d="M13 15h19" stroke="currentColor" strokeOpacity=".35" strokeWidth="2" strokeLinecap="round" />
        </>
      )}
      <path d="M2 20a3 3 0 0 1 3-3h38a3 3 0 0 1 3 3l-2 14a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4z" fill="var(--folder-front)" />
    </svg>
  );
}

function LabDetails({ lab, showFaculty = false }) {
  const section = formatSectionLabel(lab.section, lab.branch);
  const branch = section.startsWith(`${lab.branch}-`) ? null : lab.branch;
  const className = [branch, section, lab.year].filter(Boolean).join(' · ');

  return (
    <span className="lab-details">
      <span>
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="m2 9 10-5 10 5-10 5zM6 11v6q6 5 12 0v-6M22 9v7" />
        </svg>
        {className}
      </span>
      <span>
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <rect x="3" y="5" width="18" height="16" rx="3" />
          <path d="M7 3v4m10-4v4M3 10h18" />
        </svg>
        {sessionLabel(lab.sessionYear)} · Semester {lab.semester}
      </span>
      {showFaculty && lab.facultyLabel && lab.facultyLabel !== 'Unassigned' && (
        <span>
          <svg viewBox="0 0 24 24" role="img" aria-label="Faculty">
            <circle cx="12" cy="7" r="4" />
            <path d="M4 21v-2a5 5 0 0 1 5-5h6a5 5 0 0 1 5 5v2" />
          </svg>
          {lab.facultyLabel}
        </span>
      )}
    </span>
  );
}

/** Reports of the older evaluation system that a teacher has reviewed, each with its own maximum. */
function EvaluationReports() {
  const { data, error } = useAcademicResource(`${ACADEMIC_API}/student/reports`);
  if (error) return <Notice error>Your evaluation reports could not be loaded. Reload the page to try again.</Notice>;
  if (!data?.length) return null;
  return (
    <section className="academic-panel" aria-labelledby="evaluation-reports">
      <div className="academic-panel-head"><h2 id="evaluation-reports">Evaluation reports</h2></div>
      <div className="academic-panel-body">
        <AcademicTable rows={data} columns={[
          ['Term', (report) => `${sessionLabel(report.sessionYear)} · Semester ${report.semester}`],
          ['Week', 'week'],
          ['Subject', (report) => report.subject || 'Not recorded'],
          ['Marks', (report) => <>
            <strong>{report.score || 'No marks'}</strong>
            {report.labScore && <div className="academic-muted">Your lab submission of this week has {report.labScore}. Ask your teacher which marks apply.</div>}
          </>],
          ['Feedback', (report) => report.feedback || '—'],
        ]} />
      </div>
    </section>
  );
}

function AssignedLabsDashboard({ labs }) {
  const firstClass = labs.length ? labLabel(labs[0]) : null;
  const commonClass = firstClass && labs.every((lab) => labLabel(lab) === firstClass);
  return (
    <AcademicLayout
      className="my-labs"
      title="My labs"
      metaLine={commonClass && <LabDetails lab={labs[0]} />}
    >
      {!labs.length ? (
        <div className="lab-empty">
          <LabFolder />
          <p>Your labs will appear here once your section and labs are assigned.</p>
        </div>
      ) : (
        <ul className="lab-grid">
          {labs.map((lab) => {
            const assigned = Number(lab.assignedWeeks ?? 0);
            const completed = Number(lab.completedWeeks ?? 0);
            const pending = Number(lab.pendingWeeks ?? Math.max(0, assigned - completed));

            return (
              <li key={lab.id}>
                <Link to={`/student/labs/${lab.id}`} className={`lab-link ${assigned && !pending ? 'complete' : ''}`}>
                  <LabFolder hasWork={assigned > 0} />
                  <div className="lab-info">
                    <h2>{lab.name}</h2>
                    {!commonClass && <p>{labLabel(lab)}</p>}
                    {lab.facultyLabel && <p>{lab.facultyLabel === 'Unassigned' ? 'Faculty unassigned' : lab.facultyLabel}</p>}
                  </div>
                  <Chevron />
                  <div className="lab-progress">
                    {assigned ? (
                      <>
                        <span>{completed} of {assigned} completed</span>
                        <span className="lab-progress-state">{pending ? `${pending} pending` : 'All done'}</span>
                        <progress value={completed} max={assigned} aria-label="Weeks completed" />
                      </>
                    ) : (
                      <span className="lab-no-work">
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true">
                          <path d="M3 13 7 5h10l4 8v6H3zM3 13h6l1 2h4l1-2h6" strokeLinejoin="round" />
                        </svg>
                        No assignments yet
                      </span>
                    )}
                  </div>
                </Link>
              </li>
            );
          })}
        </ul>
      )}
      <EvaluationReports />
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
  const pastDue = week.deadline != null && portalNow() > week.deadline;
  return pastDue
    ? { label: 'Overdue', tone: 'bad', pastDue: true }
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
      <div className="student-materials-heading">Lab materials</div>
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
            Download all
          </DownloadButton>
        </>
      )}
    </div>
  );
}

/** The file types and numbers the portal accepts, read once for all weeks of the page. */
function usePortalLimits() {
  const uploadConfig = useAcademicResource(`${ACADEMIC_API}/upload-config`).data;
  return useMemo(() => {
    const group = (names, fallback) => {
      const merged = names.flatMap((name) => uploadConfig?.categories?.[name] || []);
      return merged.length > 0 ? merged : fallback;
    };
    return {
      codeExtensions: group(['PROGRAMMING', 'NOTEBOOK', 'ARCHIVE'], FALLBACK_CODE_EXTENSIONS),
      docExtensions: group(['DOCUMENT', 'PRESENTATION', 'SPREADSHEET'], FALLBACK_DOC_EXTENSIONS),
      maxFiles: uploadConfig?.maxFilesPerSubmission || MAX_HANDIN_FILES,
    };
  }, [uploadConfig]);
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
  const rules = weekRules(week, usePortalLimits());
  const now = usePortalTime(week.deadline);
  const canSubmitWindow = week.deadline == null || now <= week.deadline || week.allowLate;
  const missing = [
    week.requireCode && !selectedFiles.some((file) => rules.codeExtensions.includes(getExt(file.name))) && 'a code file',
    week.requirePdf && !selectedFiles.some((file) => getExt(file.name) === '.pdf') && 'a PDF report',
  ].filter(Boolean);
  const tooMany = selectedFiles.length > rules.maxFiles;

  const handleAddFiles = (fileList) => {
    const { accepted: incoming, problem } = checkFiles(Array.from(fileList || []), rules);
    setError(problem);
    setNotice('');
    setSelectedFiles((prev) => {
      const existing = new Set(prev.map(getFileKey));
      const next = [...prev];
      for (const file of incoming) {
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
      <WeekRuleList week={week} limits={rules.summary} />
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
              Choose files
            </button>

            <button
              type="submit"
              className="btn-primary"
              disabled={busy || selectedFiles.length === 0 || missing.length > 0 || tooMany}
            >
              {busy ? 'Submitting…' : week.submitted ? 'Resubmit' : 'Submit assignment'}
            </button>
          </div>

          {selectedFiles.length > 0 && (missing.length > 0 || tooMany) && (
            <p className="academic-muted" role="status">
              {tooMany ? `Choose up to ${rules.maxFiles} ${rules.maxFiles === 1 ? 'file' : 'files'}.` : `Still needed: ${missing.join(' and ')}.`}
            </p>
          )}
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

      {week.submitted && <SubmissionHistory workId={week.id} revision={detailRevision} />}
    </div>
  );
}

function LabWorkspacePage({ lab, weeksResult, onRefreshWeeks }) {
  const [expandedWeekId, setExpandedWeekId] = useState(null);

  return (
    <AcademicLayout
      title={lab.name}
      metaLine={<LabDetails lab={lab} showFaculty />}
      navigation={<Link to="/student/labs">My labs</Link>}
    >
      <Resource result={weeksResult} loadingText={`Loading ${lab.name} assignments…`}>
        {(weeks) => (
          <section aria-labelledby="assignments-title">
            <div className="lab-section-heading">
              <h2 id="assignments-title">Assignments</h2>
              {weeks.length > 0 && <span>{weeks.filter((week) => week.submitted).length} of {weeks.length} submitted</span>}
            </div>
            {!weeks.length ? (
              <div className="lab-empty">
                <LabFolder />
                <p>No assignments yet</p>
              </div>
            ) : (
              <ul className="lab-list">
                {weeks.map((week) => {
                  const status = rowWeekStatus(week);
                  const isExpanded = expandedWeekId === week.id;
                  return (
                    <li key={week.id}>
                      <button
                        type="button"
                        className="lab-week"
                        aria-expanded={isExpanded}
                        onClick={() => setExpandedWeekId(isExpanded ? null : week.id)}
                      >
                        <span className="lab-week-number">Week {week.week}</span>
                        <span className="lab-week-heading">
                          {week.title || 'Lab assignment'}
                          {week.deadline != null && <small>Due {istTime(week.deadline)} IST</small>}
                        </span>
                        <span className={`lab-week-status ${status.tone}`}>{status.label}</span>
                        <Chevron open={isExpanded} />
                      </button>
                      {isExpanded && (
                        <ExpandableWeekPanel week={week} onSubmitted={onRefreshWeeks} />
                      )}
                    </li>
                  );
                })}
              </ul>
            )}
          </section>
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
          <strong>{title}</strong>
          <p className="academic-muted" style={{ margin: '0.15rem 0 0', fontSize: '0.8rem' }}>
            {hint}
          </p>
        </div>

        <div className="student-file-actions">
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
        <div className="student-drop-hint">
          Drag &amp; drop files here or click <strong>{buttonLabel}</strong>.
        </div>
      ) : (
        <div className="student-file-list" role="list">
          {files.map((file) => {
            const key = getFileKey(file);
            return (
              <div key={key} className="student-file-chip" role="listitem">
                <div className="student-file-chip-meta">
                  <span className="student-file-chip-ext">{getExt(file.name).replace('.', '').toUpperCase() || 'FILE'}</span>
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
  const { codeExtensions, docExtensions, maxFiles: maxHandinFiles, maxBytes, summary: limits } = weekRules(week, usePortalLimits());
  const tooLarge = (file) => maxBytes != null && file.size > maxBytes;

  usePortalTime(week.deadline);
  const status = weekStatus(week);
  const pastDue = week.deadline != null && portalNow() > week.deadline;
  const canSubmitWindow = !pastDue || Boolean(week.allowLate);
  const needsCode = Boolean(week.requireCode);
  const needsPdf = Boolean(week.requirePdf);

  const hasPdfAttached = pdfFiles.some((f) => getExt(f.name) === '.pdf');
  const totalFiles = codeFiles.length + pdfFiles.length;
  const meetsRequirements =
    totalFiles > 0 &&
    totalFiles <= maxHandinFiles &&
    (!needsCode || codeFiles.length > 0) &&
    (!needsPdf || hasPdfAttached);

  const addCodeFiles = (incoming) => {
    setCodeError('');
    setError('');
    const accepted = [];
    const rejected = [];

    incoming.forEach((file) => {
      const ext = getExt(file.name);
      if (codeExtensions.includes(ext) && !tooLarge(file)) accepted.push(file);
      else rejected.push(file.name);
    });

    if (incoming.some(tooLarge)) {
      setCodeError(`Too large for this week: ${incoming.filter(tooLarge).map((f) => f.name).join(', ')}. Each file can be up to ${week.maxFileMb} MB.`);
    } else if (rejected.length > 0) {
      setCodeError(`Unsupported code/notebook file(s): ${rejected.join(', ')}. Allowed: ${codeExtensions.join(', ')}`);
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
      if (docExtensions.includes(ext) && !tooLarge(file)) accepted.push(file);
      else rejected.push(file.name);
    });

    if (incoming.some(tooLarge)) {
      setPdfError(`Too large for this week: ${incoming.filter(tooLarge).map((f) => f.name).join(', ')}. Each file can be up to ${week.maxFileMb} MB.`);
    } else if (rejected.length > 0) {
      setPdfError(`Unsupported document/office file(s): ${rejected.join(', ')}. Allowed: ${docExtensions.join(', ')}`);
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
      metaLine={<LabDetails lab={lab} />}
      actions={(
        <div className="student-header-status-group">
          <span className={`student-header-deadline ${pastDue && !week.submitted ? 'overdue' : ''}`}>
            {week.deadline != null ? `Due ${istTime(week.deadline)} IST` : 'Open submission'}
          </span>
          <Status dot tone={status.tone}>{status.label}</Status>
        </div>
      )}
      navigation={<Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>}
    >
      <div className="student-academics-stack">
        {/* Section 1: Instructions */}
        <Panel title="Instructions">
          <div className="academic-panel-body academic-detail">
            <p className="academic-instructions">
              {week.instructions?.trim() || 'Follow the lab manual guidelines and submit your solution before the deadline.'}
            </p>
            <WeekRuleList week={week} limits={limits} />
          </div>
        </Panel>

        {/* Section 2: Lab Materials */}
        <LabMaterialsSection
          week={week}
          resources={resources}
          loading={Boolean(resourcesResult.loading)}
        />

        {/* Sections 3, 4 & 5: Code Upload + PDF Upload + Submission */}
        <Panel title={week.submitted ? 'Resubmit' : 'Submit assignment'}>
          <div className="academic-panel-body academic-detail">
            <Notice>{notice}</Notice>
            <Notice error>{error}</Notice>

            {canSubmitWindow ? (
              <form className="academic-detail" onSubmit={handleSubmit}>
                {/* Section 3: Code / Notebook / Archive Upload */}
                <MultiFileUploadSection
                  title="Code & Notebook Upload"
                  buttonLabel="+ Add Code / Notebook Files"
                  hint={week.allowedExtensions
                    ? `Allowed this week: ${codeExtensions.join(', ') || 'no code files'}.`
                    : 'Supports programming files (.c, .cpp, .h, .hpp, .java, .py, .js, .ts, .sql, .html, .css), Jupyter notebooks (.ipynb), and .zip archives.'}
                  required={needsCode}
                  accept={codeExtensions.join(',')}
                  files={codeFiles}
                  onAddFiles={addCodeFiles}
                  onRemoveFile={(key) => setCodeFiles((prev) => prev.filter((f) => getFileKey(f) !== key))}
                  disabled={busy}
                  errorText={codeError}
                />

                {/* Section 4: PDF & Documents / Presentations / Spreadsheets Upload */}
                <MultiFileUploadSection
                  title="Reports & Documents Upload"
                  buttonLabel="+ Add Report / Document Files"
                  hint={week.allowedExtensions ? `Allowed this week: ${docExtensions.join(', ') || 'no documents'}.` : needsPdf
                    ? 'At least one .pdf report is required. Also supports .doc, .docx, .txt, .md, .ppt, .pptx, .xls, .xlsx, and .csv.'
                    : 'Supports .pdf, .doc, .docx, .txt, .md, .ppt, .pptx, .xls, .xlsx, and .csv.'}
                  required={needsPdf}
                  accept={docExtensions.join(',')}
                  files={pdfFiles}
                  onAddFiles={addPdfFiles}
                  onRemoveFile={(key) => setPdfFiles((prev) => prev.filter((f) => getFileKey(f) !== key))}
                  disabled={busy}
                  errorText={pdfError}
                />

                {needsPdf && pdfFiles.length > 0 && !hasPdfAttached && (
                  <Notice error>This week requires at least one .pdf report file in addition to other documents.</Notice>
                )}

                {/* Section 5: Submission Summary & Action */}
                <div className="student-submission-summary">
                  <div className="student-submission-counts">
                    <span>Code / Notebook files: <strong>{codeFiles.length}</strong></span>
                    <span>Report / Document files: <strong>{pdfFiles.length}</strong></span>
                    <span>Total selected: <strong>{totalFiles}</strong>{totalFiles > maxHandinFiles ? ` (max ${maxHandinFiles})` : ''}</span>
                  </div>

                  <button
                    type="submit"
                    className="btn-admin-add-user student-submit-cta"
                    disabled={busy || !meetsRequirements}
                  >
                    {busy ? 'Submitting…' : week.submitted ? 'Resubmit' : 'Submit assignment'}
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
      <AcademicLayout title="My labs">
        <VerifyInstitutionalEmail onVerified={() => setRevision((value) => value + 1)} />
      </AcademicLayout>
    );
  }

  const allLabs = Array.isArray(labsResult.data) ? labsResult.data : [];
  const labs = allLabs.filter((item) => item.id != null);
  // Level 1: /student/labs
  if (!labId) {
    if (labsResult.loading || labsResult.error) {
      return (
        <AcademicLayout title="My labs">
          <Resource result={labsResult} loadingText="Loading your assigned labs…">{() => null}</Resource>
        </AcademicLayout>
      );
    }
    return <AssignedLabsDashboard labs={labs} />;
  }

  // Wait for labs to resolve for Level 2 or Level 3
  if (labsResult.loading || labsResult.error) {
    return (
      <AcademicLayout
        title="Assigned lab"
        navigation={<Link to="/student/labs">My labs</Link>}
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
        title="Lab not found"
        navigation={<Link to="/student/labs">My labs</Link>}
      >
        <Panel>
          <div className="academic-panel-body academic-detail">
            <p className="academic-state error">
              The requested lab does not exist or is not assigned to your account.
            </p>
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
        title="Assignment not found"
        navigation={<Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>}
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
        metaLine={<LabDetails lab={lab} />}
        navigation={<Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>}
      >
        <Resource result={weeksResult} loadingText="Loading assignment details…">{() => null}</Resource>
      </AcademicLayout>
    );
  }

  const week = (Array.isArray(weeksResult.data) ? weeksResult.data : []).find((w) => w.id === parsedWeekId);
  if (!week) {
    return (
      <AcademicLayout
        title="Assignment not found"
        metaLine={<LabDetails lab={lab} />}
        navigation={<Link to={`/student/labs/${lab.id}`}>{lab.name}</Link>}
      >
        <Panel>
          <div className="academic-panel-body academic-detail">
            <p className="academic-state error">
              The requested weekly assignment does not exist or is not assigned to you.
            </p>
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
