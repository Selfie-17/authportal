import React, { lazy, Suspense, useEffect, useRef, useState } from 'react';
import LoadFailure from './LoadFailure';
import Pagination from './Pagination';
import { istTime } from '../academics/AcademicUI';
import { API_ENDPOINTS } from '../../config/api';
import { ACADEMIC_API, downloadAcademic } from '../../services/academicsService';
import { adminService } from '../../services/adminService';
import { submissionService } from '../../services/submissionService';

const FileViewer = lazy(() => import('../files/FileViewer'));

const NO_FILTERS = {
  sessionYear: '', semester: '', courseId: '', week: '', branch: '', year: '', section: '',
  studentId: '', studentName: '', status: '', evaluated: '',
};
const NO_OPTIONS = { sessionYears: [], years: [], sections: [], branches: [], courses: [] };

export const academicYear = (year) => `${year}–${year + 1}`;
const filePath = (submission, file) => (submission.source === 'LAB' ? `${ACADEMIC_API}/files/${file.id}` : `/api/submissions/${submission.id}/files/${file.id}`);
const detailsOf = (sub) => [sub.studentId, sub.userName, `Week ${sub.week}`, sub.courseName, `${sub.branch || ''} ${sub.year} Section ${sub.section}`.trim(),
  `${academicYear(sub.sessionYear)}, Semester ${sub.semester}`, `v${sub.version}`].filter(Boolean).join(' · ');

/** The filters that are set, as the server expects them. */
const chosen = (filters) => Object.fromEntries(Object.entries(filters)
  .map(([name, value]) => [name, value.trim()]).filter(([, value]) => value));

export function downloadSubmissionFile(submission, file) {
  return submission.source === 'LAB'
    ? downloadAcademic(`${ACADEMIC_API}/files/${file.id}`, file.originalFilename)
    : submissionService.downloadFile(submission.id, file.id, file.originalFilename);
}

export function Choice({ label, all, value, onChange, children }) {
  return (
    <div>
      <label className="filter-label" style={{ fontSize: '0.75rem' }}>{label}
        <select className="filter-select" value={value} onChange={(e) => onChange(e.target.value)}>
          <option value="">{all}</option>
          {children}
        </select>
      </label>
    </div>
  );
}

function SortHeader({ name, label, sort, onSort }) {
  const active = sort.name === name;
  return (
    <th aria-sort={active ? (sort.ascending ? 'ascending' : 'descending') : 'none'}>
      <button type="button" className="console-sort" onClick={() => onSort(name)} title={`Sort by ${label.toLowerCase()}`}>
        {label} <span aria-hidden="true">{active ? (sort.ascending ? '▲' : '▼') : '↕'}</span>
      </button>
    </th>
  );
}

const muted = { fontSize: '0.785rem', color: '#64748b', marginTop: '0.15rem' };

/** Every submission of both systems, with filters, preview, downloads and protected deletion. */
export default function AdminSubmissions({ onDeleted, onError }) {
  const [filters, setFilters] = useState(NO_FILTERS);
  const [options, setOptions] = useState(null);
  const [sort, setSort] = useState({ name: 'SUBMITTED', ascending: false });
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(12);
  const [data, setData] = useState({ submissions: [], totalItems: 0, totalFiles: 0 });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [revision, setRevision] = useState(0);
  const [zipping, setZipping] = useState(false);
  const [preview, setPreview] = useState(null);
  const typedRef = useRef(false);

  const choose = (change) => {
    typedRef.current = 'studentId' in change || 'studentName' in change;
    setFilters((now) => ({ ...now, ...change }));
    setPage(1);
  };

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    const timer = setTimeout(async () => {
      try {
        const next = await adminService.getSubmissions({
          ...chosen(filters), sort: sort.name, ascending: sort.ascending, page: page - 1, size, signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        const lastPage = Math.max(1, Math.ceil(next.totalItems / size));
        if (page > lastPage) {
          setPage(lastPage);
          return;
        }
        setData(next);
        setError('');
        setLoading(false);
      } catch (err) {
        if (controller.signal.aborted) return;
        setError(err.message || 'Failed to load submissions.');
        setLoading(false);
      }
    }, typedRef.current ? 250 : 0);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [filters, sort, page, size, revision]);

  // The list works without its choices. After a failure they are requested again with the next change.
  useEffect(() => {
    if (options) return undefined;
    let current = true;
    adminService.getSubmissionFilters()
      .then((found) => { if (current) setOptions({ ...NO_OPTIONS, ...found }); })
      .catch((err) => console.error('Failed to load the submission filters:', err));
    return () => { current = false; };
  }, [options, filters, revision]);

  const { sessionYears, years, sections, branches, courses } = options || NO_OPTIONS;
  const fitting = (next) => courses.filter((c) => (!next.sessionYear || String(c.sessionYear) === next.sessionYear)
    && (!next.semester || String(c.semester) === next.semester) && (!next.branch || c.branch === next.branch));
  /** A subject that does not belong to the new term or branch is released. */
  const narrow = (change) => {
    const keep = fitting({ ...filters, ...change }).some((c) => String(c.courseId) === filters.courseId);
    choose(keep ? change : { ...change, courseId: '' });
  };

  const handleSort = (name) => {
    setSort((now) => ({ name, ascending: now.name === name ? !now.ascending : name !== 'SUBMITTED' }));
    setPage(1);
  };

  const handleZip = async () => {
    if (!filters.week) {
      alert('Please select a specific week from the filters to download the batch ZIP archive.');
      return;
    }
    try {
      setZipping(true);
      await submissionService.downloadSubmissionsZip(chosen(filters), API_ENDPOINTS.ADMIN_SUBMISSIONS_ZIP);
    } catch (err) {
      alert('Failed to download ZIP: ' + err.message);
    } finally {
      setZipping(false);
    }
  };

  const handleDownload = async (submission, file) => {
    try {
      await downloadSubmissionFile(submission, file);
    } catch (err) {
      alert('Failed to download file: ' + err.message);
    }
  };

  const handleDelete = async (submission) => {
    const subject = submission.courseName ? `, ${submission.courseName}` : '';
    if (!window.confirm(`Permanently delete the submission of ${submission.studentId} for Week ${submission.week}${subject} (${academicYear(submission.sessionYear)}, Semester ${submission.semester}) with all its revisions and files?`)) {
      return;
    }
    onError(null);
    try {
      await adminService.deleteSubmission(submission.id, submission.source);
      onDeleted();
      setRevision((now) => now + 1);
    } catch (err) {
      onError(err.message || 'Failed to delete submission.');
    }
  };

  const { submissions, totalItems, totalFiles } = data;
  const filtered = Object.values(filters).some(Boolean);
  const zipName = filters.week && `week-${filters.week}${filters.section ? `-sec-${filters.section}` : ''}.zip`;

  return (
    <div className="admin-card-container">
      <div className="admin-card-header-bar" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '1rem' }}>
        <div>
          <h2 className="admin-card-header-title">Student File Submissions & Batch ZIP</h2>
        </div>
        <div className="zip-download-box" style={{ display: 'flex', alignItems: 'center', gap: '0.75rem', flexWrap: 'wrap' }}>
          {zipName && (
            <span
              className="zip-badge"
              style={{
                padding: '0.4rem 0.75rem', background: '#f1f5f9', border: '1px solid #cbd5e1', borderRadius: '6px',
                fontSize: '0.8rem', fontWeight: 600, color: '#334155',
              }}
            >
              📁 {zipName}
            </span>
          )}
          <button
            type="button"
            className="btn-primary"
            onClick={handleZip}
            disabled={zipping || loading || Boolean(error) || totalItems === 0}
            title={filters.week ? `Download batch ZIP for Week ${filters.week}` : 'Select a week in the filters below to download batch ZIP'}
            style={{ display: 'inline-flex', alignItems: 'center', gap: '0.4rem', whiteSpace: 'nowrap' }}
          >
            {zipping ? '📦 Creating ZIP...' : '⬇️ Download Batch ZIP'}
          </button>
        </div>
      </div>

      <div className="admin-filters-bar">
        <div className="console-sub-filters" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))', gap: '0.75rem', width: '100%' }}>
          <Choice label="Academic Year" all="All Academic Years" value={filters.sessionYear} onChange={(sessionYear) => narrow({ sessionYear })}>
            {sessionYears.map((yr) => <option key={yr} value={yr}>{academicYear(yr)}</option>)}
          </Choice>
          <Choice label="Semester" all="All Semesters" value={filters.semester} onChange={(semester) => narrow({ semester })}>
            <option value="1">Semester 1</option>
            <option value="2">Semester 2</option>
          </Choice>
          <Choice label="Subject / Lab" all="All Subjects / Labs" value={filters.courseId} onChange={(courseId) => choose({ courseId })}>
            {fitting(filters).map((c) => (
              <option key={c.courseId} value={String(c.courseId)}>
                {[c.labName, c.branch, !filters.sessionYear && academicYear(c.sessionYear), !filters.semester && `Sem ${c.semester}`].filter(Boolean).join(' — ')}
              </option>
            ))}
          </Choice>
          <Choice label="Week" all="All Weeks" value={filters.week} onChange={(week) => choose({ week })}>
            {[...Array(12)].map((_, i) => <option key={i + 1} value={i + 1}>Week {i + 1}</option>)}
          </Choice>
          <Choice label="Branch" all="All Branches" value={filters.branch} onChange={(branch) => narrow({ branch })}>
            {branches.map((b) => <option key={b} value={b}>{b}</option>)}
          </Choice>
          <Choice label="Year" all="All Years" value={filters.year} onChange={(year) => choose({ year })}>
            {years.map((yr) => <option key={yr} value={yr}>{yr}</option>)}
          </Choice>
          <Choice label="Section" all="All Sections" value={filters.section} onChange={(section) => choose({ section })}>
            {sections.map((s) => <option key={s} value={s}>{`Section ${s}`}</option>)}
          </Choice>
          <Choice label="Submission" all="Any time" value={filters.status} onChange={(status) => choose({ status })}>
            <option value="ON_TIME">On time</option>
            <option value="LATE">Late</option>
          </Choice>
          <Choice label="Evaluation" all="Any evaluation" value={filters.evaluated} onChange={(evaluated) => choose({ evaluated })}>
            <option value="true">Evaluated</option>
            <option value="false">Not evaluated</option>
          </Choice>
          <div>
            <label className="filter-label" style={{ fontSize: '0.75rem' }}>Student ID
              <input
                type="text"
                className="filter-search-input"
                placeholder="e.g. N210001"
                value={filters.studentId}
                onChange={(e) => choose({ studentId: e.target.value })}
              />
            </label>
          </div>
          <div>
            <label className="filter-label" style={{ fontSize: '0.75rem' }}>Student Name
              <input
                type="text"
                className="filter-search-input"
                placeholder="Part of the name"
                value={filters.studentName}
                onChange={(e) => choose({ studentName: e.target.value })}
              />
            </label>
          </div>
        </div>
        <div style={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: '0.75rem', fontSize: '0.8rem', color: '#64748b', width: '100%' }}>
          <span aria-live="polite" style={{ marginRight: 'auto' }}>
            {loading || error ? ' ' : `${totalItems} ${totalItems === 1 ? 'submission' : 'submissions'}, ${totalFiles} ${totalFiles === 1 ? 'file' : 'files'}`}
          </span>
          <label style={{ display: 'inline-flex', alignItems: 'center', gap: '0.4rem' }}>Rows per page
            <select className="filter-select" style={{ width: 'auto', minWidth: 0 }} value={size} onChange={(e) => { setSize(Number(e.target.value)); setPage(1); }}>
              {[12, 25, 50, 100].map((n) => <option key={n} value={n}>{n}</option>)}
            </select>
          </label>
          <button type="button" className="btn-secondary" disabled={!filtered} onClick={() => { typedRef.current = false; setFilters(NO_FILTERS); setPage(1); }}>
            Reset filters
          </button>
        </div>
      </div>

      {loading ? (
        <div style={{ textAlign: 'center', padding: '3.5rem 1rem' }}>
          <div className="spinner" style={{ margin: '0 auto 1rem' }} />
          <p style={{ color: '#64748b' }}>Loading submissions...</p>
        </div>
      ) : error ? (
        <LoadFailure message={error} onRetry={() => setRevision((now) => now + 1)} />
      ) : submissions.length === 0 ? (
        <div style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
          <div style={{ fontSize: '2rem', marginBottom: '0.5rem' }}>🔍</div>
          <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>No submissions found</h4>
          <p style={{ fontSize: '0.85rem' }}>No student submissions matched the selected filter criteria.</p>
        </div>
      ) : (
        <div className="modern-table-responsive">
          <table className="modern-table console-files">
            <thead>
              <tr>
                <SortHeader name="STUDENT" label="Student" sort={sort} onSort={handleSort} />
                <SortHeader name="WEEK" label="Week" sort={sort} onSort={handleSort} />
                <th>Subject / Lab</th>
                <th>Class</th>
                <th>Files</th>
                <th>Rev</th>
                <SortHeader name="SUBMITTED" label="Submitted" sort={sort} onSort={handleSort} />
                <th>Evaluation</th>
                <th style={{ textAlign: 'right', paddingRight: '1.5rem' }}>Actions</th>
              </tr>
            </thead>
            <tbody>
              {submissions.map((sub) => (
                <tr key={`${sub.source}:${sub.id}`}>
                  <td>
                    <code className="student-id-badge">{sub.studentId}</code>
                    {sub.userName && <div style={muted}>{sub.userName}</div>}
                  </td>
                  <td>
                    Week {sub.week}
                    <div style={muted}>{sub.source === 'LAB' ? 'Assigned lab' : 'Direct upload'}</div>
                  </td>
                  <td>
                    {sub.courseName || 'Subject not recorded'}
                    <div style={muted}>{academicYear(sub.sessionYear)}, Semester {sub.semester}</div>
                  </td>
                  <td>
                    {[sub.branch, sub.year].filter(Boolean).join(' ')}
                    <div style={muted}>Section {sub.section}</div>
                  </td>
                  <td>
                    <div className="file-chips" style={{ display: 'flex', gap: '0.35rem', flexWrap: 'wrap' }}>
                      {sub.files.length === 0 && <span style={{ color: '#94a3b8', fontSize: '0.75rem' }}>No files</span>}
                      {sub.files.map((f) => (
                        <span key={f.id} className="console-file">
                          <button type="button" className="btn-file-chip" onClick={() => handleDownload(sub, f)} title={`Download ${f.originalFilename}`}>
                            ⬇️ {f.originalFilename}
                          </button>
                          <button type="button" className="btn-file-chip" onClick={() => setPreview({ submission: sub, fileId: f.id })} aria-label={`View ${f.originalFilename} of ${sub.studentId}`}>
                            View
                          </button>
                        </span>
                      ))}
                    </div>
                  </td>
                  <td><span className="revision-badge">v{sub.version}</span></td>
                  <td data-label="Submitted" style={{ fontSize: '0.8rem', color: '#64748b' }}>
                    {istTime(Date.parse(sub.updatedAt || sub.createdAt))}
                    {sub.late != null && (
                      <div style={{ ...muted, color: sub.late ? '#b45309' : '#047857', fontWeight: 600 }}>{sub.late ? 'Late' : 'On time'}</div>
                    )}
                  </td>
                  <td>
                    <span className={`status-badge-pill${sub.reviewed ? ' active' : ''}`} style={sub.reviewed ? undefined : { background: '#f1f5f9', color: '#475569', border: '1px solid #e2e8f0' }}>
                      {sub.reviewed ? 'Evaluated' : 'Not evaluated'}
                    </span>
                  </td>
                  <td style={{ textAlign: 'right', paddingRight: '1.5rem' }}>
                    <button
                      type="button"
                      onClick={() => handleDelete(sub)}
                      style={{
                        padding: '0.35rem 0.75rem', fontSize: '0.8rem', fontWeight: 600, background: '#fee2e2', color: '#dc2626',
                        border: '1px solid #fecaca', borderRadius: '6px', cursor: 'pointer', transition: 'all 150ms ease',
                      }}
                    >
                      Delete
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {!loading && !error && <Pagination currentPage={page} totalItems={totalItems} itemsPerPage={size} onPageChange={setPage} />}
      {preview && (
        <Suspense fallback={null}>
          <FileViewer
            files={preview.submission.files.map((f) => ({ id: f.id, name: f.originalFilename, path: filePath(preview.submission, f) }))}
            initialId={preview.fileId}
            details={detailsOf(preview.submission)}
            onClose={() => setPreview(null)}
          />
        </Suspense>
      )}
    </div>
  );
}
