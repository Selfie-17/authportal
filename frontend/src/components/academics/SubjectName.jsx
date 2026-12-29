import React, { useState } from 'react';
import { ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { Field, Notice } from './AcademicUI';

/** Changes the name of a subject. The server allows it to administrators and to the teachers of the subject. */
export default function SubjectName({ courseId, name, onSaved }) {
  const [text, setText] = useState(null); // null: closed
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const code = /\(([A-Za-z0-9-]+)\)\s*$/.exec(name)?.[1];
  const open = (value) => { setText(value); setError(''); };

  async function save(event) {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      await sendAcademic(`${ACADEMIC_API}/lab-courses/${courseId}`, { name: text }, 'PATCH');
      setText(null);
      onSaved(text.trim());
    } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }

  if (text === null) return <button type="button" className="btn-secondary" onClick={() => open(name)}>Edit subject name</button>;
  return <form className="academic-form subject-name-form" onSubmit={save}>
    <Field label="Subject name"><input className="form-input" value={text} required maxLength={120} disabled={busy} autoFocus
      onChange={(event) => setText(event.target.value)} /></Field>
    <p className="academic-muted">The new name shows for all sections of this branch and semester. Students, files, marks and reports stay as they are.
      {code && <> Keep the subject code <strong>({code})</strong> at the end.</>}</p>
    <Notice error>{error}</Notice>
    <div className="academic-row">
      <button className="btn-admin-add-user" disabled={busy || !text.trim() || text.trim() === name}>{busy ? 'Saving…' : 'Save name'}</button>
      <button type="button" className="btn-secondary" disabled={busy} onClick={() => setText(null)}>Cancel</button>
    </div>
  </form>;
}
