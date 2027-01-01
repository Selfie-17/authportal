import React, { lazy, Suspense, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { ACADEMIC_API, academicData } from '../services/academicsService';
import { authService } from '../services/authService';
import { SubmissionHistory } from '../components/academics/AcademicTracker';
import Navbar from '../components/Navbar';
import LabWeekCard from '../components/teacher/LabWeekCard';
import SubmittedFiles from '../components/files/SubmittedFiles';
import { useBackgroundTick } from '../utils/useBackgroundTick';
import Pagination from '../components/admin/Pagination';
import {
  AcademicLayout,
  Field,
  Notice,
  Panel,
  Status,
  formatSectionLabel,
  istTime,
  sessionLabel,
} from '../components/academics/AcademicUI';
import '../styles/academics.css';

const LabReportView = lazy(() => import('../components/teacher/LabReportView'));

const PAGE_SIZE = 25;
const NONE = [];

const STATUS_OPTIONS = [
  ['ALL', 'All statuses'],
  ['SUBMITTED', 'Submitted (All)'],
  ['ON_TIME', 'Submitted (On Time)'],
  ['LATE', 'Late'],
  ['REVIEWED', 'Reviewed'],
  ['AI_DRAFT', 'AI draft to review'],
  ['PENDING', 'Pending'],
];

function uniqueSorted(values, numeric = false) {
  const unique = Array.from(new Set(values.filter((v) => v != null && v !== '')));
  if (numeric) return unique.map(Number).sort((a, b) => b - a);
  return unique.sort((a, b) => String(a).localeCompare(String(b)));
}

function statusBadge(status) {
  switch (status) {
    case 'REVIEWED':
      return <Status dot tone="good">Reviewed</Status>;
    case 'LATE':
      return <Status dot tone="warn">Late</Status>;
    case 'SUBMITTED':
      return <Status dot tone="good">Submitted</Status>;
    default:
      return <Status dot tone="neutral">Pending</Status>;
  }
}

function ChevronIcon({ expanded }) {
  return (
    <svg
      className={`sub-st-chevron${expanded ? ' expanded' : ''}`}
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      {expanded ? <polyline points="18 15 12 9 6 15" /> : <polyline points="6 9 12 15 18 9" />}
    </svg>
  );
}

function TableSkeleton() {
  return (
    <div className="sub-ov-skeleton-wrap" role="status" aria-label="Loading student submissions">
      {[1, 2, 3, 4, 5, 6, 7, 8].map((i) => (
        <div key={i} className="sub-ov-skeleton-row compact" />
      ))}
    </div>
  );
}

export default function SubmissionsOverviewPage() {
  const user = authService.getAuthUser();
  const isAdmin = user?.role === 'ADMIN';
  const isTeacher = user?.role === 'TEACHER';
  const [showFilters, setShowFilters] = useState(false);
  // The dashboard links here with the drafts that wait for the teacher, of every term.
  const linked = useSearchParams()[0].get('status');
  const linkedStatus = STATUS_OPTIONS.some(([value]) => value === linked) ? linked : null;

  const [filters, setFilters] = useState({
    sessionYear: '',
    semester: '',
    branch: '',
    engineeringYear: '',
    section: '',
    facultyId: '',
    labId: '',
    weekNumber: '',
    status: linkedStatus || 'ALL',
    search: '',
  });
  const [searchInput, setSearchInput] = useState('');
  const [page, setPage] = useState(0);
  const [refreshTick, setRefreshTick] = useState(0);
  const [filterOptions, setFilterOptions] = useState(null);

  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [expandedKey, setExpandedKey] = useState(null);
  const [openReport, setOpenReport] = useState(null); // the row whose full report is open; the list keeps its state meanwhile

  const abortRef = useRef(null);
  const loadingRef = useRef(false);
  const tick = useBackgroundTick();
  const shownTick = useRef(tick);

  useEffect(() => {
    const timer = setTimeout(() => {
      setFilters((prev) => {
        if (prev.search === searchInput) return prev;
        setPage(0);
        setExpandedKey(null);
        return { ...prev, search: searchInput };
      });
    }, 300);
    return () => clearTimeout(timer);
  }, [searchInput]);

  // The choices are loaded once and decide the first filter, so the list is requested only once.
  useEffect(() => {
    if (filterOptions) return undefined;
    const controller = new AbortController();
    setLoading(true);
    setError('');
    academicData(`${ACADEMIC_API}/submissions/filters`, { signal: controller.signal })
      .then((options) => {
        const year = options.defaultSessionYear;
        const semester = options.defaultSemester;
        if (!linkedStatus && (options.labs || []).some((l) => Number(l.sessionYear) === Number(year) && Number(l.semester) === Number(semester))) {
          setFilters((prev) => ({ ...prev, sessionYear: String(year), semester: String(semester) }));
        }
        setFilterOptions(options);
      })
      .catch((err) => {
        if (controller.signal.aborted) return;
        setError(err.message || 'Unable to load student submissions.');
        setLoading(false);
      });
    return () => controller.abort();
  }, [filterOptions, refreshTick, filters, linkedStatus]); // after a failure, any change of the filters tries again

  useEffect(() => {
    if (!filterOptions) return undefined;
    // New hand-ins and finished AI evaluations appear by themselves. This stays silent and never disturbs what is open.
    const quiet = shownTick.current !== tick;
    shownTick.current = tick;
    if (quiet && loadingRef.current) return undefined;
    if (abortRef.current) abortRef.current.abort();
    const controller = new AbortController();
    abortRef.current = controller;

    const params = new URLSearchParams();
    if (filters.sessionYear) params.set('sessionYear', filters.sessionYear);
    if (filters.semester) params.set('semester', filters.semester);
    if (filters.branch) params.set('branch', filters.branch);
    if (filters.engineeringYear) params.set('engineeringYear', filters.engineeringYear);
    if (filters.section) params.set('section', filters.section);
    if (isAdmin && filters.facultyId) params.set('facultyId', filters.facultyId);
    if (filters.labId) params.set('labId', filters.labId);
    if (filters.weekNumber) params.set('weekNumber', filters.weekNumber);
    if (filters.status && filters.status !== 'ALL') params.set('status', filters.status);
    if (filters.search.trim()) params.set('search', filters.search.trim());
    params.set('page', String(page));
    params.set('size', String(PAGE_SIZE));
    params.set('options', 'false');

    if (!quiet) {
      loadingRef.current = true;
      setLoading(true);
      setError('');
    }
    academicData(`${ACADEMIC_API}/submissions/students?${params.toString()}`, { signal: controller.signal })
      .then((res) => {
        if (controller.signal.aborted) return;
        setData(res);
      })
      .catch((err) => {
        if (controller.signal.aborted || quiet) return;
        setData(null); // rows of the previous filters must not stand under the new ones
        setError(err.message || 'Unable to load student submissions.');
      })
      .finally(() => {
        if (controller.signal.aborted) return;
        loadingRef.current = false;
        setLoading(false);
      });
    return undefined; // the next request ends this one
  }, [filters, page, refreshTick, isAdmin, filterOptions, tick]);

  useEffect(() => () => abortRef.current?.abort(), []);

  const allLabs = filterOptions?.labs || NONE;
  const allWeeks = filterOptions?.weeks || NONE;
  const facultyOptions = filterOptions?.faculty || NONE;

  const sessionOptions = useMemo(() => uniqueSorted(allLabs.map((l) => l.sessionYear), true), [allLabs]);

  const labsInSession = useMemo(
    () => allLabs.filter((l) => (
      (!filters.sessionYear || String(l.sessionYear) === String(filters.sessionYear))
      && (!filters.semester || String(l.semester) === String(filters.semester))
    )),
    [allLabs, filters.sessionYear, filters.semester],
  );

  const semesterOptions = useMemo(
    () => uniqueSorted(
      allLabs
        .filter((l) => !filters.sessionYear || String(l.sessionYear) === String(filters.sessionYear))
        .map((l) => l.semester),
      true,
    ),
    [allLabs, filters.sessionYear],
  );

  const branchOptions = useMemo(() => uniqueSorted(labsInSession.map((l) => l.branch)), [labsInSession]);
  const labsInBranch = useMemo(
    () => labsInSession.filter((l) => !filters.branch || l.branch === filters.branch),
    [labsInSession, filters.branch],
  );
  const yearOptions = useMemo(() => uniqueSorted(labsInBranch.map((l) => l.engineeringYear)), [labsInBranch]);
  const labsInYear = useMemo(
    () => labsInBranch.filter((l) => !filters.engineeringYear || l.engineeringYear === filters.engineeringYear),
    [labsInBranch, filters.engineeringYear],
  );
  const sectionOptions = useMemo(() => uniqueSorted(labsInYear.map((l) => l.section)), [labsInYear]);
  const labOptions = useMemo(
    () => labsInYear.filter((l) => (
      (!filters.section || l.section === filters.section)
      && (!isAdmin || !filters.facultyId || (l.facultyIds || []).map(String).includes(String(filters.facultyId)))
    )),
    [labsInYear, filters.section, filters.facultyId, isAdmin],
  );
  const weekOptions = useMemo(() => {
    const allowedLabIds = new Set(labOptions.map((l) => String(l.labId)));
    const matching = allWeeks.filter((w) => (
      filters.labId ? String(w.labId) === String(filters.labId) : allowedLabIds.has(String(w.labId))
    ));
    return uniqueSorted(matching.map((w) => w.weekNumber), true).sort((a, b) => a - b);
  }, [allWeeks, labOptions, filters.labId]);

  const updateFilter = (key, value) => {
    setPage(0);
    setExpandedKey(null);
    setFilters((prev) => {
      const next = { ...prev, [key]: value };
      if (key === 'sessionYear') {
        next.semester = ''; next.branch = ''; next.engineeringYear = ''; next.section = ''; next.labId = ''; next.weekNumber = '';
      } else if (key === 'semester') {
        next.branch = ''; next.engineeringYear = ''; next.section = ''; next.labId = ''; next.weekNumber = '';
      } else if (key === 'branch') {
        next.engineeringYear = ''; next.section = ''; next.labId = ''; next.weekNumber = '';
      } else if (key === 'engineeringYear') {
        next.section = ''; next.labId = ''; next.weekNumber = '';
      } else if (key === 'section') {
        next.labId = ''; next.weekNumber = '';
      } else if (key === 'facultyId') {
        next.labId = ''; next.weekNumber = '';
      } else if (key === 'labId') {
        next.weekNumber = '';
      }
      return next;
    });
  };

  const clearFilters = () => {
    setPage(0);
    setExpandedKey(null);
    setSearchInput('');
    setFilters({
      sessionYear: '',
      semester: '',
      branch: '',
      engineeringYear: '',
      section: '',
      facultyId: '',
      labId: '',
      weekNumber: '',
      status: 'ALL',
      search: '',
    });
  };

  const toggleRow = (rowKey) => {
    setExpandedKey((prev) => (prev === rowKey ? null : rowKey));
  };

  const rows = data?.rows || [];
  const totalRows = data?.totalRows || 0;
  const totalPages = data?.totalPages || 1;
  const hasActiveFilters = Boolean(
    filters.sessionYear || filters.semester || filters.branch || filters.engineeringYear
    || filters.section || filters.facultyId || filters.labId || filters.weekNumber
    || (filters.status && filters.status !== 'ALL') || filters.search,
  );

  if (openReport) {
    return (
      <div className="portal-layout viewer-page">
        <Navbar />
        <main className="portal-container">
          <Suspense fallback={<p role="status">Loading student report…</p>}>
            <LabReportView
              workId={openReport.workId}
              studentId={openReport.studentId}
              week={`Week ${openReport.weekNumber}`}
              subject={openReport.labName}
              section={formatSectionLabel(openReport.section, openReport.branch)}
              admin={isAdmin}
              onBack={() => setOpenReport(null)}
              onDecided={() => setRefreshTick((v) => v + 1)}
            />
          </Suspense>
        </main>
      </div>
    );
  }

  return (
    <AcademicLayout
      className="submissions-full-width"
      title="Submissions"
    >
      <Panel>
        <div className={`academic-panel-body sub-ov-filters-grid sub-st-filters-wide${showFilters ? ' filters-open' : ''}`}>
          <div className="faculty-sub-actions">
            <button type="button" className="faculty-filter-toggle" aria-expanded={showFilters}
              onClick={() => setShowFilters(!showFilters)}>
              {showFilters ? 'Hide filters' : 'Filters'}
            </button>
            {hasActiveFilters && <button type="button" className="btn-filter-clear" onClick={clearFilters}>Clear</button>}
          </div>
          <Field label="Session">
            <select className="form-select" value={filters.sessionYear} onChange={(e) => updateFilter('sessionYear', e.target.value)}>
              <option value="">All sessions</option>
              {sessionOptions.map((yr) => <option key={yr} value={yr}>{sessionLabel(yr)}</option>)}
            </select>
          </Field>

          <Field label="Semester">
            <select className="form-select" value={filters.semester} onChange={(e) => updateFilter('semester', e.target.value)}>
              <option value="">All</option>
              {semesterOptions.map((sem) => <option key={sem} value={sem}>Sem {sem}</option>)}
            </select>
          </Field>

          <Field label="Branch">
            <select className="form-select" value={filters.branch} onChange={(e) => updateFilter('branch', e.target.value)}>
              <option value="">All branches</option>
              {branchOptions.map((b) => <option key={b} value={b}>{b}</option>)}
            </select>
          </Field>

          <Field label="Year">
            <select className="form-select" value={filters.engineeringYear} onChange={(e) => updateFilter('engineeringYear', e.target.value)}>
              <option value="">All years</option>
              {yearOptions.map((y) => <option key={y} value={y}>{y}</option>)}
            </select>
          </Field>

          <Field label="Section">
            <select className="form-select" value={filters.section} onChange={(e) => updateFilter('section', e.target.value)}>
              <option value="">All sections</option>
              {sectionOptions.map((sec) => (
                <option key={sec} value={sec}>{formatSectionLabel(sec, filters.branch)}</option>
              ))}
            </select>
          </Field>

          {isAdmin && (
            <Field label="Faculty">
              <select className="form-select" value={filters.facultyId} onChange={(e) => updateFilter('facultyId', e.target.value)}>
                <option value="">All faculty</option>
                {facultyOptions.map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
              </select>
            </Field>
          )}

          <Field label="Lab">
            <select className="form-select" value={filters.labId} onChange={(e) => updateFilter('labId', e.target.value)}>
              <option value="">All labs</option>
              {labOptions.map((l) => (
                <option key={l.labId} value={l.labId}>
                  {l.labName} ({l.engineeringYear} · {formatSectionLabel(l.section, l.branch)})
                </option>
              ))}
            </select>
          </Field>

          <Field label="Week">
            <select className="form-select" value={filters.weekNumber} onChange={(e) => updateFilter('weekNumber', e.target.value)}>
              <option value="">All weeks</option>
              {weekOptions.map((wk) => <option key={wk} value={wk}>Week {wk}</option>)}
            </select>
          </Field>

          <Field label="Status">
            <select className="form-select" value={filters.status} onChange={(e) => updateFilter('status', e.target.value)}>
              {STATUS_OPTIONS.map(([val, label]) => <option key={val} value={val}>{label}</option>)}
            </select>
          </Field>

          <Field label="Search Student / File">
            <div className="sub-ov-search-box">
              <input
                type="text"
                className="form-input"
                value={searchInput}
                onChange={(e) => setSearchInput(e.target.value)}
                placeholder="ID, name or file"
              />
              {searchInput && (
                <button type="button" className="sub-ov-search-clear" onClick={() => setSearchInput('')} aria-label="Clear search">
                  ✕
                </button>
              )}
            </div>
          </Field>
        </div>
      </Panel>

      <Notice error>{error}</Notice>

      {/* Compact Expandable Student Submissions Table */}
      <Panel
        title="Student work"
        badge={loading ? null : `${totalRows} ${totalRows === 1 ? 'record' : 'records'}`}
      >
        {loading ? (
          <TableSkeleton />
        ) : rows.length === 0 && error ? null : rows.length === 0 ? (
          <p className="academic-state">
            {hasActiveFilters
              ? 'No student submissions match your filters. Try adjusting or clearing filters.'
              : 'No published lab weeks or student submissions found.'}
          </p>
        ) : (
          <>
            <div className="modern-table-responsive sub-st-table-wrap" role="region" aria-label="Student submissions table" tabIndex={0}>
              <table className="modern-table sub-st-compact-table">
                <thead>
                  <tr>
                    <th scope="col" className="col-student">Student Name</th>
                    <th scope="col" className="col-id">Student ID</th>
                    <th scope="col" className="col-branch">Branch</th>
                    <th scope="col" className="col-year">Year</th>
                    <th scope="col" className="col-section">Section</th>
                    <th scope="col" className="col-lab">Lab</th>
                    <th scope="col" className="col-week">Week</th>
                    <th scope="col" className="col-status">Status</th>
                    <th scope="col" className="col-date">Submitted At</th>
                    <th scope="col" className="col-expand" aria-label="Expand details" />
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row) => {
                    const isExpanded = expandedKey === row.rowKey;
                    const secLabel = formatSectionLabel(row.section, row.branch);
                    const labTooltip = isAdmin && row.facultyNames
                      ? `${row.labName} — ${row.facultyNames}`
                      : row.labName;
                    return (
                      <React.Fragment key={row.rowKey}>
                        <tr
                          className={`sub-st-compact-row${isExpanded ? ' expanded' : ''}${row.submissionStatus === 'PENDING' ? ' pending' : ''}`}
                          onClick={() => toggleRow(row.rowKey)}
                          aria-expanded={isExpanded}
                        >
                          <td className="col-student" title={row.studentName}>
                            <span className="sub-st-ellipsis"><strong>{row.studentName}</strong></span>
                          </td>
                          <td className="col-id">
                            <span className="roster-student-id">{row.studentId}</span>
                          </td>
                          <td className="col-branch">{row.branch}</td>
                          <td className="col-year">{row.engineeringYear}</td>
                          <td className="col-section">{secLabel}</td>
                          <td className="col-lab" title={labTooltip}>
                            <span className="sub-st-ellipsis">{row.labName}</span>
                          </td>
                          <td className="col-week" title={row.weekTitle || `Week ${row.weekNumber}`}>
                            <span className="sub-st-ellipsis">Wk {row.weekNumber}</span>
                          </td>
                          <td className="col-status">{statusBadge(row.submissionStatus)}{row.aiDraft && <small className="sub-st-ai-draft">AI draft</small>}</td>
                          <td className="col-date">
                            {row.submittedAt ? (
                              istTime(row.submittedAt)
                            ) : row.dueDate ? (
                              <span className="academic-muted">Due {istTime(row.dueDate)}</span>
                            ) : (
                              '—'
                            )}
                          </td>
                          <td className="col-expand">
                            <button
                              type="button"
                              className="sub-st-expand-btn"
                              onClick={(e) => {
                                e.stopPropagation();
                                toggleRow(row.rowKey);
                              }}
                              aria-label={isExpanded ? `Collapse ${row.studentName}` : `Expand ${row.studentName}`}
                              aria-expanded={isExpanded}
                              title={isExpanded ? 'Collapse details' : 'View submitted files & details'}
                            >
                              <ChevronIcon expanded={isExpanded} />
                            </button>
                          </td>
                        </tr>

                        {isExpanded && (
                          <tr className="sub-st-detail-tr">
                            <td colSpan={10} className="sub-st-detail-td">
                              <div className="sub-st-detail-collapse" onClick={(e) => e.stopPropagation()}>
                                <div className="sub-st-detail-inner">
                                  {/* Compact metadata strip */}
                                  <div className="sub-st-detail-meta compact">
                                    <div>
                                      <span className="academic-muted">Lab</span>
                                      <strong>{row.labName}</strong>
                                    </div>
                                    <div>
                                      <span className="academic-muted">Week</span>
                                      <strong>Week {row.weekNumber}{row.weekTitle ? ` · ${row.weekTitle}` : ''}</strong>
                                    </div>
                                    <div>
                                      <span className="academic-muted">Session</span>
                                      <strong>{sessionLabel(row.sessionYear)} · Sem {row.semester}</strong>
                                    </div>
                                    <div>
                                      <span className="academic-muted">Due Date</span>
                                      <strong>{row.dueDate ? `${istTime(row.dueDate)} IST` : '—'}</strong>
                                    </div>
                                    <div>
                                      <span className="academic-muted">Review</span>
                                      <strong>
                                        {row.reviewStatus}
                                        {row.marks != null ? ` (${row.marks}/100)` : ''}
                                      </strong>
                                    </div>
                                    {isAdmin && row.facultyNames && (
                                      <div>
                                        <span className="academic-muted">Faculty</span>
                                        <strong>{row.facultyNames}</strong>
                                      </div>
                                    )}
                                  </div>

                                  {/* Quick Uploaded Files Strip */}
                                  <div className="sub-st-detail-files">
                                    <span className="sub-st-detail-section-label">
                                      Submitted Files ({row.files?.length || 0})
                                    </span>
                                    {row.files && row.files.length > 0 ? (
                                      <SubmittedFiles files={row.files} details={`${row.studentId} · ${row.studentName} · ${row.labName} · Week ${row.weekNumber}`} />
                                    ) : (
                                      <span className="academic-muted">
                                        No files uploaded yet for Week {row.weekNumber}.
                                      </span>
                                    )}
                                  </div>

                                  {/* Full Submission History & Review Form */}
                                  {row.handinId && (
                                    <div className="sub-st-detail-history">
                                      <SubmissionHistory
                                        key={`${row.workId}:${row.studentId}:${row.handinId}`}
                                        workId={row.workId}
                                        studentId={row.studentId}
                                        canReview={isTeacher}
                                        revision={refreshTick}
                                        onReviewed={() => setRefreshTick((v) => v + 1)}
                                      />
                                      <LabWeekCard
                                        key={`draft:${row.workId}:${row.studentId}:${row.handinId}:${row.aiDraft}`}
                                        workId={row.workId}
                                        studentId={row.studentId}
                                        week={`Week ${row.weekNumber}`}
                                        subject={row.labName}
                                        revision={refreshTick}
                                        onView={() => setOpenReport(row)}
                                      />
                                    </div>
                                  )}
                                </div>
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

            {totalPages > 1 && (
              <div className="sub-st-pagination">
                <Pagination
                  currentPage={page + 1}
                  totalItems={totalRows}
                  itemsPerPage={PAGE_SIZE}
                  onPageChange={(nextPage) => {
                    setExpandedKey(null);
                    setPage(nextPage - 1);
                  }}
                />
              </div>
            )}
          </>
        )}
      </Panel>
    </AcademicLayout>
  );
}
