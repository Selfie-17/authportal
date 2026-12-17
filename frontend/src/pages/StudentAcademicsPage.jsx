import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { API_ENDPOINTS } from '../config/api';
import { authService } from '../services/authService';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import { SubmissionHistory } from '../components/academics/AcademicTracker';
import {
  AcademicLayout, DownloadButton, Field, Notice, Panel, Resource, Status, istTime, labLabel, sessionLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

function weekStatus(week) {
  const pastDue = Date.now() > week.deadline;
  if (week.submitted) {
    return week.late
      ? { label: 'Submitted', tone: 'good', late: true, summary: 'Submitted late' }
      : { label: 'Submitted', tone: 'good', late: false, summary: 'Submitted' };
  }
  return pastDue
    ? { label: 'Overdue', tone: 'bad', late: false, summary: `Was due ${istTime(week.deadline)} IST`, pastDue: true }
    : { label: 'Not Started', tone: 'neutral', late: false, summary: `Due ${istTime(week.deadline)} IST`, pastDue: false };
}

function FileRequirementSlot({ id, label, accept, file, onSelect }) {
  return (
    <label htmlFor={id} className={`student-file-slot ${file ? 'attached' : ''}`}>
      <div className="student-file-slot-head">
        <span className="student-file-slot-label">{label}</span>
        <span className={`student-file-slot-state ${file ? 'attached' : ''}`}>
          {file ? 'Attached' : 'Required'}
        </span>
      </div>
      <div className="student-file-slot-control">
        <input
          id={id}
          type="file"
          accept={accept}
          onChange={(event) => onSelect(event.target.files?.[0] || null)}
        />
        <span className="student-file-slot-btn">{file ? 'Change file' : 'Choose file'}</span>
        <span className={`student-file-slot-name ${file ? 'selected' : ''}`}>
          {file ? file.name : 'No file selected'}
        </span>
      </div>
    </label>
  );
}

function formatResourceSize(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function StudentWeek({ week, onSubmitted }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [revision, setRevision] = useState(0);
  const [codeFile, setCodeFile] = useState(null);
  const [pdfFile, setPdfFile] = useState(null);
  const [extraFiles, setExtraFiles] = useState([]);
  const resourcesResult = useAcademicResource(`${ACADEMIC_API}/weeks/${week.id}/resources`);

  const status = weekStatus(week);
  const pastDue = Date.now() > week.deadline;
  const needsCode = Boolean(week.requireCode);
  const needsPdf = Boolean(week.requirePdf);
  const hasExplicitRequirements = needsCode || needsPdf;
  const readyToSubmit = hasExplicitRequirements
    ? (!needsCode || Boolean(codeFile)) && (!needsPdf || Boolean(pdfFile))
    : extraFiles.length > 0;

  async function submit(event) {
    event.preventDefault();
    if (!readyToSubmit) return;
    const form = event.currentTarget;
    const data = new FormData();
    if (hasExplicitRequirements) {
      if (codeFile) data.append('files', codeFile);
      if (pdfFile) data.append('files', pdfFile);
    } else {
      extraFiles.forEach((file) => data.append('files', file));
    }

    setError('');
    setNotice('');
    setBusy(true);
    try {
      await sendAcademic(`${ACADEMIC_API}/student/weeks/${week.id}/submission`, data);
      form.reset();
      setCodeFile(null);
      setPdfFile(null);
      setExtraFiles([]);
      setRevision((value) => value + 1);
      setNotice('Work submitted.');
      onSubmitted(week.id);
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }

  return (
    <Panel
      className="student-week-detail-panel"
      title={`Week ${week.week} · ${week.title}`}
      actions={(
        <div className="student-header-status-group">
          <span className={`student-header-deadline ${pastDue && !week.submitted ? 'overdue' : ''}`}>
            Due {istTime(week.deadline)} IST
          </span>
          <Status dot tone={status.tone}>{status.label}</Status>
          {status.late && <Status tone="warn">Late</Status>}
        </div>
      )}
    >
      <div className="academic-panel-body academic-detail">
        {week.instructions && (
          <div className="student-section-block">
            <h3 className="student-block-label">Instructions</h3>
            <p className="academic-instructions">{week.instructions}</p>
          </div>
        )}

        {week.workbookName && (
          <div className="student-resource-box">
            <div>
              <span className="student-block-label">Reference Workbook</span>
              <p className="academic-muted">{week.workbookName}</p>
            </div>
            <DownloadButton path={`${ACADEMIC_API}/weeks/${week.id}/workbook`} filename={week.workbookName}>
              Download Excel workbook
            </DownloadButton>
          </div>
        )}

        {Array.isArray(resourcesResult.data) && resourcesResult.data.length > 0 && (
          <div className="student-section-block" aria-label="Lab Resources / Download Materials">
            <h3 className="student-block-label">Lab Resources / Download Materials</h3>
            <div className="academic-stack" style={{ gap: '0.5rem' }}>
              {resourcesResult.data.map((res) => (
                <div key={res.id} className="student-resource-box">
                  <div>
                    <strong>{res.displayName}</strong>
                    <p className="academic-muted" style={{ margin: '0.15rem 0 0' }}>
                      {res.originalFilename} · {res.resourceType} · {formatResourceSize(res.fileSize)}
                    </p>
                  </div>
                  <DownloadButton path={`${ACADEMIC_API}/resources/${res.id}/download`} filename={res.originalFilename}>
                    Download
                  </DownloadButton>
                </div>
              ))}
            </div>
          </div>
        )}

        <Notice>{notice}</Notice>
        <Notice error>{error}</Notice>

        {(!pastDue || week.allowLate) ? (
          <form className="student-upload-box" onSubmit={submit}>
            <div className="student-upload-box-head">
              <div>
                <h3 className="student-upload-title">
                  {pastDue ? 'Upload Late Submission' : week.submitted ? 'Resubmit Lab Files' : 'Upload Lab Files'}
                </h3>
                <p className="student-upload-subtitle">
                  {needsCode && needsPdf
                    ? 'Attach both required files below to enable submission.'
                    : needsCode
                      ? 'Attach your code file to submit.'
                      : needsPdf
                        ? 'Attach your PDF report (.pdf) to submit.'
                        : 'Attach your assignment file(s) below.'}
                </p>
              </div>
            </div>

            {hasExplicitRequirements ? (
              <div className={`student-file-slots ${needsCode && needsPdf ? 'two-col' : ''}`}>
                {needsCode && (
                  <FileRequirementSlot
                    id={`week-${week.id}-code`}
                    label="Code file"
                    accept=".c,.h,.cpp,.py,.java,.js,.html,.css,.sql,.zip"
                    file={codeFile}
                    onSelect={setCodeFile}
                  />
                )}
                {needsPdf && (
                  <FileRequirementSlot
                    id={`week-${week.id}-pdf`}
                    label="PDF report (.pdf)"
                    accept=".pdf"
                    file={pdfFile}
                    onSelect={setPdfFile}
                  />
                )}
              </div>
            ) : (
              <Field label="Attach submission files">
                <input
                  type="file"
                  name="files"
                  multiple
                  accept=".c,.h,.cpp,.py,.java,.js,.html,.css,.sql,.zip,.pdf"
                  required
                  onChange={(event) => setExtraFiles(Array.from(event.target.files || []))}
                />
              </Field>
            )}

            <div className="student-upload-actions">
              <button
                type="submit"
                className="btn-admin-add-user student-submit-cta"
                disabled={busy || !readyToSubmit}
              >
                {busy ? 'Uploading…' : week.submitted ? 'Resubmit work' : 'Submit work'}
              </button>
            </div>
          </form>
        ) : (
          <p className="student-closed-banner">Submissions are closed for this week.</p>
        )}

        {(week.submitted || revision > 0) && <SubmissionHistory workId={week.id} revision={revision} />}
      </div>
    </Panel>
  );
}

function StudentLab({ lab, sidebarTitle }) {
  const [revision, setRevision] = useState(0);
  const [selected, setSelected] = useState(null);
  const result = useAcademicResource(`${ACADEMIC_API}/student/labs/${lab.id}/weeks`, revision);

  return <Resource result={result}>{(weeks) => {
    if (!weeks.length) {
      return <Panel><p className="academic-state">No weekly work has been published for this lab yet.</p></Panel>;
    }
    const activeWeek = weeks.find((week) => week.id === selected) ?? weeks[0];
    return (
      <div className="student-lab-workspace">
        <Panel
          className="student-weeks-sidebar"
          title={sidebarTitle}
          actions={<span className="student-count-pill">{weeks.length} {weeks.length === 1 ? 'Week' : 'Weeks'}</span>}
        >
          <div className="student-week-list" role="list">
            {weeks.map((week) => {
              const isSelected = activeWeek.id === week.id;
              const status = weekStatus(week);
              return (
                <button
                  type="button"
                  key={week.id}
                  onClick={() => setSelected(week.id)}
                  aria-pressed={isSelected}
                  className={`student-week-item ${isSelected ? 'selected' : ''}`}
                >
                  <div className="student-week-item-top">
                    <span className="student-week-badge">Week {week.week}</span>
                    <Status tone={status.tone}>{status.label}</Status>
                  </div>
                  <strong className="student-week-item-title">{week.title}</strong>
                  <small className="student-week-item-due">{status.summary}</small>
                </button>
              );
            })}
          </div>
        </Panel>

        <div className="student-week-pane">
          <StudentWeek
            key={activeWeek.id}
            week={activeWeek}
            onSubmitted={() => setRevision((value) => value + 1)}
          />
        </div>
      </div>
    );
  }}</Resource>;
}

function VerifyInstitutionalEmail({ onVerified }) {
  const [sent, setSent] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const path = `${ACADEMIC_API}/student/email-verification`;
  async function send() {
    setBusy(true); setError('');
    try {
      await sendAcademic(path, {});
      setSent(true);
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  async function confirm(event) {
    event.preventDefault();
    const code = new FormData(event.currentTarget).get('code');
    setBusy(true); setError('');
    try {
      const auth = await sendAcademic(`${path}/confirm`, { code });
      authService.saveAuth(auth);
      onVerified();
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <Panel title="Verify your institutional account">
    <div className="academic-panel-body academic-detail">
      <p>Verify your email to open the roster and work assigned to your section.</p>
      <Notice error>{error}</Notice>
      {sent && <>
        <p className="academic-muted">Check your institutional inbox for the verification code. The code expires in 10 minutes.</p>
        <form className="academic-row" onSubmit={confirm}>
          <Field label="Eight-digit code"><input className="form-input" name="code" inputMode="numeric"
            autoComplete="one-time-code" pattern="[0-9]{8}" maxLength={8} required /></Field>
          <button type="submit" className="btn-admin-add-user" disabled={busy}>Verify email</button>
        </form>
      </>}
      <div className="academic-row">
        <button type="button" className="btn-secondary" disabled={busy} onClick={send}>{sent ? 'Resend code' : 'Send email code'}</button>
        <a className="btn-admin-add-user" href={API_ENDPOINTS.GOOGLE_AUTH}
          onClick={() => sessionStorage.setItem('resume_assigned_labs', 'true')}>Continue with Google</a>
      </div>
    </div>
  </Panel>;
}

export default function StudentAcademicsPage() {
  const [params] = useSearchParams();
  const [revision, setRevision] = useState(0);
  const result = useAcademicResource(`${ACADEMIC_API}/student/labs`, revision);
  const selected = Number(params.get('lab'));
  const latest = Array.isArray(result.data) ? result.data[0] : null;
  const classContext = latest
    ? `${latest.branch} · ${latest.year} · Section ${latest.section} · ${sessionLabel(latest.sessionYear)} · Sem ${latest.semester}`
    : null;

  return (
    <AcademicLayout
      title="Assigned Lab Work"
      metaLine={classContext}
      description="Download weekly work, submit your files, and read faculty feedback."
      navigation={(
        <>
          <Link to="/student">Lab Submission</Link>
          <span aria-hidden="true">›</span>
          <span>Assigned Lab Work</span>
        </>
      )}
    >
      {result.error?.status === 403 ? <VerifyInstitutionalEmail onVerified={() => setRevision((value) => value + 1)} /> :
        <Resource result={result}>{(all) => {
          const labs = all.filter((lab) => lab.id != null);
          const active = labs.find((lab) => lab.id === selected) ?? labs[0];
          if (!labs.length) {
            return <Panel><p className="academic-state">Your labs will appear here once your section and labs are assigned.</p></Panel>;
          }
          return (
            <div className="student-academics-stack">
              {labs.length === 1 ? (
                <div className="student-single-lab-header">
                  <h2>{active.name}</h2>
                  <span className="student-count-pill">{sessionLabel(active.sessionYear)}</span>
                </div>
              ) : (
                <section className="student-labs-section" aria-label="Assigned labs">
                  <div className="student-section-header">
                    <span className="student-section-eyebrow">Assigned Labs</span>
                    <span className="student-count-pill">{labs.length} Labs</span>
                  </div>
                  <div className="student-lab-rows" role="list">
                    {labs.map((lab) => {
                      const isSelected = active?.id === lab.id;
                      return (
                        <Link
                          key={lab.id}
                          to={`?lab=${lab.id}`}
                          aria-current={isSelected ? 'true' : undefined}
                          className={`student-lab-row ${isSelected ? 'selected' : ''}`}
                        >
                          <div className="student-lab-row-info">
                            <strong>{lab.name}</strong>
                            <small>{labLabel(lab)}</small>
                          </div>
                          {isSelected ? <span className="student-active-badge">Selected</span> : <span className="student-lab-row-arrow">Open →</span>}
                        </Link>
                      );
                    })}
                  </div>
                </section>
              )}

              {active && (
                <StudentLab
                  key={active.id}
                  lab={active}
                  sidebarTitle={labs.length === 1 ? 'Weekly Work' : active.name}
                />
              )}
            </div>
          );
        }}</Resource>}
    </AcademicLayout>
  );
}
