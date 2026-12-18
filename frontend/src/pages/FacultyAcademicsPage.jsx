import React, { useEffect, useRef, useState } from 'react';
import { Link, Navigate, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { ACADEMIC_API, academicData, sendAcademic } from '../services/academicsService';
import {
  AcademicLayout,
  DownloadButton,
  Notice,
  Panel,
  Resource,
  Status,
  labLabel,
  useAcademicResource,
} from '../components/academics/AcademicUI';

const MATERIAL_ACCEPT = '.pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.c,.h,.cpp,.java,.py,.js,.html,.css,.txt,.md,.zip';

function formatBytes(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function getInitials(name = '') {
  return name
    .trim()
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part[0])
    .join('')
    .toUpperCase() || 'LB';
}

/* ============================================================================
   PAGE 1: Assigned Labs (/teacher/labs)
   ============================================================================ */
function TeacherAssignedLabsPage({ labs }) {
  const [query, setQuery] = useState('');
  const normalized = query.trim().toLowerCase();
  const visibleLabs = normalized
    ? labs.filter((lab) => `${lab.name} ${labLabel(lab)}`.toLowerCase().includes(normalized))
    : labs;

  return (
    <AcademicLayout
      title="My Labs"
      description="Select an assigned laboratory course to manage weekly materials and publication status."
      navigation={(
        <>
          <Link to="/teacher/dashboard">Teacher Dashboard</Link>
          <span aria-hidden="true">›</span>
          <span>My Labs</span>
        </>
      )}
    >
      {labs.length === 0 ? (
        <Panel>
          <p className="academic-empty">No lab courses are assigned to your account yet.</p>
        </Panel>
      ) : (
        <div className="teacher-labs-section">
          {labs.length > 3 && (
            <div className="teacher-labs-toolbar">
              <div className="academic-search">
                <svg className="academic-search-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                  <circle cx="11" cy="11" r="8" />
                  <path d="M21 21l-4.35-4.35" />
                </svg>
                <input
                  type="search"
                  aria-label="Filter assigned labs"
                  placeholder="Search labs by course, department, year, semester or section"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                />
              </div>
              <span className="student-count-pill">{visibleLabs.length} {visibleLabs.length === 1 ? 'Lab' : 'Labs'}</span>
            </div>
          )}

          {visibleLabs.length === 0 ? (
            <Panel>
              <p className="academic-empty">No assigned labs match "{query}".</p>
            </Panel>
          ) : (
            <div className="teacher-labs-grid">
              {visibleLabs.map((lab) => {
                const totalWeeks = Number(lab.weekCount || 0);
                const publishedWeeks = Number(lab.publishedCount || 0);
                return (
                  <Link
                    key={lab.id}
                    to={`/teacher/labs/${lab.id}`}
                    className="student-lab-card teacher-lab-card"
                  >
                    <div className="teacher-lab-card-top">
                      <div className="academic-branch-icon">{getInitials(lab.name)}</div>
                      <div style={{ flex: '1 1 auto', minWidth: 0 }}>
                        <h2 className="student-lab-card-title">{lab.name}</h2>
                        <p className="teacher-lab-card-meta">{labLabel(lab)}</p>
                      </div>
                    </div>

                    <div className="teacher-lab-card-footer">
                      <span className="academic-muted" style={{ fontSize: '0.82rem' }}>
                        {totalWeeks > 0
                          ? `${totalWeeks === 1 ? '1 week' : `${totalWeeks} weeks`} · ${publishedWeeks} published`
                          : 'Open to initialize 12 default weeks'}
                      </span>
                      <span className="teacher-card-cta">
                        Open Lab <span aria-hidden="true">→</span>
                      </span>
                    </div>
                  </Link>
                );
              })}
            </div>
          )}
        </div>
      )}
    </AcademicLayout>
  );
}

/* ============================================================================
   PAGE 2: Teacher Lab Workspace (/teacher/labs/:labId)
   ============================================================================ */
function TeacherLabWorkspacePage({ labId }) {
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [deletingId, setDeletingId] = useState(null);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  const result = useAcademicResource(`${ACADEMIC_API}/labs/${labId}`, revision);
  const refresh = () => setRevision((r) => r + 1);

  async function handleCreateWeek() {
    setBusy(true);
    setNotice('');
    setError('');
    try {
      const created = await sendAcademic(`${ACADEMIC_API}/faculty/labs/${labId}/weeks/next`, {}, 'POST');
      setNotice(`Week ${created.week} created as Draft.`);
      refresh();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function handleDeleteWeek(week) {
    if (Number(week.submissionCount) > 0) {
      setError(`Cannot delete Week ${week.week} because students have already submitted work.`);
      return;
    }
    const label = week.title?.trim() ? `Week ${week.week} (${week.title.trim()})` : `Week ${week.week}`;
    if (!window.confirm(`Delete ${label}? Any uploaded material for this week will be removed.`)) {
      return;
    }
    setDeletingId(week.id);
    setNotice('');
    setError('');
    try {
      await academicData(`${ACADEMIC_API}/faculty/labs/${labId}/weeks/${week.id}`, { method: 'DELETE' });
      setNotice(`Deleted Week ${week.week}.`);
      refresh();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setDeletingId(null);
    }
  }

  return (
    <Resource result={result} loadingText="Loading lab weeks…">
      {({ lab, weeks }) => (
        <AcademicLayout
          title={lab.name}
          metaLine={labLabel(lab)}
          actions={(
            <div className="teacher-header-actions">
              <Link className="btn-secondary" to="/teacher/labs">
                ← Back to My Labs
              </Link>
              <button
                type="button"
                className="btn-primary"
                disabled={busy}
                onClick={handleCreateWeek}
              >
                {busy ? 'Creating…' : '+ Create Week'}
              </button>
            </div>
          )}
          navigation={(
            <>
              <Link to="/teacher/labs">My Labs</Link>
              <span aria-hidden="true">›</span>
              <span>{lab.name}</span>
            </>
          )}
        >
          <div className="teacher-workspace-stack">
            <Notice tone="bad" message={error} onClose={() => setError('')} />
            <Notice tone="good" message={notice} onClose={() => setNotice('')} />

            {weeks.length === 0 ? (
              <Panel>
                <div className="academic-empty">
                  <p style={{ margin: '0 0 0.75rem' }}>No weeks found for this lab.</p>
                  <button type="button" className="btn-primary" disabled={busy} onClick={handleCreateWeek}>
                    + Create Week
                  </button>
                </div>
              </Panel>
            ) : (
              <div className="teacher-weeks-grid">
                {weeks.map((week) => {
                  const isPublished = week.published != null;
                  const hasSubmissions = Number(week.submissionCount || 0) > 0;
                  const hasTitle = Boolean(week.title && week.title.trim());

                  return (
                    <article key={week.id} className="teacher-week-card">
                      <div className="teacher-week-card-head">
                        <span className="student-week-badge">Week {week.week}</span>
                        <Status dot tone={isPublished ? 'good' : 'warn'}>
                          {isPublished ? 'Published' : 'Draft'}
                        </Status>
                      </div>

                      <h2 className={`teacher-week-card-title ${hasTitle ? '' : 'untitled'}`}>
                        {hasTitle ? week.title : 'Not configured yet'}
                      </h2>

                      <div className="teacher-week-card-actions">
                        <Link
                          to={`/teacher/labs/${lab.id}/weeks/${week.id}`}
                          className="btn-secondary teacher-week-edit-btn"
                        >
                          Edit
                        </Link>
                        <button
                          type="button"
                          className="teacher-week-delete-btn"
                          disabled={hasSubmissions || deletingId === week.id}
                          title={hasSubmissions ? 'Cannot delete a week with student submissions' : `Delete Week ${week.week}`}
                          onClick={() => handleDeleteWeek(week)}
                        >
                          {deletingId === week.id ? 'Deleting…' : 'Delete'}
                        </button>
                      </div>
                    </article>
                  );
                })}
              </div>
            )}
          </div>
        </AcademicLayout>
      )}
    </Resource>
  );
}

/* ============================================================================
   PAGE 3: Minimal Week Editor (/teacher/labs/:labId/weeks/:weekId)
   ============================================================================ */
function MinimalWeekEditorForm({ lab, week, resources: initialResources, submissionCount, onReload }) {
  const navigate = useNavigate();
  const fileInputRef = useRef(null);
  const replaceInputRef = useRef(null);

  const [title, setTitle] = useState(week.title || '');
  const [resources, setResources] = useState(initialResources || []);
  const [replacingId, setReplacingId] = useState(null);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  useEffect(() => {
    setTitle(week.title || '');
    setResources(initialResources || []);
  }, [week.id, week.title, week.version, initialResources]);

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
    setUploading(true);
    setError('');
    setNotice('');
    try {
      await academicData(`${ACADEMIC_API}/faculty/resources/${resource.id}`, { method: 'DELETE' });
      setResources((prev) => prev.filter((item) => item.id !== resource.id));
      setNotice(`Removed ${resource.originalFilename}.`);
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
    <AcademicLayout
      title={`Week ${week.week}`}
      metaLine={`${lab.name} · ${labLabel(lab)}`}
      actions={(
        <div className="teacher-header-actions">
          <Status dot tone={isPublished ? 'good' : 'warn'}>
            {isPublished ? 'Published' : 'Draft'}
          </Status>
          <Link className="btn-secondary" to={`/teacher/labs/${lab.id}`}>
            ← Back to Lab
          </Link>
        </div>
      )}
      navigation={(
        <>
          <Link to="/teacher/labs">My Labs</Link>
          <span aria-hidden="true">›</span>
          <Link to={`/teacher/labs/${lab.id}`}>{lab.name}</Link>
          <span aria-hidden="true">›</span>
          <span>Week {week.week}</span>
        </>
      )}
    >
      <div className="teacher-editor-shell">
        <Notice tone="bad" message={error} onClose={() => setError('')} />
        <Notice tone="good" message={notice} onClose={() => setNotice('')} />

        <Panel className="teacher-editor-card">
          <div className="academic-panel-body teacher-editor-body">
            {/* A. Week Title */}
            <div className="teacher-editor-section">
              <label htmlFor="teacher-week-title" className="teacher-editor-label">
                Week Title <span className="teacher-required-mark">*</span>
              </label>
              <input
                id="teacher-week-title"
                type="text"
                className="teacher-title-input"
                maxLength={150}
                required
                placeholder={`Week ${week.week} – Introduction to Data Structures`}
                value={title}
                onChange={(e) => setTitle(e.target.value)}
              />
            </div>

            {/* B. Upload Lab Material */}
            <div className="teacher-editor-section">
              <span className="teacher-editor-label">
                Upload Lab Material <span className="teacher-required-mark">*</span>
              </span>

              <div
                className={`teacher-dropzone ${dragging ? 'dragging' : ''}`}
                onDragOver={(e) => {
                  e.preventDefault();
                  if (!uploading && !busy) setDragging(true);
                }}
                onDragLeave={() => setDragging(false)}
                onDrop={(e) => {
                  e.preventDefault();
                  setDragging(false);
                  if (!uploading && !busy) uploadFiles(e.dataTransfer?.files);
                }}
              >
                <input
                  ref={fileInputRef}
                  type="file"
                  multiple
                  accept={MATERIAL_ACCEPT}
                  disabled={uploading || busy}
                  className="student-multi-file-input"
                  onChange={(e) => uploadFiles(e.target.files)}
                />
                <input
                  ref={replaceInputRef}
                  type="file"
                  accept={MATERIAL_ACCEPT}
                  disabled={uploading || busy}
                  className="student-multi-file-input"
                  onChange={handleReplaceSelected}
                />

                <p className="teacher-dropzone-title">
                  {uploading ? 'Uploading lab material…' : 'Drag and drop lab material here'}
                </p>
                <p className="teacher-dropzone-hint">
                  PDF, DOC, DOCX, PPT, PPTX, or approved lab files up to 25 MB
                </p>
                <button
                  type="button"
                  className="btn-secondary"
                  disabled={uploading || busy}
                  onClick={() => fileInputRef.current?.click()}
                >
                  Browse Files
                </button>
              </div>

              {resources.length > 0 && (
                <ul className="teacher-material-list" aria-label="Uploaded lab materials">
                  {resources.map((res) => (
                    <li key={res.id} className="teacher-material-item">
                      <div className="teacher-material-meta">
                        <strong className="teacher-material-name">{res.originalFilename}</strong>
                        <span className="teacher-material-size">{formatBytes(res.fileSize)}</span>
                      </div>
                      <div className="teacher-material-actions">
                        <DownloadButton path={`${ACADEMIC_API}/resources/${res.id}/download`} filename={res.originalFilename}>
                          Download
                        </DownloadButton>
                        <button
                          type="button"
                          className="btn-secondary"
                          disabled={uploading || busy}
                          onClick={() => startReplaceResource(res.id)}
                        >
                          Replace
                        </button>
                        <button
                          type="button"
                          className="teacher-material-remove-btn"
                          disabled={uploading || busy}
                          onClick={() => handleRemoveResource(res)}
                        >
                          Remove
                        </button>
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </div>

            {/* C. Publish / Save / Unpublish / Delete Actions */}
            <div className="teacher-editor-footer">
              <div className="teacher-editor-footer-left">
                <button
                  type="button"
                  className="teacher-week-delete-btn"
                  disabled={hasSubmissions || busy || uploading}
                  title={hasSubmissions ? 'Cannot delete a week that already has student submissions' : `Delete Week ${week.week}`}
                  onClick={handleDeleteWeek}
                >
                  Delete Week
                </button>
              </div>

              <div className="teacher-editor-footer-right">
                {isPublished ? (
                  <>
                    <button
                      type="button"
                      className="btn-secondary"
                      disabled={busy || uploading}
                      onClick={handleUnpublish}
                    >
                      Unpublish
                    </button>
                    <button
                      type="button"
                      className="btn-primary"
                      disabled={busy || uploading}
                      onClick={handlePublish}
                    >
                      {busy ? 'Saving…' : 'Update & Republish'}
                    </button>
                  </>
                ) : (
                  <>
                    <button
                      type="button"
                      className="btn-secondary"
                      disabled={busy || uploading}
                      onClick={handleSaveDraft}
                    >
                      Save Draft
                    </button>
                    <button
                      type="button"
                      className="btn-primary"
                      disabled={busy || uploading}
                      onClick={handlePublish}
                    >
                      {busy ? 'Publishing…' : 'Publish'}
                    </button>
                  </>
                )}
              </div>
            </div>
          </div>
        </Panel>
      </div>
    </AcademicLayout>
  );
}

function TeacherWeekEditorPage({ labId, weekId }) {
  const [revision, setRevision] = useState(0);
  const result = useAcademicResource(`${ACADEMIC_API}/faculty/labs/${labId}/weeks/${weekId}`, revision);

  return (
    <Resource result={result} loadingText="Loading week editor…">
      {({ lab, week, resources, submissionCount }) => (
        <MinimalWeekEditorForm
          lab={lab}
          week={week}
          resources={resources}
          submissionCount={submissionCount}
          onReload={() => setRevision((r) => r + 1)}
        />
      )}
    </Resource>
  );
}

/* ============================================================================
   MAIN ROUTER DISPATCHER
   ============================================================================ */
export default function FacultyAcademicsPage() {
  const { labId, weekId } = useParams();
  const [searchParams] = useSearchParams();
  const labsResult = useAcademicResource(`${ACADEMIC_API}/faculty/labs`);

  const legacyLabParam = searchParams.get('lab');
  if (!labId && legacyLabParam && /^\d+$/.test(legacyLabParam)) {
    return <Navigate to={`/teacher/labs/${legacyLabParam}`} replace />;
  }

  if (labId && weekId) {
    return <TeacherWeekEditorPage labId={labId} weekId={weekId} />;
  }

  if (labId) {
    return <TeacherLabWorkspacePage labId={labId} />;
  }

  return (
    <Resource result={labsResult} loadingText="Loading your assigned labs…">
      {(labs) => <TeacherAssignedLabsPage labs={labs} />}
    </Resource>
  );
}
