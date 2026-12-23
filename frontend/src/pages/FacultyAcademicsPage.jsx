import React, { useEffect, useRef, useState } from 'react';
import { Link, Navigate, useNavigate, useParams } from 'react-router-dom';
import Navbar from '../components/Navbar';
import { ACADEMIC_API, academicData, sendAcademic } from '../services/academicsService';
import {
  DownloadButton,
  Notice,
  Panel,
  Resource,
  Status,
  labLabel,
  sessionLabel,
  useAcademicResource,
} from '../components/academics/AcademicUI';
import '../styles/academics.css';

const MATERIAL_ACCEPT = '.pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.c,.h,.cpp,.java,.py,.js,.html,.css,.txt,.md,.zip';

function formatBytes(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function getFileExt(name = '') {
  const idx = name.lastIndexOf('.');
  return idx >= 0 ? name.slice(idx + 1).toUpperCase() : 'FILE';
}

function facultyWeekStatus(week) {
  if (week.published != null) {
    return {
      label: 'Published',
      tone: 'good',
      desc: 'Materials available to students',
    };
  }
  const hasTitle = Boolean(week.title && week.title.trim());
  const hasMaterials = Boolean(week.workbookName) || Number(week.resourceCount || 0) > 0;
  if (hasTitle || hasMaterials) {
    return {
      label: 'Draft',
      tone: 'warn',
      desc: 'Saved but not visible to students',
    };
  }
  return {
    label: 'Not configured',
    tone: 'neutral',
    desc: 'No material configured',
  };
}

/* ============================================================================
   Shared Two-Column Faculty Classroom Shell (Assigned Classes Sidebar + Main)
   ============================================================================ */
function FacultyClassroomShell({ labs, selectedLabId, children }) {
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);

  return (
    <div className="portal-layout">
      <Navbar />
      <div className={`faculty-classroom-shell ${sidebarCollapsed ? 'collapsed' : ''}`}>
        <aside className="faculty-classes-sidebar" aria-label="My Assigned Classes">
          <div className="faculty-sidebar-head">
            {!sidebarCollapsed && (
              <div className="faculty-sidebar-title-wrap">
                <span className="faculty-sidebar-kicker">FACULTY</span>
                <h2 className="faculty-sidebar-title">My Assigned Classes</h2>
              </div>
            )}
            <button
              type="button"
              className="faculty-sidebar-toggle"
              onClick={() => setSidebarCollapsed((c) => !c)}
              title={sidebarCollapsed ? 'Expand classes sidebar' : 'Collapse classes sidebar'}
              aria-label={sidebarCollapsed ? 'Expand classes sidebar' : 'Collapse classes sidebar'}
            >
              {sidebarCollapsed ? '›' : '‹'}
            </button>
          </div>

          {!sidebarCollapsed && (
            <nav className="faculty-classes-list" aria-label="Assigned lab classes">
              {labs.map((item) => {
                const isActive = Number(selectedLabId) === Number(item.id);
                return (
                  <Link
                    key={item.id}
                    to={`/teacher/labs/${item.id}`}
                    className={`faculty-class-item ${isActive ? 'active' : ''}`}
                    aria-current={isActive ? 'page' : undefined}
                  >
                    <span className="faculty-class-icon" aria-hidden="true">
                      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                        <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
                        <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
                      </svg>
                    </span>
                    <span className="faculty-class-text">
                      <span className="faculty-class-name">{item.name}</span>
                      <span className="faculty-class-meta">
                        {item.branch} · {item.year} · Sec {item.section}
                      </span>
                    </span>
                  </Link>
                );
              })}
            </nav>
          )}
        </aside>

        <main className="faculty-classroom-main">{children}</main>
      </div>
    </div>
  );
}

/* ============================================================================
   PAGE 1: Selected Class & Full-Width Week Rows (/teacher/labs/:labId)
   ============================================================================ */
function TeacherLabWeeksView({ labId }) {
  const navigate = useNavigate();
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  const result = useAcademicResource(`${ACADEMIC_API}/labs/${labId}`, revision);
  const refresh = () => setRevision((r) => r + 1);

  async function handleAddWeek() {
    const enteredTitle = window.prompt('Enter title for the new week (optional — you can also edit it later):');
    if (enteredTitle === null) return;

    setBusy(true);
    setNotice('');
    setError('');
    try {
      const created = await sendAcademic(`${ACADEMIC_API}/faculty/labs/${labId}/weeks/next`, {}, 'POST');
      if (enteredTitle.trim()) {
        await sendAcademic(
          `${ACADEMIC_API}/faculty/labs/${labId}/weeks/${created.id}`,
          { title: enteredTitle.trim(), version: created.version ?? 0 },
          'PATCH',
        );
      }
      setNotice(`Week ${created.week} created as Draft.`);
      refresh();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Resource result={result} loadingText="Loading lab weeks…">
      {({ lab, weeks }) => (
        <div className="faculty-main-inner">
          <nav className="academic-breadcrumb" aria-label="Faculty navigation">
            <span>My Assigned Classes</span>
            <span aria-hidden="true">/</span>
            <span>{lab.name}</span>
          </nav>

          <header className="faculty-class-header">
            <div>
              <h1 className="portal-title" style={{ margin: 0 }}>
                {lab.name} – {lab.year} {lab.section}
              </h1>
              <p className="academic-meta-line" style={{ marginTop: '0.25rem' }}>
                {lab.branch} · {sessionLabel(lab.sessionYear)} · Sem {lab.semester} · Manage weekly lab materials and publishing
              </p>
            </div>
            <Status tone="info">{weeks.length} / 12 Weeks</Status>
          </header>

          <Notice error>{error}</Notice>
          <Notice>{notice}</Notice>

          {weeks.length === 0 ? (
            <Panel>
              <div className="academic-empty">
                <p style={{ margin: 0 }}>No weeks found for this lab.</p>
                <button type="button" className="btn-primary" disabled={busy} onClick={handleAddWeek}>
                  + Add Week
                </button>
              </div>
            </Panel>
          ) : (
            <>
              <div className="student-weeks-list" role="list">
                {weeks.map((week) => {
                  const status = facultyWeekStatus(week);
                  const hasTitle = Boolean(week.title && week.title.trim());

                  return (
                    <div key={week.id} className="student-week-row-card" role="listitem">
                      <button
                        type="button"
                        className="student-week-row-btn"
                        onClick={() => navigate(`/teacher/labs/${lab.id}/weeks/${week.id}`)}
                      >
                        <div className="student-week-row-left">
                          <span className="student-week-row-icon" aria-hidden="true">
                            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                              <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20" />
                              <path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z" />
                            </svg>
                          </span>
                          <div className="student-week-row-text">
                            <span className="student-week-row-title">
                              Week {week.week} – {hasTitle ? week.title : 'Not configured'}
                            </span>
                            <span className="student-week-row-sub">{status.desc}</span>
                          </div>
                        </div>

                        <div className="student-week-row-right">
                          <Status tone={status.tone}>{status.label}</Status>
                          <svg
                            className="student-week-chevron"
                            width="16"
                            height="16"
                            viewBox="0 0 24 24"
                            fill="none"
                            stroke="currentColor"
                            strokeWidth="2.2"
                            strokeLinecap="round"
                            strokeLinejoin="round"
                            aria-hidden="true"
                          >
                            <polyline points="9 18 15 12 9 6" />
                          </svg>
                        </div>
                      </button>
                    </div>
                  );
                })}
              </div>

              <div className="faculty-add-week-bar">
                <button
                  type="button"
                  className="btn-secondary"
                  disabled={busy || weeks.length >= 12}
                  onClick={handleAddWeek}
                  title={weeks.length >= 12 ? 'You can create a maximum of 12 weeks for this lab.' : 'Add a new week'}
                >
                  {busy ? 'Adding…' : '+ Add Week'}
                </button>
                {weeks.length >= 12 && (
                  <span className="academic-muted" style={{ fontSize: '0.84rem' }}>
                    You can create a maximum of 12 weeks for this lab.
                  </span>
                )}
              </div>
            </>
          )}
        </div>
      )}
    </Resource>
  );
}

/* ============================================================================
   PAGE 2: Minimal Week Editor (/teacher/labs/:labId/weeks/:weekId)
   ============================================================================ */
function MaterialFileIcon({ filename }) {
  const isPdf = String(filename || '').toLowerCase().endsWith('.pdf');
  return (
    <svg
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke={isPdf ? '#dc2626' : '#64748b'}
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      style={{ flexShrink: 0 }}
    >
      <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
      <polyline points="14 2 14 8 20 8" />
      <line x1="16" y1="13" x2="8" y2="13" />
      <line x1="16" y1="17" x2="8" y2="17" />
    </svg>
  );
}

function MinimalWeekEditorForm({ lab, week, resources: initialResources, submissionCount, onReload }) {
  const navigate = useNavigate();
  const fileInputRef = useRef(null);
  const replaceInputRef = useRef(null);

  const [title, setTitle] = useState(week.title || '');
  const [resources, setResources] = useState(initialResources || []);
  const [replacingId, setReplacingId] = useState(null);
  const [openMenuId, setOpenMenuId] = useState(null);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  useEffect(() => {
    setTitle(week.title || '');
    setResources(initialResources || []);
    setOpenMenuId(null);
  }, [week.id, week.title, week.version, initialResources]);

  useEffect(() => {
    if (openMenuId == null) return undefined;
    const close = () => setOpenMenuId(null);
    document.addEventListener('click', close);
    return () => document.removeEventListener('click', close);
  }, [openMenuId]);

  const isPublished = week.published != null;
  const hasSubmissions = Number(submissionCount || 0) > 0;
  const hasMaterial = resources.length > 0 || Boolean(week.workbookName);

  async function uploadFiles(fileList) {
    const files = Array.from(fileList || []);
    if (files.length === 0) return;

    setUploading(true);
    setError('');
    setNotice('');
    try {
      const form = new FormData();
      files.forEach((file) => form.append('files', file));
      const updated = await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${week.id}/resources`, form, 'POST');
      setResources(Array.isArray(updated) ? updated : []);
      setNotice(`Uploaded ${files.length === 1 ? files[0].name : `${files.length} files`}.`);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setUploading(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
    }
  }

  async function handleRemoveResource(resource) {
    if (!window.confirm(`Delete ${resource.originalFilename}?`)) {
      return;
    }
    setUploading(true);
    setError('');
    setNotice('');
    try {
      await academicData(`${ACADEMIC_API}/faculty/resources/${resource.id}`, { method: 'DELETE' });
      setResources((prev) => prev.filter((item) => item.id !== resource.id));
      setNotice(`Deleted ${resource.originalFilename}.`);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setUploading(false);
    }
  }

  function startReplaceResource(resourceId) {
    setReplacingId(resourceId);
    if (replaceInputRef.current) {
      replaceInputRef.current.value = '';
      replaceInputRef.current.click();
    }
  }

  async function handleReplaceSelected(event) {
    const nextFile = event.target.files?.[0];
    const targetId = replacingId;
    setReplacingId(null);
    if (!nextFile || !targetId) return;

    setUploading(true);
    setError('');
    setNotice('');
    try {
      await academicData(`${ACADEMIC_API}/faculty/resources/${targetId}`, { method: 'DELETE' });
      const form = new FormData();
      form.append('files', nextFile);
      const updated = await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${week.id}/resources`, form, 'POST');
      setResources(Array.isArray(updated) ? updated : []);
      setNotice(`Replaced material with ${nextFile.name}.`);
    } catch (failure) {
      setError(failure.message);
      onReload();
    } finally {
      setUploading(false);
      if (replaceInputRef.current) replaceInputRef.current.value = '';
    }
  }

  async function handleSaveDraft() {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(
        `${ACADEMIC_API}/faculty/labs/${lab.id}/weeks/${week.id}`,
        { title, version: week.version },
        'PATCH',
      );
      setNotice('Draft saved.');
      onReload();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function handlePublish() {
    const trimmed = title.trim();
    if (!trimmed) {
      setError('Enter a week title before publishing.');
      return;
    }
    if (!hasMaterial) {
      setError('Upload lab material before publishing.');
      return;
    }

    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(
        `${ACADEMIC_API}/faculty/labs/${lab.id}/weeks/${week.id}/publish`,
        { title: trimmed, version: week.version },
        'PUT',
      );
      setNotice(isPublished ? 'Changes published.' : 'Week published and now visible to students.');
      onReload();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function handleUnpublish() {
    if (!window.confirm(`Unpublish Week ${week.week}? It will be hidden from students, while existing submissions remain intact.`)) {
      return;
    }
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/labs/${lab.id}/weeks/${week.id}/unpublish`, {}, 'PUT');
      setNotice('Week unpublished and hidden from students.');
      onReload();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function handleDeleteWeek() {
    if (hasSubmissions) {
      setError('Cannot delete this week because student submissions already exist.');
      return;
    }
    if (!window.confirm(`Delete Week ${week.week}? Uploaded lab material will be permanently removed.`)) {
      return;
    }
    setBusy(true);
    setError('');
    try {
      await academicData(`${ACADEMIC_API}/faculty/labs/${lab.id}/weeks/${week.id}`, { method: 'DELETE' });
      navigate(`/teacher/labs/${lab.id}`, { replace: true });
    } catch (failure) {
      setError(failure.message);
      setBusy(false);
    }
  }

  return (
    <div className="faculty-main-inner">
      <nav className="academic-breadcrumb" aria-label="Week editor navigation">
        <Link to={`/teacher/labs/${lab.id}`}>{lab.name} – {lab.year} Sec {lab.section}</Link>
        <span aria-hidden="true">/</span>
        <span>Week {week.week}</span>
      </nav>

      <header className="faculty-class-header">
        <div>
          <h1 className="portal-title" style={{ margin: 0 }}>Week {week.week}</h1>
          <p className="academic-meta-line" style={{ marginTop: '0.25rem' }}>{labLabel(lab)}</p>
        </div>
        <div className="teacher-header-actions">
          <Status tone={isPublished ? 'good' : 'warn'}>{isPublished ? 'Published' : 'Draft'}</Status>
          <Link className="btn-secondary" to={`/teacher/labs/${lab.id}`}>
            ← Back to Weeks
          </Link>
        </div>
      </header>

      <div className="teacher-editor-shell">
        <Notice tone="bad" message={error} onClose={() => setError('')} />
        <Notice tone="good" message={notice} onClose={() => setNotice('')} />

        <Panel className="teacher-editor-card">
          <div className="academic-panel-body teacher-editor-body">
            {/* 1. Week Title */}
            <div className="teacher-editor-section">
              <label htmlFor="teacher-week-title" className="teacher-editor-label">
                Week Title
              </label>
              <input
                id="teacher-week-title"
                type="text"
                className="teacher-title-input"
                maxLength={150}
                placeholder="e.g., Introduction to Data Science"
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                disabled={busy}
              />
            </div>

            {/* 2. Upload Lab Materials */}
            <div className="teacher-editor-section">
              <label className="teacher-editor-label">
                Lab Materials
              </label>

              <div
                className={`teacher-dropzone teacher-dropzone-compact ${dragging ? 'dragging' : ''}`}
                onDragOver={(e) => { e.preventDefault(); if (!uploading && !busy) setDragging(true); }}
                onDragLeave={() => setDragging(false)}
                onDrop={(e) => {
                  e.preventDefault();
                  setDragging(false);
                  if (!uploading && !busy) uploadFiles(e.dataTransfer?.files);
                }}
              >
                <svg
                  width="22"
                  height="22"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="#64748b"
                  strokeWidth="2"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  aria-hidden="true"
                >
                  <path d="M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242" />
                  <path d="M12 12v9" />
                  <path d="m16 16-4-4-4 4" />
                </svg>
                <p className="teacher-dropzone-title">Upload Files</p>
                <p className="teacher-dropzone-hint">Choose one or multiple files</p>
                <input
                  ref={fileInputRef}
                  type="file"
                  multiple
                  accept={MATERIAL_ACCEPT}
                  disabled={uploading || busy}
                  style={{ display: 'none' }}
                  onChange={(e) => uploadFiles(e.target.files)}
                />
                <input
                  ref={replaceInputRef}
                  type="file"
                  accept={MATERIAL_ACCEPT}
                  disabled={uploading || busy}
                  style={{ display: 'none' }}
                  onChange={handleReplaceSelected}
                />
                <button
                  type="button"
                  className="teacher-choose-files-btn"
                  disabled={uploading || busy}
                  onClick={() => fileInputRef.current?.click()}
                >
                  {uploading ? 'Uploading…' : 'Choose Files'}
                </button>
              </div>

              {/* 3. Uploaded Materials + Download All */}
              <div className="teacher-uploaded-header">
                <span className="student-week-row-subhead">Uploaded Materials ({resources.length})</span>
                <span className="academic-muted" style={{ fontSize: '0.8rem' }}>
                  {resources.length} {resources.length === 1 ? 'file' : 'files'}
                </span>
              </div>

              {resources.length > 0 ? (
                <>
                  <ul className="teacher-material-minimal-list">
                    {resources.map((res) => (
                      <li key={res.id} className="teacher-material-minimal-row">
                        <div className="teacher-material-minimal-name">
                          <MaterialFileIcon filename={res.originalFilename} />
                          <span>{res.originalFilename}</span>
                        </div>

                        <div className="teacher-material-menu-wrap" onClick={(e) => e.stopPropagation()}>
                          <button
                            type="button"
                            className="teacher-material-dots-btn"
                            disabled={uploading || busy}
                            aria-haspopup="menu"
                            aria-expanded={openMenuId === res.id}
                            aria-label={`Actions for ${res.originalFilename}`}
                            onClick={() => setOpenMenuId((prev) => (prev === res.id ? null : res.id))}
                          >
                            ⋯
                          </button>
                          {openMenuId === res.id && (
                            <div className="teacher-material-dropdown" role="menu">
                              <button
                                type="button"
                                role="menuitem"
                                className="teacher-material-dropdown-item"
                                onClick={() => {
                                  setOpenMenuId(null);
                                  startReplaceResource(res.id);
                                }}
                              >
                                Replace file
                              </button>
                              <button
                                type="button"
                                role="menuitem"
                                className="teacher-material-dropdown-item danger"
                                onClick={() => {
                                  setOpenMenuId(null);
                                  handleRemoveResource(res);
                                }}
                              >
                                Delete file
                              </button>
                            </div>
                          )}
                        </div>
                      </li>
                    ))}
                  </ul>

                  <DownloadButton
                    path={`${ACADEMIC_API}/weeks/${week.id}/resources/zip`}
                    filename={`week-${week.week}-materials.zip`}
                    className="student-download-all-btn"
                  >
                    ↓ Download All
                  </DownloadButton>
                </>
              ) : (
                <p className="academic-muted" style={{ margin: 0, fontSize: '0.88rem' }}>
                  No materials uploaded for this week yet.
                </p>
              )}
            </div>

            {/* 4. Bottom Actions */}
            <div className="teacher-editor-footer-stacked">
              <div className="teacher-editor-secondary-row">
                <div className="teacher-editor-secondary-left">
                  <button
                    type="button"
                    className="teacher-pill-btn"
                    disabled={busy || uploading}
                    onClick={handleSaveDraft}
                  >
                    Save Draft
                  </button>
                  {isPublished && (
                    <button
                      type="button"
                      className="teacher-pill-btn"
                      disabled={busy || uploading}
                      onClick={handleUnpublish}
                    >
                      Unpublish
                    </button>
                  )}
                </div>

                <button
                  type="button"
                  className="teacher-delete-link-btn"
                  disabled={busy || uploading || hasSubmissions}
                  title={hasSubmissions ? 'Cannot delete a week with student submissions' : 'Delete this week'}
                  onClick={handleDeleteWeek}
                >
                  Delete Week
                </button>
              </div>

              <button
                type="button"
                className="btn-primary teacher-primary-full-btn"
                disabled={busy || uploading}
                onClick={handlePublish}
              >
                {busy ? 'Saving…' : isPublished ? 'Update Published Week' : 'Publish Week'}
              </button>
            </div>
          </div>
        </Panel>
      </div>
    </div>
  );
}

function TeacherWeekEditorView({ labId, weekId }) {
  const [revision, setRevision] = useState(0);
  const result = useAcademicResource(`${ACADEMIC_API}/faculty/labs/${labId}/weeks/${weekId}`, revision);

  return (
    <Resource result={result} loadingText="Loading week editor…">
      {(data) => (
        <MinimalWeekEditorForm
          lab={data.lab}
          week={data.week}
          resources={data.resources || []}
          submissionCount={data.submissionCount || 0}
          onReload={() => setRevision((r) => r + 1)}
        />
      )}
    </Resource>
  );
}

/* ============================================================================
   Main Router Entry for /teacher/labs, /teacher/labs/:labId, /teacher/labs/:labId/weeks/:weekId
   ============================================================================ */
export default function FacultyAcademicsPage() {
  const { labId, weekId } = useParams();
  const labsResult = useAcademicResource(`${ACADEMIC_API}/faculty/labs`);

  if (labsResult.loading || labsResult.error) {
    return (
      <div className="portal-layout">
        <Navbar />
        <main className="portal-container academics">
          <Resource result={labsResult} loadingText="Loading assigned classes…">{() => null}</Resource>
        </main>
      </div>
    );
  }

  const labs = Array.isArray(labsResult.data) ? labsResult.data : [];
  if (labs.length === 0) {
    return (
      <div className="portal-layout">
        <Navbar />
        <main className="portal-container academics">
          <Panel>
            <p className="academic-empty">No lab courses are assigned to your account yet.</p>
          </Panel>
        </main>
      </div>
    );
  }

  if (!labId) {
    return <Navigate to={`/teacher/labs/${labs[0].id}`} replace />;
  }

  const parsedLabId = Number(labId);
  if (!Number.isInteger(parsedLabId) || parsedLabId <= 0 || !labs.some((l) => l.id === parsedLabId)) {
    return <Navigate to={`/teacher/labs/${labs[0].id}`} replace />;
  }

  return (
    <FacultyClassroomShell labs={labs} selectedLabId={parsedLabId}>
      {weekId ? (
        <TeacherWeekEditorView labId={parsedLabId} weekId={weekId} />
      ) : (
        <TeacherLabWeeksView labId={parsedLabId} />
      )}
    </FacultyClassroomShell>
  );
}
