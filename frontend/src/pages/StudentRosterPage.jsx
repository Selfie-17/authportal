import React, { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import Navbar from '../components/Navbar';
import Pagination from '../components/admin/Pagination';
import StudentExcelImport from '../components/academics/StudentExcelImport';
import { studentRosterService } from '../services/studentRosterService';
import '../styles/student-roster.css';

const PAGE_SIZE = 12;
const EMPTY_FILTERS = { query: '', branch: '', academicYear: '', section: '', status: '' };
const ROSTER_FIELDS = [
  { key: 'studentId', label: 'Student ID', placeholder: 'N240001', maxLength: 32 },
  { key: 'name', label: 'Full name', maxLength: 255 },
  { key: 'email', label: 'Email', type: 'email', maxLength: 255 },
  { key: 'branch', label: 'Branch', placeholder: 'CSE', maxLength: 50 },
  { key: 'academicYear', label: 'Class / year', placeholder: 'E1', maxLength: 50 },
  { key: 'section', label: 'Section', placeholder: '1', maxLength: 50 },
];
const SECTION_FILTERS = ROSTER_FIELDS.slice(3);

function StudentEditor({ student, onClose, onSave }) {
  const dialog = useRef(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const editing = Boolean(student);

  useEffect(() => {
    const element = dialog.current;
    element.showModal();
    return () => element.close();
  }, []);

  async function submit(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const entries = ROSTER_FIELDS.map(({ key }) => [key, form.get(key).trim()]);
    const { studentId, ...details } = Object.fromEntries(entries);
    setSaving(true);
    setError('');
    try {
      await studentRosterService.save(studentId, details, student?.version);
      onSave(editing ? 'Student updated.' : 'Student added to the roster.');
    } catch (err) {
      setError(err.message);
      setSaving(false);
    }
  }

  return (
    <dialog
      ref={dialog}
      className="roster-dialog"
      aria-labelledby="roster-editor-title"
      onCancel={(event) => { event.preventDefault(); if (!saving) onClose(); }}
    >
      <form onSubmit={submit}>
        <header className="roster-dialog-header">
          <h2 id="roster-editor-title">{editing ? 'Edit student' : 'Add student'}</h2>
          <p>Enter the student’s official academic details.</p>
        </header>
        <div className="roster-dialog-body">
          {error && <p className="alert-message error" role="alert">{error}</p>}
          <div className="roster-form-grid">
            {ROSTER_FIELDS.map(({ key, label, type = 'text', maxLength, placeholder }) => (
              <label className="form-group" key={key}>
                <span className="form-label">{label}</span>
                <input className="form-input" name={key} type={type} maxLength={maxLength}
                  placeholder={placeholder} defaultValue={student?.[key]} required
                  readOnly={editing && key === 'studentId'} />
              </label>
            ))}
          </div>
        </div>
        <footer className="roster-dialog-footer">
          <button type="button" className="btn-secondary" disabled={saving} onClick={onClose}>Cancel</button>
          <button type="submit" className="btn-admin-add-user" disabled={saving}>
            {saving ? 'Saving…' : editing ? 'Save changes' : 'Add student'}
          </button>
        </footer>
      </form>
    </dialog>
  );
}

export default function StudentRosterPage() {
  const [filters, setFilters] = useState(EMPTY_FILTERS);
  const [page, setPage] = useState(1);
  const [revision, setRevision] = useState(0);
  const [data, setData] = useState({ students: [], totalItems: 0, sections: [] });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [editor, setEditor] = useState(null);
  const [showImport, setShowImport] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const result = await studentRosterService.list(filters, page - 1, PAGE_SIZE, controller.signal);
        if (!controller.signal.aborted) setData(result);
      } catch (err) {
        if (!controller.signal.aborted) setError(err.message);
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    }, 180);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [filters, page, revision]);

  function startLoading() {
    setLoading(true);
    setError('');
  }

  function changeFilters(next) {
    startLoading();
    setFilters(next);
    setPage(1);
  }

  function refresh() {
    startLoading();
    setRevision((value) => value + 1);
  }

  const [filtersOpen, setFiltersOpen] = useState(false);
  const hasFilters = Object.values(filters).some(Boolean);

  return (
    <div className="portal-layout">
      <Navbar />
      <main className="portal-container roster-page">
        <Link className="roster-back" to="/admin">← Admin console</Link>
        <header className="roster-heading">
          <div className="admin-header-info">
            <h1 className="portal-title">Student roster</h1>
          </div>
          <div className="academic-row">
            <button type="button" className="btn-secondary" aria-expanded={showImport} aria-controls="roster-excel-import"
              onClick={() => setShowImport((open) => !open)}>
              {showImport ? 'Hide Excel upload' : 'Upload Excel'}
            </button>
            <button type="button" className="btn-admin-add-user" onClick={() => { setNotice(''); setEditor({}); }}>
              <span aria-hidden="true">+</span> Add student
            </button>
          </div>
        </header>

        {notice && <p className="alert-message success roster-notice" role="status">{notice}</p>}

        <div id="roster-excel-import">
          {showImport && <StudentExcelImport onImported={() => { changeFilters(EMPTY_FILTERS); refresh(); }} />}
        </div>

        <section className="roster-panel" aria-labelledby="roster-directory-title">
          <header className="roster-panel-header">
            <h2 id="roster-directory-title">Students</h2>
            {!loading && !error && <span>{data.totalItems.toLocaleString()} {data.totalItems === 1 ? 'student' : 'students'}</span>}
          </header>
          <div className={`roster-filters${filtersOpen ? ' open' : ''}`}>
            <label>
              <span>Search</span>
              <input type="search" className="form-input" maxLength={120} value={filters.query}
                placeholder="Name or student ID"
                onChange={(event) => changeFilters({ ...filters, query: event.target.value })} />
            </label>
            <button type="button" className="btn-secondary roster-toggle" aria-expanded={filtersOpen}
              onClick={() => setFiltersOpen((open) => !open)}>
              {filtersOpen ? 'Hide filters' : 'Filters'}
            </button>
            {SECTION_FILTERS.map(({ key, label }) => (
              <label key={key}>
                <span>{label}</span>
                <select className="form-select" value={filters[key]}
                  onChange={(event) => changeFilters({ ...filters, [key]: event.target.value })}>
                  <option value="">All</option>
                  {[...new Set(data.sections.map((item) => item[key]))].sort().map((value) => (
                    <option key={value} value={value}>{value}</option>
                  ))}
                </select>
              </label>
            ))}
            <label>
              <span>Registration</span>
              <select className="form-select" value={filters.status}
                onChange={(event) => changeFilters({ ...filters, status: event.target.value })}>
                <option value="">All</option>
                <option value="registered">Registered</option>
                <option value="pending">Pending</option>
              </select>
            </label>
            {hasFilters && <button type="button" className="btn-secondary"
              onClick={() => changeFilters(EMPTY_FILTERS)}>Clear filters</button>}
          </div>

          {loading ? (
            <p className="roster-state" role="status">Loading students…</p>
          ) : error ? (
            <div className="roster-state">
              <p role="alert">{error}</p>
              <button className="btn-secondary" type="button" onClick={refresh}>Try again</button>
            </div>
          ) : data.students.length === 0 ? (
            <div className="roster-state">
              <h3>{hasFilters ? 'No matching students' : 'The roster is empty'}</h3>
              <p>{hasFilters ? 'Try changing the search or filters.' : 'Add a student to start your roster.'}</p>
            </div>
          ) : (
            <>
              <div className="modern-table-responsive roster-table-scroll" tabIndex={0} role="region" aria-label="Student roster table">
                <table className="modern-table roster-table admin-records">
                  <thead>
                    <tr>
                      <th scope="col">Student ID</th><th scope="col">Student</th>
                      <th scope="col">Branch</th><th scope="col">Class / year</th>
                      <th scope="col">Section</th><th scope="col">Registration</th>
                      <th scope="col">Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.students.map((student) => (
                      <tr key={student.studentId}>
                        <td className="roster-student-id">{student.studentId}</td>
                        <td><strong>{student.name}</strong><small>{student.email}</small></td>
                        <td data-label="Branch">{student.branch}</td>
                        <td data-label="Year">{student.academicYear}</td>
                        <td data-label="Section">{student.section}</td>
                        <td><span className={`roster-status ${student.registered ? 'registered' : 'pending'}`}>
                          {student.registered ? 'Registered' : 'Pending'}
                        </span></td>
                        <td><button className="btn-secondary roster-edit" type="button"
                          aria-label={`Edit ${student.name}, ${student.studentId}`}
                          onClick={() => { setNotice(''); setEditor({ student }); }}>Edit</button></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pagination currentPage={page} totalItems={data.totalItems} itemsPerPage={PAGE_SIZE}
                onPageChange={(next) => { if (next !== page) { startLoading(); setPage(next); } }} />
            </>
          )}
        </section>
      </main>
      {editor && <StudentEditor student={editor.student} onClose={() => { setEditor(null); refresh(); }}
        onSave={(message) => { setEditor(null); setNotice(message); setPage(1); refresh(); }} />}
    </div>
  );
}
