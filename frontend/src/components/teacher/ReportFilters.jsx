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
 * - Search by Student ID or Name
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
  totalCount,
  filteredCount,
  onClear,
}) {
  const hasActiveFilters =
    (courseId && courseId !== 'ALL') ||
    (branch && branch !== 'ALL') ||
    engineering !== 'ALL' ||
    section !== 'ALL' ||
    searchQuery.trim() !== '';

  const handleFormSubmit = (e) => {
    e.preventDefault();
    if (onSearchSubmit) onSearchSubmit(e);
  };

  return (
    <div className="teacher-filter-card">
      <form className="teacher-filter-row" onSubmit={handleFormSubmit}>
        {/* 0. Academic Session Dropdown */}
        {setSessionYear && sessionOptions.length > 0 && (
          <div className="filter-group">
            <label htmlFor="filter-session" className="filter-field-label">
              Academic Year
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

        {/* 1b. Subject / Lab Dropdown (Semester 2+ dynamic allocations) */}
        {setCourseId && (semester === 2 || subjectOptions.length > 0) && (
          <div className="filter-group">
            <label htmlFor="filter-subject" className="filter-field-label">
              Subject / Lab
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
                Section {sec}
              </option>
            ))}
          </select>
        </div>

        {/* 5. Student Search Input */}
        <div className="filter-group search-group">
          <label htmlFor="filter-search" className="filter-field-label">
            Search Student
          </label>
          <div className="filter-search-box">
            <span className="search-prefix-icon" aria-hidden="true">🔍</span>
            <input
              id="filter-search"
              type="text"
              className="filter-search-text"
              placeholder="Search by Student ID (e.g. N240046) or Name..."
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

        {/* 6. Search & Clear Actions */}
        <div className="filter-buttons-group">
          <button type="submit" className="btn-filter-search">
            Filter
          </button>
          {hasActiveFilters && (
            <button
              type="button"
              className="btn-filter-clear"
              onClick={onClear}
            >
              Clear
            </button>
          )}
        </div>
      </form>

      <div className="filter-status-row">
        Showing <strong>{filteredCount}</strong> of <strong>{totalCount}</strong> students
        {semester ? ` in Semester ${semester}` : ''}
      </div>
    </div>
  );
}
