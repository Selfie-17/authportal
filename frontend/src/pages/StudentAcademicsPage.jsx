import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { API_ENDPOINTS } from '../config/api';
import { authService } from '../services/authService';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import { SubmissionHistory } from '../components/academics/AcademicTracker';
import {
  AcademicLayout, DownloadButton, Field, Notice, Panel, Resource, Status, istTime, labLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

function StudentWeek({ week, onSubmitted }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [revision, setRevision] = useState(0);
  const pastDue = Date.now() > week.deadline;
  const required = [week.requireCode && 'C code (.c)', week.requirePdf && 'PDF report (.pdf)'].filter(Boolean).join(' and ');
  const label = week.submitted ? (week.late ? 'Late' : 'Submitted') : pastDue ? 'Missing' : 'Pending';
  async function submit(event) {
    event.preventDefault();
    const form = event.currentTarget;
    setError('');
    setNotice('');
    setBusy(true);
    try {
      await sendAcademic(`${ACADEMIC_API}/student/weeks/${week.id}/submission`, new FormData(form));
      form.reset();
      setRevision((value) => value + 1);
      setNotice('Work submitted.');
      onSubmitted(week.id);
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <Panel title={`Week ${week.week} · ${week.title}`} actions={
    <Status tone={label === 'Submitted' ? 'good' : label === 'Missing' ? 'bad' : label === 'Late' ? 'warn' : 'neutral'}>{label}</Status>}>
    <div className="academic-panel-body academic-detail">
      <p><strong>Due {istTime(week.deadline)} IST</strong></p>
      <p className="academic-instructions">{week.instructions}</p>
      {week.workbookName && <div><DownloadButton path={`${ACADEMIC_API}/weeks/${week.id}/workbook`}
        filename={week.workbookName}>Download Excel workbook</DownloadButton></div>}
      <p className="academic-muted">Required files: {required}</p>
      <Notice>{notice}</Notice>
      <Notice error>{error}</Notice>
      {(!pastDue || week.allowLate) ? <form className="academic-row" onSubmit={submit}>
        <Field label={pastDue ? 'Attach late work' : 'Attach submission files'}>
          <input type="file" name="files" multiple accept=".c,.pdf" required />
        </Field>
        <button type="submit" className="btn-admin-add-user" disabled={busy}>
          {busy ? 'Uploading…' : week.submitted ? 'Resubmit work' : 'Submit work'}
        </button>
      </form> : <p className="academic-muted">Submissions are closed for this week.</p>}
      {(week.submitted || revision > 0) && <SubmissionHistory workId={week.id} revision={revision} />}
    </div>
  </Panel>;
}

function StudentLab({ lab }) {
  const [revision, setRevision] = useState(0);
  const [selected, setSelected] = useState(null);
  const result = useAcademicResource(`${ACADEMIC_API}/student/labs/${lab.id}/weeks`, revision);
  return <Resource result={result}>{(weeks) => <>
    {weeks.length ? <Panel title={lab.name}>
      <div className="academic-panel-body academic-grid">
        {weeks.map((week) => <button type="button" key={week.id} onClick={() => setSelected(week.id)}
          aria-pressed={selected === week.id} className={`academic-option ${selected === week.id ? 'selected' : ''}`}>
          <strong>Week {week.week} · {week.title}</strong>
          <small>{week.submitted ? (week.late ? 'Submitted late' : 'Submitted') : `Due ${istTime(week.deadline)} IST`}</small>
        </button>)}
      </div>
    </Panel> : <Panel><p className="academic-state">No weekly work has been published for this lab.</p></Panel>}
    {weeks.filter((week) => week.id === selected).map((week) => <StudentWeek key={week.id} week={week} onSubmitted={() => {
      setRevision((value) => value + 1);
    }} />)}
  </>}</Resource>;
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
  return <AcademicLayout title="Assigned Lab Work" description="Download weekly work, submit your files, and read faculty feedback.">
    {result.error?.status === 403 ? <VerifyInstitutionalEmail onVerified={() => setRevision((value) => value + 1)} /> :
      <Resource result={result}>{(all) => {
      const labs = all.filter((lab) => lab.id != null);
      const latest = all[0];
      const active = labs.find((lab) => lab.id === selected);
      return <>
        {latest && <Panel title={latest.studentName}><p className="academic-panel-body academic-muted">
          {latest.studentId} · {labLabel(latest)}
        </p></Panel>}
        {labs.length ? <div className="academic-grid">
          {labs.map((lab) => <Link key={lab.id} to={`?lab=${lab.id}`} aria-current={lab.id === selected ? 'true' : undefined}
            className={`academic-option ${lab.id === selected ? 'selected' : ''}`}>
            <strong>{lab.name}</strong><small>{labLabel(lab)}</small>
          </Link>)}
        </div> : <Panel><p className="academic-state">Your labs will appear here once your section and labs are assigned.</p></Panel>}
        {active && <div className="academic-spacing"><StudentLab key={active.id} lab={active} /></div>}
      </>;
    }}</Resource>}
  </AcademicLayout>;
}
