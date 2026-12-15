import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ACADEMIC_API, sendAcademic } from '../services/academicsService';
import AcademicTracker from '../components/academics/AcademicTracker';
import {
  AcademicLayout, AcademicTable, DownloadButton, Field, Notice, Panel, Resource, Status,
  istInput, istTime, labLabel, useAcademicResource,
} from '../components/academics/AcademicUI';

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
                <button type="button" className="btn-table-action" onClick={() => { setEditor({ week }); setCopying(null); setTracking(null); }}>Edit</button>
                {week.published && <button type="button" className="btn-table-action" onClick={() => { setTracking(week.id); setEditor(null); setCopying(null); }}>Submissions</button>}
                {targets.length > 0 && <button type="button" className="btn-table-action" onClick={() => { setCopying(week); setEditor(null); setTracking(null); }}>Copy</button>}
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
