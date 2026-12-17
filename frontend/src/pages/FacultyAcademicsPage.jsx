import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import AcademicTracker from '../components/academics/AcademicTracker';
import {
  AcademicLayout, AcademicTable, DownloadButton, Field, Notice, Panel, Resource, Status,
  istInput, istTime, labLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

const RESOURCE_TYPES = [
  ['LAB_MANUAL', 'Lab Manual (PDF)'],
  ['SOURCE_CODE', 'Source Code'],
  ['README', 'README / Guide'],
  ['SAMPLE_OUTPUT', 'Sample Output'],
  ['OTHER', 'Other Resource'],
];

function formatBytes(bytes) {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function StudentPreviewPanel({ lab, week, onClose }) {
  const resourcesResult = useAcademicResource(`${ACADEMIC_API}/weeks/${week.id}/resources`);
  const needsCode = Boolean(week.requireCode);
  const needsPdf = Boolean(week.requirePdf);

  return (
    <Panel
      className="student-week-detail-panel"
      title={`View Lab · Week ${week.week} · ${week.title}`}
      subtitle={`Previewing how students in ${labLabel(lab)} see this week`}
      actions={(
        <div className="student-header-status-group">
          {week.deadline && (
            <span className="student-header-deadline">
              Due {istTime(week.deadline)} IST
            </span>
          )}
          <Status dot tone={week.published ? 'good' : 'warn'}>
            {week.published ? 'Published (Visible to students)' : 'Draft (Hidden from students)'}
          </Status>
          <button type="button" className="btn-secondary" onClick={onClose}>Close Preview</button>
        </div>
      )}
    >
      <div className="academic-panel-body academic-detail">
        {week.instructions && (
          <div className="student-section-block">
            <h3 className="student-block-label">Instructions</h3>
            <p className="academic-instructions">{week.instructions}</p>
          </div>
        )}

        {week.workbookName && (
          <div className="student-resource-box">
            <div>
              <span className="student-block-label">Reference Workbook</span>
              <p className="academic-muted">{week.workbookName}</p>
            </div>
            <DownloadButton path={`${ACADEMIC_API}/weeks/${week.id}/workbook`} filename={week.workbookName}>
              Download Excel workbook
            </DownloadButton>
          </div>
        )}

        <Resource result={resourcesResult} loadingText="Loading lab resources…">{(items) => (
          items.length > 0 ? (
            <div className="student-section-block">
              <h3 className="student-block-label">Lab Resources / Download Materials</h3>
              <div className="academic-stack" style={{ gap: '0.5rem' }}>
                {items.map((res) => (
                  <div key={res.id} className="student-resource-box">
                    <div>
                      <strong>{res.displayName}</strong>
                      <p className="academic-muted" style={{ margin: '0.15rem 0 0' }}>
                        {res.originalFilename} · {res.resourceType} · {formatBytes(res.fileSize)}
                      </p>
                    </div>
                    <DownloadButton path={`${ACADEMIC_API}/resources/${res.id}/download`} filename={res.originalFilename}>
                      Download
                    </DownloadButton>
                  </div>
                ))}
              </div>
            </div>
          ) : null
        )}</Resource>

        <div className="student-upload-box" style={{ opacity: 0.85 }}>
          <div className="student-upload-box-head">
            <div>
              <h3 className="student-upload-title">Upload Lab Files (Student Submission Preview)</h3>
              <p className="student-upload-subtitle">
                {needsCode && needsPdf
                  ? 'Students must attach both C source (.c) and PDF report (.pdf) to submit.'
                  : needsCode
                    ? 'Students must attach a C source file (.c) to submit.'
                    : needsPdf
                      ? 'Students must attach a PDF report (.pdf) to submit.'
                      : 'Students can attach assignment files.'}
                {week.allowLate ? ' Late submissions are allowed.' : ' Late submissions are disabled.'}
              </p>
            </div>
          </div>
          <div className="student-upload-actions">
            <button type="button" className="btn-admin-add-user student-submit-cta" disabled>
              Submit work (Preview)
            </button>
          </div>
        </div>
      </div>
    </Panel>
  );
}

function WeekResourcesPanel({ week, onClose }) {
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const result = useAcademicResource(`${ACADEMIC_API}/weeks/${week.id}/resources`, revision);

  async function upload(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const files = form.elements.files?.files;
    if (!files || files.length === 0) return;
    const data = new FormData();
    Array.from(files).forEach((f) => data.append('files', f));
    const type = form.elements.resourceType?.value;
    if (type) data.append('resourceType', type);
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${week.id}/resources`, data, 'POST');
      form.reset();
      setNotice('Resources uploaded.');
      setRevision((v) => v + 1);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  async function remove(resource) {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/resources/${resource.id}`, {}, 'DELETE');
      setNotice(`Removed "${resource.originalFilename}".`);
      setRevision((v) => v + 1);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel
      title={`Week ${week.week} Resources`}
      subtitle="Upload PDF lab manuals, source files, READMEs, and sample outputs for students."
      actions={<button type="button" className="btn-secondary" onClick={onClose}>Close</button>}
    >
      <form className="academic-panel-body academic-form" onSubmit={upload}>
        <div className="academic-row">
          <Field label="Resource files (.pdf, .c, .h, .html, .css, .js, .py, .txt, .md, .zip)">
            <input
              type="file"
              name="files"
              multiple
              accept=".pdf,.c,.h,.html,.css,.js,.py,.txt,.md,.zip"
              required
              disabled={busy}
            />
          </Field>
          <Field label="Category">
            <select name="resourceType" className="form-select" defaultValue="">
              <option value="">Auto-detect by file</option>
              {RESOURCE_TYPES.map(([val, label]) => <option key={val} value={val}>{label}</option>)}
            </select>
          </Field>
          <button type="submit" className="btn-admin-add-user" disabled={busy}>
            {busy ? 'Uploading…' : 'Upload Resources'}
          </button>
        </div>
        <Notice>{notice}</Notice>
        <Notice error>{error}</Notice>
      </form>
      <Resource result={result} loadingText="Loading week resources…">{(items) => (
        <AcademicTable
          rows={items}
          empty="No resources attached to this week yet."
          columns={[
            ['File', (r) => <><strong>{r.displayName}</strong><small>{r.originalFilename}</small></>],
            ['Type', (r) => <Status tone="neutral">{r.resourceType}</Status>],
            ['Size', (r) => formatBytes(r.fileSize)],
            ['Actions', (r) => (
              <div className="academic-row">
                <DownloadButton path={`${ACADEMIC_API}/resources/${r.id}/download`} filename={r.originalFilename}>
                  Download
                </DownloadButton>
                <button type="button" className="btn-secondary" disabled={busy} onClick={() => remove(r)}>
                  Delete
                </button>
              </div>
            )],
          ]}
        />
      )}</Resource>
    </Panel>
  );
}

function WeekEditor({ lab, week, onFinish }) {
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function save(event) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const date = form.get('deadline');
    const details = {
      week: Number(week?.published ? week.week : form.get('week')),
      title: form.get('title'), instructions: form.get('instructions'),
      deadline: date ? Date.parse(`${date}+05:30`) : null,
      requireCode: form.has('code'), requirePdf: form.has('pdf'), allowLate: form.has('late'),
      publish: event.nativeEvent.submitter?.value === 'publish', version: week?.version,
    };
    const request = new FormData();
    request.append('details', new Blob([JSON.stringify(details)], { type: 'application/json' }));
    if (form.get('workbook')?.size) request.append('workbook', form.get('workbook'));
    const path = `${ACADEMIC_API}/faculty/labs/${lab.id}/weeks${week ? `/${week.id}` : ''}`;
    setBusy(true);
    setError('');
    try {
      await sendAcademic(path, request, week ? 'PUT' : 'POST');
      onFinish(details.publish ? 'Week published.' : week?.published ? 'Week updated.' : 'Draft saved.');
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }

  return <Panel title={week ? `Edit week ${week.week}` : 'Create week'} actions={
    <button className="btn-secondary" type="button" disabled={busy} onClick={() => onFinish()}>Cancel</button>}>
    <form className="academic-panel-body academic-form" onSubmit={save}>
      <div className="academic-row">
        <Field label="Week"><input className="form-input" name="week" type="number" min="1" max="26"
          required defaultValue={week?.week} readOnly={Boolean(week?.published)} /></Field>
        <Field label="Title"><input className="form-input" name="title" required maxLength={150} defaultValue={week?.title} /></Field>
        <Field label="Deadline (IST)"><input className="form-input" type="datetime-local" name="deadline"
          required={Boolean(week?.published)} defaultValue={istInput(week?.deadline)} /></Field>
      </div>
      {!week?.published && <p className="academic-muted">Leave the deadline blank to give students seven days from publication.</p>}
      <Field label="Instructions"><textarea className="form-input" name="instructions" required
        maxLength={8000} defaultValue={week?.instructions} /></Field>
      <Field label={week?.workbookName ? `Replace workbook (${week.workbookName})` : 'Excel workbook (.xlsx, optional)'}>
        <input name="workbook" type="file" accept=".xlsx" />
      </Field>
      <div className="academic-checks">
        <label><input name="code" type="checkbox" defaultChecked={week ? Boolean(week.requireCode) : true} />Require C code</label>
        <label><input name="pdf" type="checkbox" defaultChecked={week ? Boolean(week.requirePdf) : true} />Require PDF</label>
        <label><input name="late" type="checkbox" defaultChecked={Boolean(week?.allowLate)} />Accept late work</label>
      </div>
      <Notice error>{error}</Notice>
      <div className="academic-row">
        <button className={week?.published ? 'btn-admin-add-user' : 'btn-secondary'} type="submit" value="save" disabled={busy}>
          {week?.published ? 'Save changes' : 'Save draft'}
        </button>
        {!week?.published && <button className="btn-admin-add-user" type="submit" value="publish" disabled={busy}>Publish week</button>}
      </div>
    </form>
  </Panel>;
}

function LabWeeks({ labId, labs }) {
  const [revision, setRevision] = useState(0);
  const [editor, setEditor] = useState(null);
  const [tracking, setTracking] = useState(null);
  const [resourcesWeek, setResourcesWeek] = useState(null);
  const [previewWeek, setPreviewWeek] = useState(null);
  const [copying, setCopying] = useState(null);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const result = useAcademicResource(`${ACADEMIC_API}/labs/${labId}`, revision);
  async function copyWeek(event) {
    event.preventDefault();
    setError('');
    setBusy(true);
    const target = new FormData(event.currentTarget).get('lab');
    try {
      await sendAcademic(`${ACADEMIC_API}/faculty/weeks/${copying.id}/copy/${target}`, {});
      setNotice('Draft copied. Open the target lab to set its deadline and publish.');
      setCopying(null);
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <>
    <Notice>{notice}</Notice>
    <Notice error>{error}</Notice>
    <Resource result={result} loadingText="Loading lab schedule…">{({ lab, weeks }) => {
      const targets = labs.filter((item) => item.id !== lab.id &&
        item.sessionYear === lab.sessionYear && item.semester === lab.semester);
      return <>
        <Panel
          title={lab.name}
          subtitle={labLabel(lab)}
          badge={`${weeks.length} ${weeks.length === 1 ? 'week' : 'weeks'}`}
          actions={(
            <button
              type="button"
              className="btn-admin-add-user"
              onClick={() => { setEditor({}); setCopying(null); setTracking(null); setNotice(''); }}
            >
              + Create week
            </button>
          )}
        >
          <AcademicTable
            rows={weeks}
            empty="Create the first week for this lab."
            columns={[
              ['Week', (week) => <span className="academic-mono-tag">W{week.week}</span>],
              ['Title', (week) => <strong>{week.title}</strong>],
              ['Status', (week) => <Status dot tone={week.published ? 'good' : 'neutral'}>{week.published ? 'Published' : 'Draft'}</Status>],
              ['Deadline (IST)', (week) => istTime(week.deadline)],
              ['Actions', (week) => <div className="academic-row">
                <button type="button" className="btn-table-action" onClick={() => { setPreviewWeek({ lab, week }); setEditor(null); setCopying(null); setTracking(null); setResourcesWeek(null); }}>View Lab</button>
                <button type="button" className="btn-table-action" onClick={() => { setEditor({ week }); setCopying(null); setTracking(null); setResourcesWeek(null); setPreviewWeek(null); }}>Edit</button>
                <button type="button" className="btn-table-action" onClick={() => { setResourcesWeek(week); setEditor(null); setCopying(null); setTracking(null); setPreviewWeek(null); }}>Resources</button>
                {week.published && <button type="button" className="btn-table-action" onClick={() => { setTracking(week.id); setEditor(null); setCopying(null); setResourcesWeek(null); setPreviewWeek(null); }}>Submissions</button>}
                {targets.length > 0 && <button type="button" className="btn-table-action" onClick={() => { setCopying(week); setEditor(null); setTracking(null); setResourcesWeek(null); setPreviewWeek(null); }}>Copy</button>}
              </div>],
            ]}
          />
        </Panel>
        {editor && <WeekEditor key={editor.week?.id ?? 'new'} lab={lab} week={editor.week} onFinish={(message) => {
          setEditor(null);
          if (message) { setNotice(message); setRevision((value) => value + 1); }
        }} />}
        {copying && <Panel title={`Copy week ${copying.week} as a draft`} subtitle="Copy instructions and attachments to another section in the same term.">
          <form className="academic-panel-body academic-row" onSubmit={copyWeek}>
            <Field label="Target lab or section"><select name="lab" className="form-select" required defaultValue="">
              <option value="" disabled>Choose a lab</option>
              {targets.map((item) => <option key={item.id} value={item.id}>{item.name} · {labLabel(item)}</option>)}
            </select></Field>
            <button className="btn-secondary" type="button" onClick={() => setCopying(null)}>Cancel</button>
            <button className="btn-admin-add-user" disabled={busy}>Copy draft</button>
          </form>
        </Panel>}
        {editor?.week?.workbookName && <div className="academic-spacing">
          <DownloadButton path={`${ACADEMIC_API}/weeks/${editor.week.id}/workbook`} filename={editor.week.workbookName}>
            Download current workbook
          </DownloadButton>
        </div>}
      </>;
    }}</Resource>
    {previewWeek && <StudentPreviewPanel key={previewWeek.week.id} lab={previewWeek.lab} week={previewWeek.week} onClose={() => setPreviewWeek(null)} />}
    {resourcesWeek && <WeekResourcesPanel key={resourcesWeek.id} week={resourcesWeek} onClose={() => setResourcesWeek(null)} />}
    {tracking && <AcademicTracker key={tracking} workId={tracking} canReview onClose={() => setTracking(null)} />}
  </>;
}

export default function FacultyAcademicsPage() {
  const [params, setParams] = useSearchParams();
  const [labQuery, setLabQuery] = useState('');
  const result = useAcademicResource(`${ACADEMIC_API}/faculty/labs`);
  const rawLabParam = params.get('lab');
  const selected = Number(rawLabParam);

  return (
    <AcademicLayout
      title="My Labs"
      description="Publish weekly work and review student submissions."
      navigation={(
        <>
          <Link to="/teacher">Teacher Dashboard</Link>
          <span aria-hidden="true">›</span>
          <span>My Labs</span>
        </>
      )}
    >
      <Resource result={result} loadingText="Loading assigned labs…">{(labs) => {
        const filteredLabs = labs.filter((lab) =>
          `${lab.name} ${labLabel(lab)}`.toLowerCase().includes(labQuery.trim().toLowerCase())
        );
        const hasValidSelection = labs.some((lab) => lab.id === selected);
        const activeLabId = hasValidSelection ? selected : (!rawLabParam && labs.length === 1 ? labs[0].id : 0);

        return (
          <div className="academic-stack">
            {labs.length === 0 ? (
              <Panel>
                <p className="academic-state">Your assigned labs will appear here.</p>
              </Panel>
            ) : (
              <section className="academic-branches-section" aria-label="Assigned labs">
                <div className="academic-section-bar">
                  <h2>Assigned Labs</h2>
                  <span className="academic-count-badge">{labs.length} {labs.length === 1 ? 'Lab' : 'Labs'}</span>
                </div>

                {labs.length > 1 && (
                  <div className="admin-filters-bar academic-search-card">
                    <div className="admin-search-wrapper">
                      <span className="search-icon" aria-hidden="true">🔍</span>
                      <input
                        type="text"
                        className="admin-search-input"
                        placeholder="Filter assigned labs by course, branch, year, or section..."
                        value={labQuery}
                        onChange={(event) => setLabQuery(event.target.value)}
                      />
                      {labQuery && (
                        <button
                          type="button"
                          className="btn-clear-search"
                          onClick={() => setLabQuery('')}
                          title="Clear search"
                          aria-label="Clear search"
                        >
                          ✕
                        </button>
                      )}
                    </div>
                  </div>
                )}

                {filteredLabs.length === 0 ? (
                  <Panel><p className="academic-state">No assigned labs match "{labQuery}".</p></Panel>
                ) : (
                  <div className="academic-grid">
                    {filteredLabs.map((lab) => {
                      const isActive = activeLabId === lab.id;
                      return (
                        <Link
                          key={lab.id}
                          to={`?lab=${lab.id}`}
                          aria-current={isActive ? 'true' : undefined}
                          className={`academic-branch-card ${isActive ? 'selected' : ''}`}
                        >
                          <span className="academic-branch-icon" aria-hidden="true">
                            {(lab.name || 'L').slice(0, 2).toUpperCase()}
                          </span>
                          <div className="academic-branch-body">
                            <strong>{lab.name}</strong>
                            <small>{labLabel(lab)}</small>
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

            {activeLabId > 0 && <LabWeeks key={activeLabId} labs={labs} labId={activeLabId} />}

            {selected !== 0 && !hasValidSelection && (
              <div className="academic-panel-actions">
                <button type="button" className="btn-secondary" onClick={() => setParams({})}>
                  Show all assigned labs
                </button>
              </div>
            )}
          </div>
        );
      }}</Resource>
    </AcademicLayout>
  );
}
