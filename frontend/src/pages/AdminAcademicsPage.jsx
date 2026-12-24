import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ADMIN_ACADEMIC_API, sendAcademic } from '../services/academicsService';
import AcademicTracker from '../components/academics/AcademicTracker';
import StudentExcelImport from '../components/academics/StudentExcelImport';
import LabAssignments from '../components/academics/LabAssignments';
import AiExportPanel from '../components/academics/AiExportPanel';
import AiEvaluationsWorkspace from '../components/academics/AiEvaluationsWorkspace';
import AdminStatCard from '../components/admin/AdminStatCard';
import Pagination from '../components/admin/Pagination';
import {
  AcademicLayout, AcademicTable, BRANCHES, Field, Notice, Panel, Resource, Status,
  currentTerm, istTime, sessionLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

const TABS = [['analytics', 'Analytics'], ['students', 'Students'], ['labs', 'Lab assignments'], ['ai-export', 'AI evaluations']];
const YEAR_LABELS = { PG1: 'MTech Year 1', PG2: 'MTech Year 2' };
const BRANCH_BADGES = {
  CSE: 'CS', ECE: 'EC', EEE: 'EE', 'CSE AI & ML': 'AI',
  MTECH: 'MT', MECH: 'ME', CIVIL: 'CE', CHEM: 'CH', MME: 'MM',
};
const BRANCH_SUBTITLES = {
  MTECH: 'Master of Technology (Postgraduate)',
};
const PAGE_SIZE = 15;

function StatIcon({ type }) {
  if (type === 'enrolled') {
    return (
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2" />
        <circle cx="9" cy="7" r="4" />
        <path d="M23 21v-2a4 4 0 0 0-3-3.87" />
        <path d="M16 3.13a4 4 0 0 1 0 7.75" />
      </svg>
    );
  }
  if (type === 'registered') {
    return (
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M22 11.08V12a10 10 0 1 1-5.93-9.14" />
        <polyline points="22 4 12 14.01 9 11.01" />
      </svg>
    );
  }
  if (type === 'submitted') {
    return (
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
        <polyline points="14 2 14 8 20 8" />
        <polyline points="9 15 11 17 15 13" />
      </svg>
    );
  }
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <circle cx="12" cy="12" r="10" />
      <line x1="12" y1="8" x2="12" y2="12" />
      <line x1="12" y1="16" x2="12.01" y2="16" />
    </svg>
  );
}

function TabIcon({ tabKey }) {
  if (tabKey === 'students') {
    return (
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2" />
        <circle cx="9" cy="7" r="4" />
      </svg>
    );
  }
  if (tabKey === 'labs') {
    return (
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M10 2v7.31L4.69 16.5A2 2 0 0 0 6.32 19.5h11.36a2 2 0 0 0 1.63-3L14 9.31V2" />
        <line x1="8.5" y1="2" x2="15.5" y2="2" />
      </svg>
    );
  }
  return (
    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <line x1="18" y1="20" x2="18" y2="10" />
      <line x1="12" y1="20" x2="12" y2="4" />
      <line x1="6" y1="20" x2="6" y2="14" />
    </svg>
  );
}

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
  return {
    year,
    section,
    setYear,
    setSection,
    reset: () => { setYear(''); setSection(''); },
    matches: (row) => (!year || row.year === year) && (!section || row.section === section),
  };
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
  const liveSections = data.sections.filter((section) => Number(section.students ?? 0) > 0);
  const activeYears = Array.isArray(data.activeYears) && data.activeYears.length > 0
    ? data.activeYears
    : [...new Set(liveSections.map((section) => section.year))];
  const cohorts = liveSections.filter(filter.matches);
  const weeks = data.weeks.filter((week) => filter.matches(week) && (!lab || week.labId === Number(lab)));
  const total = (items, key) => items.reduce((sum, item) => sum + Number(item[key] ?? 0), 0);
  const hasFilters = Boolean(filter.year || filter.section || lab);

  const enrolledCount = total(cohorts, 'students');
  const registeredCount = total(cohorts, 'registered');
  const submittedCount = total(weeks, 'submitted');
  const missingCount = total(weeks, 'missing');

  return <>
    <Panel
      title="Filters"
      actions={hasFilters && (
        <button
          type="button"
          className="btn-secondary"
          onClick={() => { filter.reset(); setLab(''); setTracking(null); }}
        >
          Clear Filters
        </button>
      )}
    >
      <div className="academic-panel-body academic-filters-grid">
        <CohortFilters filter={filter} years={activeYears} sections={liveSections} onChange={() => { setLab(''); setTracking(null); }} />
        <Field label="Lab"><select className="form-select" value={lab} onChange={(event) => { setLab(event.target.value); setTracking(null); }}>
          <option value="">All labs</option>
          {data.labs.filter(filter.matches).map((item) => <option key={item.id} value={item.id}>
            {item.name} · {item.year} · {item.section}
          </option>)}
        </select></Field>
      </div>
    </Panel>

    <div className="admin-stats-grid academic-stats-grid">
      <AdminStatCard
        icon={<StatIcon type="enrolled" />}
        label="Enrolled Students"
        value={enrolledCount.toLocaleString()}
        accentColor="#2356c4"
      />
      <AdminStatCard
        icon={<StatIcon type="registered" />}
        label="Registered Accounts"
        value={registeredCount.toLocaleString()}
        accentColor="#10b981"
      />
      <AdminStatCard
        icon={<StatIcon type="submitted" />}
        label="Submitted Work"
        value={submittedCount.toLocaleString()}
        accentColor="#5387e7"
      />
      <AdminStatCard
        icon={<StatIcon type="missing" />}
        label="Missing Work"
        value={missingCount.toLocaleString()}
        accentColor={missingCount > 0 ? '#ef4444' : '#f59e0b'}
      />
    </div>

    <Panel
      title="Sections"
      badge={`${cohorts.length} ${cohorts.length === 1 ? 'section' : 'sections'}`}
    >
      <AcademicTable
        compact
        rows={cohorts}
        empty="No sections match the selected filters."
        columns={[
          ['Year', (row) => <span className="academic-mono-tag">{row.year}</span>],
          ['Section', (row) => <strong>{row.section}</strong>],
          ['Enrolled', (row) => <span className="academic-num">{Number(row.students ?? 0).toLocaleString()}</span>],
          ['Registered', (row) => <span className="academic-num">{Number(row.registered ?? 0).toLocaleString()}</span>],
        ]}
      />
    </Panel>

    <Panel
      title="Published work"
      badge={`${weeks.length} ${weeks.length === 1 ? 'week' : 'weeks'}`}
    >
      <AcademicTable
        rows={weeks}
        empty="No weekly assignments published for this selection."
        columns={[
          ['Year', 'year'],
          ['Section', 'section'],
          ['Lab', (week) => <strong>{week.lab}</strong>],
          ['Week', (week) => <span className="academic-mono-tag">W{week.week}</span>],
          ['Title', (week) => <button type="button" className="academic-link" onClick={() => setTracking(week.id)}>{week.title}</button>],
          ['Due (IST)', (week) => istTime(week.deadline)],
          ['Assigned', (week) => <span className="academic-num">{week.assigned}</span>],
          ['Submitted', (week) => <span className="academic-num">{week.submitted}</span>],
          ['Missing', (week) => <span className="academic-num">{week.missing}</span>],
          ['Average marks', (week) => week.averageMarks == null ? '—' : <strong>{week.averageMarks}/100</strong>],
        ]}
      />
    </Panel>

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
  const liveSections = data.sections.filter((section) => Number(section.students ?? 0) > 0);
  const activeYears = Array.isArray(data.activeYears) && data.activeYears.length > 0
    ? data.activeYears
    : [...new Set(liveSections.map((section) => section.year))];
  const result = useAcademicResource(`${base}/students`, revision);
  const hasFilters = Boolean(query.trim() || filter.year || filter.section || account);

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
    <details className="enrollment-tools">
      <summary>Enroll or import students</summary>
      <Panel
        title="Enroll a roster student"
        actions={<Link className="btn-secondary" to="/admin/students">Manage student records</Link>}
      >
        <form className="academic-panel-body academic-form" onSubmit={enroll}>
          <div className="academic-row">
            <Field label="Student ID"><input className="form-input" name="studentId" required maxLength={32} placeholder="e.g. N210001" /></Field>
            <YearField years={data.years} />
            <Field label="Section"><input className="form-input" name="section" required maxLength={50} placeholder="e.g. 1" /></Field>
            <button type="submit" className="btn-admin-add-user" disabled={busy}>{busy ? 'Enrolling…' : 'Enroll student'}</button>
          </div>
          <Notice>{notice}</Notice><Notice error>{error}</Notice>
        </form>
      </Panel>

      <StudentExcelImport base={base} years={data.years} onImported={refresh} />
    </details>

    <Panel
      title="Semester roster"
      badge={Array.isArray(result.data) ? `${result.data.length.toLocaleString()} students` : null}
      actions={hasFilters && (
        <button
          type="button"
          className="btn-secondary"
          onClick={() => { setQuery(''); filter.reset(); setAccount(''); setPage(1); }}
        >
          Clear Filters
        </button>
      )}
    >
      <div className="admin-filters-bar academic-filters-bar">
        <div className="admin-search-wrapper academic-search-flex">
          <svg className="search-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
            <circle cx="10" cy="10" r="7" /><path d="m15 15 6 6" />
          </svg>
          <input
            type="text"
            className="admin-search-input"
            aria-label="Find a student" placeholder="Name or student ID"
            value={query}
            onChange={(event) => { setQuery(event.target.value); setPage(1); }}
          />
          {query && (
            <button
              type="button"
              className="btn-clear-search"
              onClick={() => { setQuery(''); setPage(1); }}
              title="Clear search text"
              aria-label="Clear search"
            >
              ✕
            </button>
          )}
        </div>
        <div className="academic-inline-filters">
          <CohortFilters filter={filter} years={activeYears} sections={liveSections} onChange={() => setPage(1)} />
          <Field label="Account"><select className="form-select" value={account} onChange={(event) => { setAccount(event.target.value); setPage(1); }}>
            <option value="">All accounts</option><option value="registered">Registered</option><option value="pending">Pending</option>
          </select></Field>
        </div>
      </div>

      <Resource result={result} loadingText="Loading semester roster…">{(students) => {
        const matches = students.filter((row) => filter.matches(row) &&
          (!account || Boolean(row.registered) === (account === 'registered')) &&
          `${row.studentId} ${row.name}`.toLowerCase().includes(query.trim().toLowerCase()));
        return <>
          <AcademicTable
            rows={matches.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE)}
            empty="No matching students in this semester."
            columns={[
              ['Student ID', (row) => <span className="roster-student-id">{row.studentId}</span>],
              ['Name', (row) => <><strong>{row.name}</strong><small>{row.email}</small></>],
              ['Year', 'year'],
              ['Section', 'section'],
              ['Account', (row) => <Status dot tone={row.registered ? 'good' : 'warn'}>{row.registered ? 'Registered' : 'Pending'}</Status>],
            ]}
          />
          <Pagination currentPage={page} totalItems={matches.length} itemsPerPage={PAGE_SIZE} onPageChange={setPage} />
        </>;
      }}</Resource>
    </Panel>
  </>;
}

export default function AdminAcademicsPage() {
  const [params, setParams] = useSearchParams();
  const [revision, setRevision] = useState(0);
  const term = currentTerm();
  const branchNameMap = new Map(BRANCHES);
  const requestedBranch = params.get('branch');
  const branch = requestedBranch
    ? (BRANCHES.find(([id]) => id === requestedBranch) ?? [requestedBranch, requestedBranch])
    : null;
  const evaluations = params.get('tab') === 'ai-export';
  const activeBranchesResult = useAcademicResource(!branch && !evaluations ? `${ADMIN_ACADEMIC_API}/branches` : null, revision);
  const requestedSession = Number(params.get('session'));
  const session = requestedSession >= 2000 && requestedSession <= 2100 ? requestedSession : term.year;
  const semester = Number(params.get('semester'));
  const hasSemester = semester === 1 || semester === 2;
  const tab = TABS.find(([key]) => key === params.get('view'))?.[0] ?? 'analytics';
  const base = branch && hasSemester ? `${ADMIN_ACADEMIC_API}/${session}/${semester}/${encodeURIComponent(branch[0])}` : null;
  const overviewPath = base && (tab === 'analytics' ? base : `${base}?includeWeeks=false`);
  const result = useAcademicResource(overviewPath, revision);
  const state = (values) => `?${new URLSearchParams(values)}`;
  const branchPath = branch ? state({ branch: branch[0], session }) : '';
  const scope = branch && { branch: branch[0], session, semester };
  const title = branch ? (branch[0] === 'MTECH' ? 'MTech' : branch[0]) : 'Academics';
  const refresh = () => setRevision((value) => value + 1);

  if (evaluations) return (
    <AcademicLayout className="ai-eval-layout"
      navigation={<><Link to="/admin">Admin console</Link><span aria-hidden="true">›</span>AI Evaluations</>}>
      <AiEvaluationsWorkspace key={params.get('workId') || 'default'} initialWorkId={params.get('workId')} />
    </AcademicLayout>
  );

  return (
    <AcademicLayout
      title={title}
      className="admin-academics"
      description={!branch
        ? null
        : hasSemester
          ? `Academic session ${sessionLabel(session)} · Semester ${semester}`
          : BRANCH_SUBTITLES[branch[0]] ?? branch[1]}
      actions={!branch ? (
        <Link className="btn-secondary" to="/admin/students">Student roster</Link>
      ) : hasSemester ? (
        <Link className="btn-secondary" to={branchPath}>Change semester</Link>
      ) : null}
      navigation={(
        <>
          <Link to="/admin">Admin console</Link>
          <span aria-hidden="true">›</span>
          {branch ? <Link to="/admin/academics">Academics</Link> : <span>Academics</span>}
          {branch && (
            <>
              <span aria-hidden="true">›</span>
              {hasSemester ? <Link to={branchPath}>{title}</Link> : <span>{title}</span>}
            </>
          )}
        </>
      )}
    >
      {!branch ? (
        <Resource result={activeBranchesResult} loadingText="Loading active academic branches…">
          {(activeBranches) => (
            <section className="academic-branches-section" aria-labelledby="academic-branches-title">
              <div className="academic-section-bar">
                <h2 id="academic-branches-title">Branches</h2>
                <span className="academic-count-badge">
                  {activeBranches.length} active
                </span>
              </div>
              {activeBranches.length === 0 ? (
                <Panel title="No enrolled branches found">
                  <div className="academic-panel-body academic-detail">
                    <p>No students have been imported or enrolled in any academic branch yet.</p>
                    <div>
                      <Link className="btn-admin-add-user" to="/admin/students">Import Student Roster</Link>
                    </div>
                  </div>
                </Panel>
              ) : (
                <div className="academic-grid academic-branches">
                  {activeBranches.map(({ branch: id, students }) => {
                    const name = branchNameMap.get(id) ?? id;
                    return (
                      <Link key={id} className="academic-branch-card" to={state({ branch: id, session: term.year })}>
                        <span className="academic-branch-icon" aria-hidden="true">{BRANCH_BADGES[id] ?? id.slice(0, 2)}</span>
                        <div className="academic-branch-body">
                          <strong>{id === 'MTECH' ? 'MTech' : id}</strong>
                          <small>{BRANCH_SUBTITLES[id] ?? name} · {Number(students ?? 0).toLocaleString()} {Number(students) === 1 ? 'student' : 'students'}</small>
                        </div>
                        <svg className="academic-branch-arrow" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                          <polyline points="9 18 15 12 9 6" />
                        </svg>
                      </Link>
                    );
                  })}
                </div>
              )}
            </section>
          )}
        </Resource>
      ) : !hasSemester ? (
        <div className="academic-stack">
          <Panel title="Academic session">
            <form className="academic-panel-body academic-row" key={session} onSubmit={(event) => {
              event.preventDefault();
              setParams({ branch: branch[0], session: new FormData(event.currentTarget).get('session') });
            }}>
              <Field label="Session start year"><input className="form-input" type="number" name="session" min="2000" max="2100"
                required defaultValue={session} /></Field>
              <button className="btn-secondary">Go to session</button>
            </form>
          </Panel>

          <section className="academic-branches-section" aria-label="Semesters">
            <div className="academic-section-bar">
              <h2>Semesters · {sessionLabel(session)}</h2>
            </div>
            <div className="academic-grid">
              {[1, 2].map((value) => {
                const isCurrent = session === term.year && value === term.semester;
                return (
                  <Link className={`academic-branch-card ${isCurrent ? 'selected' : ''}`} key={value}
                    to={state({ branch: branch[0], session, semester: value })}>
                    <span className="academic-branch-icon" aria-hidden="true">S{value}</span>
                    <div className="academic-branch-body">
                      <strong>
                        Semester {value} {isCurrent && <Status tone="good">Current</Status>}
                      </strong>
                      <small>{value === 1 ? `1 June – 30 November ${session}` : `1 December ${session} – 31 May ${session + 1}`}</small>
                    </div>
                    <svg className="academic-branch-arrow" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                      <polyline points="9 18 15 12 9 6" />
                    </svg>
                  </Link>
                );
              })}
            </div>
          </section>
        </div>
      ) : (
        <>
          <nav className="admin-tabs-nav academic-admin-tabs" aria-label="Semester views">
            {TABS.map(([key, label]) => (
              <Link
                key={key}
                aria-current={key === tab ? 'page' : undefined}
                className={`admin-tab-btn ${key === tab ? 'active' : ''}`}
                to={state({ ...scope, view: key })}
              >
                <TabIcon tabKey={key} />
                <span>{label}</span>
                {result.data && key === 'analytics' && (
                  <span className="admin-tab-badge">
                    {result.data.sections?.filter((section) => Number(section.students ?? 0) > 0).length ?? 0}
                  </span>
                )}
                {result.data && key === 'labs' && (
                  <span className="admin-tab-badge">{result.data.courses?.length ?? 0}</span>
                )}
              </Link>
            ))}
          </nav>

          <Resource result={result} loadingText={`Loading ${title} semester dashboard…`}>{(data) => {
            if (tab === 'ai-export') return <AiExportPanel key={base} initialScope={scope} />;
            if (tab === 'students') return <StudentDirectory key={base} base={base} data={data} onChanged={refresh} />;
            if (tab === 'labs') return <LabAssignments key={base} base={base} data={data} onChanged={refresh} />;
            return <Analytics key={base} data={data} />;
          }}</Resource>
        </>
      )}
    </AcademicLayout>
  );
}
