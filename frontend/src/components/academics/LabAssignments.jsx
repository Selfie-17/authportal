import React, { useState } from 'react';
import { ACADEMIC_API, ADMIN_ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { AcademicTable, Field, Notice, Panel, Resource, Status, istTime, useAcademicResource } from './AcademicUI';
import AcademicTracker from './AcademicTracker';
import SubjectName from './SubjectName';

function Choices({ label, name, options, selected = [] }) {
  const defaults = new Set(selected);
  return <fieldset className="academic-choice-list">
    <legend>{label}</legend>
    {options.length ? options.map(({ id, title, detail }) => <label key={id}>
      <input type="checkbox" name={name} value={id} defaultChecked={defaults.has(id)} />
      <span><strong>{title}</strong>{detail && <small>{detail}</small>}</span>
    </label>) : <p className="academic-muted">No options available.</p>}
  </fieldset>;
}

function facultyOptions(staff) {
  return staff.map((person) => ({ id: person.id, title: person.name, detail: person.email }));
}

function sectionLabel(section) {
  return `${section.year} · ${section.section}`;
}

export default function LabAssignments({ base, data, onChanged }) {
  const [mode, setMode] = useState('view');
  const [courseId, setCourseId] = useState(null);
  const [detail, setDetail] = useState(null);
  const [tracking, setTracking] = useState(null);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const faculty = useAcademicResource(mode === 'assign' || detail?.kind === 'faculty' ? `${ADMIN_ACADEMIC_API}/faculty` : null);
  const weeks = useAcademicResource(detail?.kind === 'weeks' ? `${ACADEMIC_API}/labs/${detail.id}` : null);
  const roster = useAcademicResource(detail?.kind === 'students' ? `${base}/students?sectionId=${detail.sectionId}` : null);
  const liveSections = data.sections.filter((section) => section.students > 0);
  const sectionCounts = new Map(data.sections.map((section) => [section.id, section.students]));
  const course = data.courses.find((item) => item.id === courseId) ?? data.courses[0];
  const labs = data.labs.filter((lab) => lab.courseId === course?.id);
  const selectedLab = data.labs.find((lab) => lab.id === detail?.id);

  function changeMode(next) {
    setMode(next);
    setDetail(null);
    setTracking(null);
    setError('');
    setMessage('');
  }

  function openDetail(kind, lab) {
    setDetail({ kind, id: lab.id, sectionId: lab.sectionId });
    setTracking(null);
    setError('');
  }

  async function submit(event, path, payload, done, method = 'POST') {
    event.preventDefault();
    setMessage('');
    setError('');
    setBusy(true);
    try {
      await sendAcademic(path, payload(new FormData(event.currentTarget)), method);
      setDetail(null);
      setTracking(null);
      setMode('view');
      setMessage(done);
      onChanged();
    } catch (failure) {
      setError(failure.message);
    } finally { setBusy(false); }
  }

  return <>
    <div className="academic-tabs" role="group" aria-label="Lab assignment actions">
      {[['view', 'View labs'], ['add', 'Add lab'], ['assign', 'Assign lab']].map(([key, label]) => (
        <button key={key} type="button" aria-pressed={mode === key} disabled={busy} onClick={() => changeMode(key)}>{label}</button>
      ))}
    </div>
    <Notice>{message}</Notice><Notice error>{error}</Notice>

    {mode === 'add' && <Panel title="Add a lab course">
      <form className="academic-panel-body academic-row" onSubmit={(event) =>
        submit(event, `${base}/lab-courses`, (form) => ({ name: form.get('name') }), 'Lab course added.')}>
        <Field label="Lab name"><input className="form-input" name="name" required maxLength={120} placeholder="e.g. Data Structures Lab" /></Field>
        <button className="btn-admin-add-user" disabled={busy}>Add lab</button>
      </form>
    </Panel>}

    {mode === 'assign' && <Panel title="Assign a lab to sections">
      {!data.courses.length || !liveSections.length ? <div className="academic-panel-body academic-detail">
        <p>{!data.courses.length ? 'Add a lab course first.' : 'Upload or enroll students in this semester to make sections available.'}</p>
        {!data.courses.length && <div><button type="button" className="btn-secondary" onClick={() => changeMode('add')}>Add lab</button></div>}
      </div> : <Resource result={faculty}>{(staff) =>
        <form className="academic-panel-body academic-form" onSubmit={(event) =>
          submit(event, `${base}/lab-assignments`, (form) => {
            const sectionIds = form.getAll('sections').map(Number);
            if (!sectionIds.length) throw new Error('Select at least one enrolled section.');
            return { courseId: Number(form.get('course')), sectionIds, facultyIds: form.getAll('faculty').map(Number) };
          }, 'Lab assignments saved.')}>
          <Field label="Lab course"><select className="form-select" name="course" defaultValue={course?.id} required
            onChange={(event) => setCourseId(Number(event.target.value))}>
            {data.courses.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
          </select></Field>
          <div className="academic-grid">
            <Choices label="Enrolled sections" name="sections" options={liveSections.map((section) => ({
              id: section.id, title: sectionLabel(section), detail: `${section.students} students`,
            }))} />
            <Choices label="Faculty to add (optional)" name="faculty" options={facultyOptions(staff)} />
          </div>
          <div><button className="btn-admin-add-user" disabled={busy}>Save assignments</button></div>
        </form>
      }</Resource>}
    </Panel>}

    {mode === 'view' && <Panel
      title="Lab courses"
      badge={data.courses.length ? `${labs.length} ${labs.length === 1 ? 'section' : 'sections'}` : null}
    >
      {data.courses.length ? <>
        <div className="admin-filters-bar academic-filters-bar">
          <div className="academic-inline-filters">
            <Field label="Lab course"><select className="form-select" value={course.id} onChange={(event) => {
              setCourseId(Number(event.target.value)); setDetail(null); setTracking(null);
            }}>
              {data.courses.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select></Field>
          </div>
          <SubjectName key={course.id} courseId={course.id} name={course.name} onSaved={(name) => {
            setCourseId(course.id);
            setMessage(`The subject is now called ${name}.`);
            onChanged();
          }} />
        </div>
        <AcademicTable rows={labs} empty="This lab course has no assigned sections." columns={[
          ['Section', (lab) => <strong>{sectionLabel(lab)}</strong>],
          ['Students', (lab) => <button className="academic-link" type="button" onClick={() => openDetail('students', lab)}>
            {sectionCounts.get(lab.sectionId) ?? 0} students</button>],
          ['Faculty', (lab) => lab.faculty?.length ? <div className="academic-faculty-names">
            {lab.faculty.map((person) => <span key={person.id}>{person.name}</span>)}
          </div> : <Status tone="warn">Unassigned</Status>],
          ['Actions', (lab) => <div className="academic-row">
            <button className="btn-table-action" type="button" onClick={() => openDetail('faculty', lab)}>Manage faculty</button>
            <button className="btn-table-action" type="button" onClick={() => openDetail('weeks', lab)}>View weeks</button>
          </div>],
        ]} />
      </> : <p className="academic-state">No lab courses have been added.</p>}
    </Panel>}

    {detail?.kind === 'faculty' && selectedLab && <Panel title={`Faculty · ${sectionLabel(selectedLab)}`}
      actions={<button className="btn-secondary" type="button" disabled={busy} onClick={() => setDetail(null)}>Close</button>}>
      <Resource result={faculty}>{(staff) => {
        const current = selectedLab.faculty.map((person) => person.id);
        const options = [...staff, ...selectedLab.faculty.filter((person) => !staff.some((member) => member.id === person.id))];
        return <form key={`${selectedLab.id}/${current}`} className="academic-panel-body academic-form" onSubmit={(event) =>
          submit(event, `${ADMIN_ACADEMIC_API}/labs/${selectedLab.id}/faculty`, (form) => ({
            facultyIds: form.getAll('faculty').map(Number), expectedFacultyIds: current,
          }), 'Faculty updated.', 'PUT')}>
          <Choices label="Assigned faculty" name="faculty" options={facultyOptions(options)} selected={current} />
          <div><button className="btn-admin-add-user" disabled={busy}>Save faculty</button></div>
        </form>;
      }}</Resource>
    </Panel>}

    {detail?.kind === 'students' && selectedLab && <Panel title={`Students · ${sectionLabel(selectedLab)}`}
      actions={<button className="btn-secondary" type="button" onClick={() => setDetail(null)}>Close</button>}>
      <Resource result={roster}>{(students) => <AcademicTable rows={students} columns={[
        ['Student ID', (student) => <span className="roster-student-id">{student.studentId}</span>],
        ['Student', (student) => <strong>{student.name}</strong>],
        ['Account', (student) => <Status dot tone={student.registered ? 'good' : 'warn'}>{student.registered ? 'Registered' : 'Pending'}</Status>],
      ]} />}</Resource>
    </Panel>}

    <Resource result={weeks}>{({ lab, weeks: labWeeks }) => <Panel title={`${lab.name} · ${sectionLabel(lab)}`}
      actions={<button className="btn-secondary" type="button" onClick={() => { setDetail(null); setTracking(null); }}>Close</button>}>
      <AcademicTable rows={labWeeks} empty="No weeks have been created for this lab." columns={[
        ['Week', (row) => <span className="academic-mono-tag">W{row.week}</span>],
        ['Title', (row) => <strong>{row.title}</strong>],
        ['Status', (row) => <Status tone={row.published ? 'good' : 'neutral'}>{row.published ? 'Published' : 'Draft'}</Status>],
        ['Deadline (IST)', (row) => istTime(row.deadline)],
        ['Submissions', (row) => row.published && <button className="btn-table-action" type="button" onClick={() => setTracking(row.id)}>View submissions</button>],
      ]} />
    </Panel>}</Resource>
    {tracking && <AcademicTracker key={tracking} workId={tracking} onClose={() => setTracking(null)} />}
  </>;
}
