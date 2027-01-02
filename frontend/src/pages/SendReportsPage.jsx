import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import Navbar from '../components/Navbar';
import Pagination from '../components/admin/Pagination';
import { Notice, Resource, formatSectionLabel, istTime, sessionLabel, useAcademicResource } from '../components/academics/AcademicUI';
import { academicData, sendAcademic } from '../services/academicsService';
import { authService } from '../services/authService';
import '../styles/send-reports.css';

const API = '/api/email';
const PAGE_SIZE = 20;
const count = (number, word) => `${number} ${word}${number === 1 ? '' : 's'}`;
const className = (lab) => formatSectionLabel(lab.section, lab.branch);
const termOf = (lab) => `${lab.sessionYear}-${lab.semester}`;
const termLabel = (lab) => `${sessionLabel(lab.sessionYear)}, semester ${lab.semester}`;
const unique = (values) => [...new Set(values)].sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));

/** A window over the page. Escape and the browser's back button of a phone close it. */
function Dialog({ title, onClose, wide, children }) {
  const element = useRef(null);
  useEffect(() => {
    const dialog = element.current;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog ref={element} className={`send-dialog${wide ? ' wide' : ''}`} aria-labelledby="send-dialog-title"
      onCancel={(event) => { event.preventDefault(); onClose(); }}>
      <h2 id="send-dialog-title">{title}</h2>
      {children}
    </dialog>
  );
}

function MailPreview({ workId, student, onClose }) {
  const result = useAcademicResource(`${API}/lab-reports/${workId}/${encodeURIComponent(student.studentId)}`);
  return (
    <Dialog title={`Mail to ${student.name}`} onClose={onClose} wide>
      <Resource result={result} loadingText="Loading the mail…">
        {(mail) => (
          <>
            <p className="send-soft">{mail.subject}<br />Attached file: {mail.attachment}</p>
            {/* No scripts, forms or links of the report can reach the portal. */}
            <iframe title="Mail as the student sees it" sandbox="" srcDoc={mail.html} />
          </>
        )}
      </Resource>
      <div className="send-dialog-actions"><button type="button" className="btn-secondary" onClick={onClose}>Close</button></div>
    </Dialog>
  );
}

/** Teachers pick one of their own classes. */
function ClassCards({ labs, chosen, onChoose }) {
  const newest = labs.length ? termOf(labs[0]) : '';
  return (
    <div className="send-classes" role="group" aria-label="Your classes">
      {labs.map((lab) => (
        <button type="button" key={lab.labId} className="send-class" aria-pressed={chosen?.labId === lab.labId}
          disabled={!lab.weeks.length} onClick={() => onChoose(lab)}>
          <strong>{className(lab)}</strong>
          <span>{lab.subject}, {lab.year}</span>
          {termOf(lab) !== newest && <span>{termLabel(lab)}</span>}
          <small>{lab.weeks.length ? `${count(lab.weeks.length, 'week')} evaluated` : 'Nothing evaluated yet'}</small>
        </button>
      ))}
    </div>
  );
}

/** Administrators narrow the classes down. A step with only one possible answer is filled in. */
function ClassFilters({ labs, chosen, onChoose }) {
  const [picked, setPicked] = useState({});
  const steps = [
    { key: 'term', label: 'Term', value: termOf, show: termLabel },
    { key: 'year', label: 'Year', value: (lab) => lab.year },
    { key: 'branch', label: 'Branch', value: (lab) => lab.branch },
    { key: 'section', label: 'Class', value: className },
    { key: 'subject', label: 'Subject', value: (lab) => lab.subject },
  ];
  let left = labs;
  let open = true;
  const fields = steps.map((step) => {
    const options = open ? unique(left.map(step.value)) : [];
    if (step.key === 'term') options.reverse();
    const value = options.includes(picked[step.key]) ? picked[step.key] : options.length === 1 || step.key === 'term' ? options[0] ?? '' : '';
    if (value) left = left.filter((lab) => step.value(lab) === value);
    else open = false;
    return { ...step, options: options.map((option) => [option, step.show ? step.show(left.find((lab) => step.value(lab) === option) ?? labs.find((lab) => step.value(lab) === option)) : option]), value };
  }).filter((field) => field.key !== 'term' || field.options.length > 1);
  const found = open && left.length === 1 ? left[0] : null;
  useEffect(() => { if (found?.labId !== chosen?.labId) onChoose(found); });
  return (
    <div className="send-filters">
      {fields.map((field) => (
        <label key={field.key}>
          <span>{field.label}</span>
          <select className="form-select" value={field.value} disabled={!field.options.length}
            onChange={(event) => setPicked({ ...picked, [field.key]: event.target.value })}>
            {!field.value && <option value="">Choose</option>}
            {field.options.map(([value, text]) => <option key={value} value={value}>{text}</option>)}
          </select>
        </label>
      ))}
    </div>
  );
}

const MAIL = {
  SENT: (student) => <span className="send-state sent">Sent {istTime(student.mailMs)}</span>,
  WAITING: () => <span className="send-state waiting">Sending…</span>,
  FAILED: (student) => <span className="send-state failed">Failed: {student.mailError || 'the mail could not be sent.'}</span>,
};

function Students({ week, leftToday, connected, reload }) {
  const sendable = useMemo(() => week.students.filter((student) => !student.problem && student.mail !== 'WAITING'), [week]);
  const notSent = sendable.filter((student) => student.mail !== 'SENT');
  const [selected, setSelected] = useState(() => new Set(notSent.map((student) => student.studentId)));
  const [search, setSearch] = useState('');
  const [message, setMessage] = useState('');
  const [preview, setPreview] = useState(null);
  const [asking, setAsking] = useState(false);
  const [batch, setBatch] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const chosen = sendable.filter((student) => selected.has(student.studentId));
  const again = chosen.filter((student) => student.mail === 'SENT').length;
  const unchecked = chosen.filter((student) => !student.checked).length;
  const term = search.trim().toLowerCase();
  const shown = term ? week.students.filter((student) => `${student.studentId} ${student.name}`.toLowerCase().includes(term)) : week.students;
  const sending = Boolean(batch?.pendingCount);
  const waiting = sending || week.students.some((student) => student.mail === 'WAITING');

  // Sending goes on in the portal, also when this page is closed.
  useEffect(() => {
    if (!waiting) return undefined;
    const timer = setInterval(async () => {
      if (batch) await academicData(`${API}/batches/${batch.id}`).then(setBatch).catch(() => {}); // asked again at the next tick
      reload();
    }, 2000);
    return () => clearInterval(timer);
  }, [waiting, batch?.id, reload]); // eslint-disable-line react-hooks/exhaustive-deps

  const choose = (students) => setSelected(new Set(students.map((student) => student.studentId)));
  const toggle = (id) => setSelected((old) => { const next = new Set(old); if (!next.delete(id)) next.add(id); return next; });

  async function run(task) {
    setBusy(true);
    setError('');
    try {
      setBatch(await task());
      setSelected(new Set());
      setMessage('');
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
      setAsking(false);
      reload();
    }
  }
  const send = () => run(() => sendAcademic(`${API}/lab-reports/${week.workId}`,
    { studentIds: chosen.map((student) => student.studentId), message, again: again > 0 }));
  const retry = () => run(() => sendAcademic(`${API}/batches/${batch.id}/retry`));

  return (
    <section className="send-card" aria-label="Students">
      <div className="send-list-head">
        <h2>{count(week.students.length, 'student')}</h2>
        <input type="search" className="form-input" placeholder="Find a student" aria-label="Find a student" value={search}
          onChange={(event) => setSearch(event.target.value)} />
        <div className="send-pick" role="group" aria-label="Select students">
          <button type="button" onClick={() => choose(notSent)}>Not sent ({notSent.length})</button>
          <button type="button" onClick={() => choose(sendable)}>All ({sendable.length})</button>
          <button type="button" onClick={() => choose([])}>None</button>
        </div>
      </div>

      <ul className="send-students">
        {shown.map((student) => (
          <li key={student.studentId} className={student.problem ? 'blocked' : undefined}>
            <label>
              <input type="checkbox" checked={selected.has(student.studentId) && !student.problem} disabled={Boolean(student.problem) || student.mail === 'WAITING'}
                onChange={() => toggle(student.studentId)} />
              <span><strong>{student.name}</strong><small>{student.studentId}</small></span>
            </label>
            {student.problem ? <span className="send-soft send-problem">{student.problem}</span> : (
              <>
                <span className="send-marks">{student.marks || 'In the report'}
                  <small className={student.checked ? 'checked' : undefined}>{student.checked ? 'Checked by teacher' : 'Not checked yet'}</small></span>
                {MAIL[student.mail]?.(student) ?? <span className="send-state">Not sent</span>}
                <button type="button" className="send-link" onClick={() => setPreview(student)} aria-label={`View the mail to ${student.name}`}>View</button>
              </>
            )}
          </li>
        ))}
        {!shown.length && <li className="send-soft">No student was found.</li>}
      </ul>

      <label className="send-message">
        <span>Message to the students (optional)</span>
        <textarea className="form-input" rows={2} maxLength={2000} value={message} onChange={(event) => setMessage(event.target.value)} />
      </label>

      {error && <Notice error>{error}</Notice>}
      {batch && (
        <div className={`send-progress${batch.failedCount ? ' failed' : ''}`} role="status">
          <span>{sending ? `Sending ${batch.sentCount + batch.failedCount} of ${batch.totalRecipients}. You can leave this page.`
            : batch.failedCount ? `${batch.sentCount} sent, ${batch.failedCount} failed.` : `${count(batch.sentCount, 'report')} sent.`}</span>
          <progress max={batch.totalRecipients} value={batch.sentCount + batch.failedCount} aria-label="Sent mails" />
          {!sending && batch.failedCount > 0 && <button type="button" className="btn-secondary" disabled={busy} onClick={retry}>Try the failed ones again</button>}
        </div>
      )}
      <footer className="send-bar">
        <span>{count(chosen.length, 'student')} selected<small>You can send {leftToday} more mails today.</small></span>
        <button type="button" className="btn-primary" disabled={!chosen.length || busy || sending || !connected || chosen.length > leftToday}
          onClick={() => setAsking(true)}>Send {count(chosen.length, 'report')}</button>
      </footer>

      {asking && (
        <Dialog title={`Send ${count(chosen.length, 'report')}?`} onClose={() => setAsking(false)}>
          <p><strong>{className(week)}, {week.subject}, week {week.week}</strong></p>
          {unchecked > 0 && <p>A teacher has not checked {unchecked === chosen.length ? 'these marks' : `${unchecked} of these marks`} yet. The mail tells the students that the marks are not final.</p>}
          {again > 0 && <p>{count(again, 'student')} got this report before and will get it again.</p>}
          <div className="send-dialog-actions">
            <button type="button" className="btn-secondary" disabled={busy} onClick={() => setAsking(false)}>Cancel</button>
            <button type="button" className="btn-primary" disabled={busy} onClick={send}>{busy ? 'Sending…' : 'Send now'}</button>
          </div>
        </Dialog>
      )}
      {preview && <MailPreview workId={week.workId} student={preview} onClose={() => setPreview(null)} />}
    </section>
  );
}

function Send({ admin, connected }) {
  const [revision, setRevision] = useState(0);
  const [lab, setLab] = useState(null);
  const [workId, setWorkId] = useState(null);
  const classes = useAcademicResource(`${API}/lab-reports`, revision);
  const students = useAcademicResource(workId && `${API}/lab-reports/${workId}`, revision);
  const reload = useMemo(() => () => setRevision((old) => old + 1), []);
  const current = classes.data?.find((one) => one.labId === lab?.labId);

  function chooseLab(next) {
    setLab(next);
    setWorkId(next?.weeks.length === 1 ? next.weeks[0].workId : null);
  }

  return (
    <Resource result={classes} loadingText="Loading the classes…">
      {(labs) => !labs.length ? (
        <p className="send-card send-empty">{admin ? 'No class has an evaluated week yet.' : 'No class is assigned to you yet. Ask an administrator.'}</p>
      ) : (
        <>
          <section className="send-card" aria-label="Class and week">
            <h2>{admin ? 'Choose a class' : 'Your classes'}</h2>
            {admin ? <ClassFilters labs={labs} chosen={lab} onChoose={chooseLab} /> : <ClassCards labs={labs} chosen={lab} onChoose={chooseLab} />}
            {current && (
              <>
                <h2>Evaluated weeks</h2>
                <div className="send-weeks" role="group" aria-label="Evaluated weeks">
                  {current.weeks.map((week) => (
                    <button type="button" key={week.workId} className="send-week" aria-pressed={workId === week.workId} onClick={() => setWorkId(week.workId)}>
                      <strong>Week {week.week}</strong><small>{week.sent} of {week.ready} sent</small>
                    </button>
                  ))}
                </div>
              </>
            )}
          </section>
          {workId && (
            <Resource result={students} loadingText="Loading the students…">
              {(data) => <Students key={data.week.workId} week={data.week} leftToday={data.leftToday} connected={connected} reload={reload} />}
            </Resource>
          )}
        </>
      )}
    </Resource>
  );
}

const STATES = { SENT: ['sent', 'Sent'], FAILED: ['failed', 'Failed'] };

function SentMails() {
  const [page, setPage] = useState(1);
  const [typed, setTyped] = useState('');
  const [query, setQuery] = useState('');
  const [failedOnly, setFailedOnly] = useState(false);
  const [revision, setRevision] = useState(0);
  const [problem, setProblem] = useState('');
  const [busy, setBusy] = useState(null);
  const result = useAcademicResource(`${API}/history?${new URLSearchParams({ page: page - 1, size: PAGE_SIZE, failedOnly, query })}`, revision);

  useEffect(() => {
    const timer = setTimeout(() => { setQuery(typed.trim()); setPage(1); }, 300);
    return () => clearTimeout(timer);
  }, [typed]);

  async function retry(item) {
    setBusy(item.id);
    setProblem('');
    try { await sendAcademic(`${API}/retry/${item.id}`); } catch (failure) { setProblem(failure.message); }
    setBusy(null);
    setRevision((old) => old + 1);
  }

  return (
    <section className="send-card" aria-label="Sent mails">
      <div className="send-list-head">
        <input type="search" className="form-input" placeholder="Find a student" aria-label="Find a student" value={typed} onChange={(event) => setTyped(event.target.value)} />
        <label className="send-check"><input type="checkbox" checked={failedOnly} onChange={(event) => { setFailedOnly(event.target.checked); setPage(1); }} /> Only failed mails</label>
      </div>
      {problem && <Notice error>{problem}</Notice>}
      <Resource result={result} loadingText="Loading the mails…">
        {(data) => (
          <>
            <ul className="send-students">
              {data.items.map((item) => {
                const [tone, text] = STATES[item.status] ?? ['waiting', 'Sending…'];
                return (
                  <li key={item.id}>
                    <span className="send-person"><strong>{item.studentName}</strong><small>{item.studentId === 'CUSTOM' ? item.email : item.studentId}</small></span>
                    <span className="send-subject">{(item.subject || '').replace('[RGUKT Lab Portal] ', '')}{item.errorMessage && <small>{item.errorMessage}</small>}</span>
                    <span className={`send-state ${tone}`}>{text}{item.sentAt ? ` ${istTime(new Date(item.sentAt))}` : ''}</span>
                    <span className="send-action">{item.status === 'FAILED' && <button type="button" className="send-link" disabled={busy === item.id} onClick={() => retry(item)}>Try again</button>}</span>
                  </li>
                );
              })}
              {!data.items.length && <li className="send-soft">{query || failedOnly ? 'No mail was found.' : 'No mail was sent yet.'}</li>}
            </ul>
            <Pagination currentPage={page} totalItems={data.totalItems} itemsPerPage={PAGE_SIZE} onPageChange={setPage} />
          </>
        )}
      </Resource>
    </section>
  );
}

/** Reports of evaluated lab work go to the students of one class and week. */
export default function SendReportsPage() {
  const admin = authService.getAuthUser()?.role === 'ADMIN';
  const [tab, setTab] = useState('send');
  const status = useAcademicResource(`${API}/status`);
  const connected = status.data?.configured !== false;
  return (
    <div className="portal-page-container">
      <Navbar />
      <main className="send-reports">
        <header className="send-head">
          <div><h1>Send reports</h1><p>Choose a class and a week, then send each student their report by mail.</p></div>
          <div className="send-tabs" role="tablist" aria-label="Mail">
            {[['send', 'Send'], ['sent', 'Sent mails']].map(([key, label]) => (
              <button type="button" role="tab" key={key} aria-selected={tab === key} onClick={() => setTab(key)}>{label}</button>
            ))}
          </div>
        </header>
        {!connected && <Notice error>Mail is not connected, so nothing can be sent. {admin ? <Link to="/email-reports/more">Open the mail settings</Link> : 'Ask an administrator.'}</Notice>}
        {tab === 'send' ? <Send admin={admin} connected={connected} /> : <SentMails />}
        <p className="send-more"><Link to="/email-reports/more">{admin ? 'Semester 1 reports, ZIP files and mail settings' : 'Semester 1 reports and ZIP files'}</Link></p>
      </main>
    </div>
  );
}
