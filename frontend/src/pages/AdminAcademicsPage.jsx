import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ACADEMIC_API, ADMIN_ACADEMIC_API, sendAcademic } from '../services/academicsService';
import AcademicTracker from '../components/academics/AcademicTracker';
import StudentExcelImport from '../components/academics/StudentExcelImport';
import Pagination from '../components/admin/Pagination';
import {
  AcademicLayout, AcademicTable, BRANCHES, Field, Notice, Panel, Resource, Status,
  currentTerm, istTime, sessionLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

const TABS = [['analytics', 'Analytics'], ['students', 'Students'], ['labs', 'Lab Assignments']];
const YEAR_LABELS = { PG1: 'MTech Year 1', PG2: 'MTech Year 2' };
const PAGE_SIZE = 15;

function YearField({ years, value, onChange, optional = false, label = 'Year', emptyLabel }) {
  return <Field label={label}><select className="form-select" name="year" value={value} onChange={onChange}
    defaultValue={value === undefined ? '' : undefined} required={!optional}>
    <option value="">{emptyLabel ?? (optional ? 'All years' : 'Choose year')}</option>
    {years.map((year) => <option key={year} value={year}>{YEAR_LABELS[year] ?? year}</option>)}
  </select></Field>;
}

function SectionField({ sections, value, onChange }) {
  return <Field label="Section"><select className="form-select" value={value} onChange={onChange}>
    <option value="">All sections</option>
    {[...new Set(sections.map((section) => section.section))].sort((a, b) => a.localeCompare(b, undefined, { numeric: true }))
      .map((section) => <option key={section}>{section}</option>)}
  </select></Field>;
}

function useCohortFilter() {
  const [year, setYear] = useState('');
  const [section, setSection] = useState('');
  return { year, section, setYear, setSection, matches: (row) => (!year || row.year === year) && (!section || row.section === section) };
}

function CohortFilters({ filter, years, sections, onChange }) {
  return <>
    <YearField years={years} value={filter.year} optional onChange={(event) => {
      filter.setYear(event.target.value); filter.setSection(''); onChange?.();
    }} />
    <SectionField sections={sections.filter((row) => !filter.year || filter.year === row.year)}
      value={filter.section} onChange={(event) => { filter.setSection(event.target.value); onChange?.(); }} />
  </>;
}

function Analytics({ data }) {
  const filter = useCohortFilter();
  const [lab, setLab] = useState('');
  const [tracking, setTracking] = useState(null);
  const cohorts = data.sections.filter(filter.matches);
  const weeks = data.weeks.filter((week) => filter.matches(week) && (!lab || week.labId === Number(lab)));
  const total = (items, key) => items.reduce((sum, item) => sum + Number(item[key] ?? 0), 0);
  const metrics = [
    ['Enrolled students', total(cohorts, 'students')], ['Registered accounts', total(cohorts, 'registered')],
    ['Submitted work', total(weeks, 'submitted')], ['Missing work', total(weeks, 'missing')],
  ];
  return <>
    <Panel title="Filters"><div className="academic-panel-body academic-row">
      <CohortFilters filter={filter} years={data.years} sections={data.sections} onChange={() => { setLab(''); setTracking(null); }} />
      <Field label="Lab"><select className="form-select" value={lab} onChange={(event) => { setLab(event.target.value); setTracking(null); }}>
        <option value="">All labs</option>
        {data.labs.filter(filter.matches).map((item) => <option key={item.id} value={item.id}>
          {item.name} · {item.year} · Section {item.section}
        </option>)}
      </select></Field>
    </div></Panel>
    <div className="academic-grid academic-summary">{metrics.map(([label, value]) => <div className="academic-option" key={label}>
      <small>{label}</small><strong>{value.toLocaleString()}</strong>
    </div>)}</div>
    <Panel title="Sections"><AcademicTable rows={cohorts} columns={[
      ['Year', 'year'], ['Section', 'section'], ['Enrolled', 'students'], ['Registered', 'registered'],
    ]} /></Panel>
    <Panel title="Published work"><AcademicTable rows={weeks} columns={[
      ['Year', 'year'], ['Section', 'section'], ['Lab', 'lab'], ['Week', 'week'],
      ['Title', (week) => <button className="academic-link" onClick={() => setTracking(week.id)}>{week.title}</button>],
      ['Due (IST)', (week) => istTime(week.deadline)], ['Assigned', 'assigned'], ['Submitted', 'submitted'],
      ['Missing', 'missing'], ['Average marks', (week) => week.averageMarks == null ? '—' : `${week.averageMarks}/100`],
    ]} /></Panel>
    {tracking && <AcademicTracker key={tracking} workId={tracking} onClose={() => setTracking(null)} />}
  </>;
}

function StudentDirectory({ base, data, onChanged }) {
  const filter = useCohortFilter();
  const [revision, setRevision] = useState(0);
  const [page, setPage] = useState(1);
  const [query, setQuery] = useState('');
  const [account, setAccount] = useState('');
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const result = useAcademicResource(`${base}/students`, revision);
  function refresh() { setRevision((value) => value + 1); setPage(1); onChanged(); }
  async function enroll(event) {
    event.preventDefault();
    const form = event.currentTarget;
    setError(''); setNotice(''); setBusy(true);
    try {
      await sendAcademic(`${base}/students`, Object.fromEntries(new FormData(form)));
      form.reset();
      setNotice('Student enrolled for this semester.');
      refresh();
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <>
    <Panel title="Enroll a roster student" actions={<Link className="academic-link" to="/admin/students">Manage student records</Link>}>
      <form className="academic-panel-body academic-form" onSubmit={enroll}>
        <div className="academic-row">
          <Field label="Student ID"><input className="form-input" name="studentId" required maxLength={32} /></Field>
          <YearField years={data.years} />
          <Field label="Section"><input className="form-input" name="section" required maxLength={50} /></Field>
          <button type="submit" className="btn-admin-add-user" disabled={busy}>Enroll student</button>
        </div>
        <Notice>{notice}</Notice><Notice error>{error}</Notice>
      </form>
    </Panel>
    <StudentExcelImport base={base} years={data.years} onImported={refresh} />
    <Panel title="Semester roster">
      <div className="academic-panel-body academic-row">
        <Field label="Search"><input className="form-input" placeholder="Name or student ID" value={query}
          onChange={(event) => { setQuery(event.target.value); setPage(1); }} /></Field>
        <CohortFilters filter={filter} years={data.years} sections={data.sections} onChange={() => setPage(1)} />
        <Field label="Account"><select className="form-select" value={account} onChange={(event) => { setAccount(event.target.value); setPage(1); }}>
          <option value="">All accounts</option><option value="registered">Registered</option><option value="pending">Pending</option>
        </select></Field>
      </div>
      <Resource result={result}>{(students) => {
        const matches = students.filter((row) => filter.matches(row) &&
          (!account || Boolean(row.registered) === (account === 'registered')) &&
          `${row.studentId} ${row.name}`.toLowerCase().includes(query.trim().toLowerCase()));
        return <>
          <AcademicTable rows={matches.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE)} empty="No matching students in this semester." columns={[
            ['Student ID', 'studentId'], ['Name', (row) => <>{row.name}<small>{row.email}</small></>],
            ['Year', 'year'], ['Section', 'section'],
            ['Account', (row) => <Status tone={row.registered ? 'good' : 'warn'}>{row.registered ? 'Registered' : 'Pending'}</Status>],
          ]} />
          <Pagination currentPage={page} totalItems={matches.length} itemsPerPage={PAGE_SIZE} onPageChange={setPage} />
        </>;
      }}</Resource>
    </Panel>
  </>;
}

function LabAssignments({ base, data, onChanged }) {
  const faculty = useAcademicResource(`${ADMIN_ACADEMIC_API}/faculty`);
  const filter = useCohortFilter();
  const [selected, setSelected] = useState(null);
  const [tracking, setTracking] = useState(null);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const weeks = useAcademicResource(selected ? `${ACADEMIC_API}/labs/${selected}` : null);

  async function save(event, path, done, method = 'POST') {
    event.preventDefault();
    const form = event.currentTarget;
    const values = Object.fromEntries(new FormData(form));
    if (values.facultyId) values.facultyId = Number(values.facultyId);
    setBusy(true); setError(''); setMessage('');
    try {
      await sendAcademic(path, values, method);
      if (method === 'POST') form.reset();
      setMessage(done);
      onChanged();
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <>
    <Panel title="Add a lab to a section">
      <form className="academic-panel-body academic-row" onSubmit={(event) => save(event, `${base}/labs`, 'Lab created.')}>
        <YearField years={data.years} />
        <Field label="Section"><input className="form-input" name="section" required maxLength={50} /></Field>
        <Field label="Lab name"><input className="form-input" name="labName" required maxLength={120} /></Field>
        <button className="btn-admin-add-user" disabled={busy}>Add lab</button>
      </form>
    </Panel>
    <Notice>{message}</Notice><Notice error>{error}</Notice>
    <Panel title="Lab assignments">
      <div className="academic-panel-body academic-row"><CohortFilters filter={filter} years={data.years}
        sections={data.sections} onChange={() => { setSelected(null); setTracking(null); }} /></div>
      <Resource result={faculty}>{(staff) => <AcademicTable rows={data.labs.filter(filter.matches)} columns={[
        ['Lab', 'name'], ['Year', 'year'], ['Section', 'section'],
        ['Faculty', (lab) => lab.facultyName ?? <Status tone="warn">Unassigned</Status>],
        ['Assign or reassign', (lab) => <form key={lab.facultyId ?? 'none'} className="academic-row"
          onSubmit={(event) => save(event, `${ADMIN_ACADEMIC_API}/labs/${lab.id}/faculty`, 'Faculty assignment saved.', 'PUT')}>
          <select aria-label={`Faculty for ${lab.name}, section ${lab.section}`} name="facultyId" className="form-select"
            required defaultValue={staff.some((person) => person.id === lab.facultyId) ? lab.facultyId : ''}>
            <option value="">Choose faculty</option>
            {staff.map((person) => <option value={person.id} key={person.id}>{person.name} · {person.email}</option>)}
          </select>
          <button className="btn-secondary" disabled={busy}>Save</button>
        </form>],
        ['Work', (lab) => <button className="academic-link" onClick={() => { setSelected(lab.id); setTracking(null); }}>View weeks</button>],
      ]} />}</Resource>
    </Panel>
    <Resource result={weeks}>{({ lab, weeks: labWeeks }) => <Panel title={lab.name}
      actions={<button className="btn-secondary" onClick={() => { setSelected(null); setTracking(null); }}>Close</button>}>
      <AcademicTable rows={labWeeks} empty="No weeks have been created for this lab." columns={[
        ['Week', 'week'], ['Title', 'title'], ['Status', (row) => row.published ? 'Published' : 'Draft'],
        ['Deadline (IST)', (row) => istTime(row.deadline)],
        ['Submissions', (row) => row.published && <button className="academic-link" onClick={() => setTracking(row.id)}>View submissions</button>],
      ]} />
    </Panel>}</Resource>
    {tracking && <AcademicTracker key={tracking} workId={tracking} onClose={() => setTracking(null)} />}
  </>;
}

export default function AdminAcademicsPage() {
  const [params, setParams] = useSearchParams();
  const [revision, setRevision] = useState(0);
  const term = currentTerm();
  const branch = BRANCHES.find(([id]) => id === params.get('branch'));
  const requestedSession = Number(params.get('session'));
  const session = requestedSession >= 2000 && requestedSession <= 2100 ? requestedSession : term.year;
  const semester = Number(params.get('semester'));
  const hasSemester = semester === 1 || semester === 2;
  const tab = TABS.find(([key]) => key === params.get('view'))?.[0] ?? 'analytics';
  const base = branch && hasSemester ? `${ADMIN_ACADEMIC_API}/${session}/${semester}/${encodeURIComponent(branch[0])}` : null;
  const result = useAcademicResource(base, revision);
  const state = (values) => `?${new URLSearchParams(values)}`;
  const branchPath = branch ? state({ branch: branch[0], session }) : '';
  const scope = branch && { branch: branch[0], session, semester };
  const title = branch ? (branch[0] === 'MTECH' ? 'MTech' : branch[0]) : 'Academics';
  const refresh = () => setRevision((value) => value + 1);
  return <AcademicLayout title={title} description={!branch ? 'Choose a branch or program.' : hasSemester
    ? `Academic session ${sessionLabel(session)} · Semester ${semester}` : branch[1]}
    navigation={<><Link to="/admin">Admin Console</Link>{branch && <>
      <span aria-hidden="true">›</span><Link to="/admin/academics">Academics</Link>
      {hasSemester && <><span aria-hidden="true">›</span><Link to={branchPath}>{title} semesters</Link></>}
    </>}</>}>
    {!branch ? <div className="academic-grid">{BRANCHES.map(([id, name]) => <Link key={id} className="academic-option" to={state({ branch: id, session: term.year })}>
      <strong>{id === 'MTECH' ? 'MTech' : id}</strong>{id !== 'MTECH' && <small>{name}</small>}
    </Link>)}</div> : !hasSemester ? <>
      <Panel title="Academic session"><form className="academic-panel-body academic-row" key={session} onSubmit={(event) => {
        event.preventDefault();
        setParams({ branch: branch[0], session: new FormData(event.currentTarget).get('session') });
      }}>
        <Field label="Session start year"><input className="form-input" type="number" name="session" min="2000" max="2100"
          required defaultValue={session} /></Field>
        <button className="btn-secondary">Go to session</button>
      </form></Panel>
      <div className="academic-grid">{[1, 2].map((value) => <Link className="academic-option" key={value}
        to={state({ branch: branch[0], session, semester: value })}>
        <strong>Semester {value} {session === term.year && value === term.semester && <Status tone="good">Current</Status>}</strong>
        <small>{value === 1 ? `1 June – 30 November ${session}` : `1 December ${session} – 31 May ${session + 1}`}</small>
      </Link>)}</div>
    </> : <>
      <nav className="academic-tabs" aria-label="Semester views">{TABS.map(([key, label]) => <Link key={key}
        aria-current={key === tab ? 'page' : undefined} className={`admin-tab-btn ${key === tab ? 'active' : ''}`}
        to={state({ ...scope, view: key })}>{label}</Link>)}</nav>
      <Resource result={result}>{(data) => {
        if (tab === 'students') return <StudentDirectory key={base} base={base} data={data} onChanged={refresh} />;
        if (tab === 'labs') return <LabAssignments key={base} base={base} data={data} onChanged={refresh} />;
        return <Analytics key={base} data={data} />;
      }}</Resource>
    </>}
  </AcademicLayout>;
}
