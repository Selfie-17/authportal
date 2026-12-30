import React from 'react';

const YEAR_LABELS = {
  E1: 'Engineering 1 (E1)',
  E2: 'Engineering 2 (E2)',
  E3: 'Engineering 3 (E3)',
  E4: 'Engineering 4 (E4)',
  PG1: 'MTech Year 1 (PG1)',
  PG2: 'MTech Year 2 (PG2)',
};

/**
 * Search and Filter Bar for Teacher Evaluation Spreadsheet Table:
 * - Semester (Semester 1 / Semester 2)
 * - Branch (dynamic branches with students)
 * - Engineering Year (dynamic years with students)
 * - Section (dynamic sections with students)
 * - Search by Student ID or Name, and beside it the evaluation filter ("Evaluated" at first)
 * - Filtered student count summary
 */
export default function ReportFilters({
  sessionYear,
  setSessionYear,
  sessionOptions = [],
  semester,
  setSemester,
  semesterOptions = [1, 2],
  courseId = 'ALL',
  setCourseId,
  subjectOptions = [],
  teacherScoped = false,
  branch = 'ALL',
  setBranch,
  branchOptions = [],
  engineering,
  setEngineering,
  yearOptions = [],
  section,
  setSection,
  sectionOptions = [],
  searchQuery,
  setSearchQuery,
  onSearchSubmit,
  evaluation = 'ALL',
  setEvaluation,
  evaluationOptions = [],
  totalCount,
  filteredCount,
  onClear,
  pageSize,
  onPageSizeChange,
}) {
  const [showFilters, setShowFilters] = React.useState(false);
  const hasActiveFilters =
    (courseId && courseId !== 'ALL') ||
    (branch && branch !== 'ALL') ||
    engineering !== 'ALL' ||
    section !== 'ALL' ||
    (setEvaluation && evaluation !== 'EVALUATED') ||
    searchQuery.trim() !== '';

  const handleFormSubmit = (e) => {
    e.preventDefault();
    if (onSearchSubmit) onSearchSubmit(e);
  };

  const searchField = (
    <div className="filter-group search-group">
      <label htmlFor="filter-search" className="filter-field-label">
        Search Student
      </label>
      <div className="filter-search-box">
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor"
            strokeWidth="1.8" strokeLinecap="round" aria-hidden="true">
            <circle cx="10" cy="10" r="7" />
            <path d="m15 15 6 6" />
          </svg>
        <input
          id="filter-search"
          type="text"
          className="filter-search-text"
          placeholder="Name or ID"
          value={searchQuery}
          onChange={(e) => setSearchQuery(e.target.value)}
        />
        {searchQuery && (
          <button
            type="button"
            className="btn-clear-search"
            onClick={() => setSearchQuery('')}
            title="Clear search"
            aria-label="Clear search"
          >
            ✕
          </button>
        )}
      </div>
    </div>
  );

  return (
    <div className="teacher-filter-card">
      <form className={`teacher-filter-row${showFilters ? ' filters-open' : ''}`} onSubmit={handleFormSubmit}>
        {/* 0. Academic Session Dropdown */}
        {setSessionYear && sessionOptions.length > 0 && (
          <div className="filter-group">
            <label htmlFor="filter-session" className="filter-field-label">
              Academic year
            </label>
            <select
              id="filter-session"
              className="filter-field-select"
              style={{ minWidth: '145px' }}
              value={sessionYear ?? ''}
              onChange={(e) => {
                const val = Number(e.target.value);
                if (val) setSessionYear(val);
              }}
            >
              {sessionOptions.map((yr) => (
                <option key={yr} value={yr}>
                  {yr}–{yr + 1}
                </option>
              ))}
            </select>
          </div>
        )}

        {/* 1. Semester Dropdown */}
        {setSemester && (
          <div className="filter-group">
            <label htmlFor="filter-semester" className="filter-field-label">
              Semester
            </label>
            <select
              id="filter-semester"
              className="filter-field-select"
              style={{ minWidth: '140px' }}
              value={semester ?? ''}
              onChange={(e) => {
                const val = Number(e.target.value);
                if (val) setSemester(val);
              }}
            >
              {semesterOptions.map((sem) => (
                <option key={sem} value={sem}>
                  Semester {sem}
                </option>
              ))}
            </select>
          </div>
        )}

        {/* 1b. Subject / Lab Dropdown (dynamic allocations for selected term) */}
        {setCourseId && (
          <div className="filter-group">
            <label htmlFor="filter-subject" className="filter-field-label">
              Subject / lab
            </label>
            {teacherScoped && subjectOptions.length === 0 ? (
              <select
                id="filter-subject"
                className="filter-field-select"
                style={{ minWidth: '210px' }}
                disabled
                value=""
              >
                <option value="">No labs assigned for this term</option>
              </select>
            ) : (
              <select
                id="filter-subject"
                className="filter-field-select"
                style={{ minWidth: '210px' }}
                value={courseId ?? 'ALL'}
                onChange={(e) => setCourseId(e.target.value)}
              >
                <option value="ALL">
                  {teacherScoped ? 'All My Labs' : 'All Subjects / Labs'}
                </option>
                {subjectOptions.map((subj) => (
                  <option key={subj.courseId} value={String(subj.courseId)}>
                    {subj.branch ? `${subj.labName} — ${subj.branch}` : subj.labName}
                  </option>
                ))}
              </select>
            )}
          </div>
        )}

        {/* 2. Branch Dropdown (shown when student branches exist) */}
        {setBranch && branchOptions.length > 0 && (
          <div className="filter-group">
            <label htmlFor="filter-branch" className="filter-field-label">
              Branch
            </label>
            <select
              id="filter-branch"
              className="filter-field-select"
              style={{ minWidth: '145px' }}
              value={branch}
              onChange={(e) => setBranch(e.target.value)}
            >
              <option value="ALL">All Branches</option>
              {branchOptions.map((b) => (
                <option key={b} value={b}>
                  {b}
                </option>
              ))}
            </select>
          </div>
        )}

        {/* 3. Engineering / Year Dropdown (dynamic) */}
        <div className="filter-group">
          <label htmlFor="filter-engineering" className="filter-field-label">
            Year
          </label>
          <select
            id="filter-engineering"
            className="filter-field-select"
            value={engineering}
            onChange={(e) => setEngineering(e.target.value)}
          >
            <option value="ALL">All Years</option>
            {yearOptions.map((yr) => (
              <option key={yr} value={yr}>
                {YEAR_LABELS[yr] || yr}
              </option>
            ))}
          </select>
        </div>

        {/* 4. Section Dropdown (dynamic) */}
        <div className="filter-group">
          <label htmlFor="filter-section" className="filter-field-label">
            Section
          </label>
          <select
            id="filter-section"
            className="filter-field-select"
            style={{ minWidth: '145px' }}
            value={section}
            onChange={(e) => setSection(e.target.value)}
          >
            <option value="ALL">All Sections</option>
            {sectionOptions.map((sec) => (
              <option key={sec} value={sec}>
                {sec}
              </option>
            ))}
          </select>
        </div>

        <div className="roster-toolbar">
          {searchField}
          {setEvaluation && (
            <div className="filter-group evaluation-group">
              <label htmlFor="filter-evaluation" className="filter-field-label">Evaluation</label>
              <select id="filter-evaluation" className="filter-field-select" value={evaluation} onChange={(e) => setEvaluation(e.target.value)}>
                {evaluationOptions.map((option) => <option key={option.value} value={option.value}>{option.label} ({option.count})</option>)}
              </select>
            </div>
          )}
          <button type="button" className="dashboard-filter-toggle" aria-expanded={showFilters}
            onClick={() => setShowFilters((open) => !open)}>
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor"
              strokeWidth="1.8" strokeLinecap="round" aria-hidden="true">
              <path d="M3 5h18M6 12h12M10 19h4" />
            </svg>
            Filters
          </button>
          {hasActiveFilters && (
            <button type="button" className="roster-clear" onClick={onClear}>Clear</button>
          )}
          <span className="roster-count" role="status">
            {filteredCount === totalCount ? totalCount : `${filteredCount} of ${totalCount}`} {totalCount === 1 ? 'student' : 'students'}
          </span>
          <label className="roster-size">
            Rows per page
            <select value={pageSize} onChange={(e) => onPageSizeChange(Number(e.target.value))}>
              <option value="0">All</option>
              {[10, 25, 50, 100].map((size) => <option key={size} value={size}>{size}</option>)}
            </select>
          </label>
        </div>
      </form>
    </div>
  );
}
