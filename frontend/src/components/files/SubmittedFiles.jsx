import React, { lazy, Suspense, useState } from 'react';
import { ACADEMIC_API, downloadAcademic } from '../../services/academicsService';
import { ending } from '../../utils/highlight';

const FileViewer = lazy(() => import('./FileViewer'));

/** The files of one submission, each with View and Download. files = [{ id, filename }] */
export default function SubmittedFiles({ files, details, path = `${ACADEMIC_API}/files` }) {
  const [open, setOpen] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(null);

  async function download(file) {
    setBusy(file.id);
    setError('');
    try { await downloadAcademic(`${path}/${file.id}`, file.filename); }
    catch (failure) { setError(`${file.filename} could not be downloaded: ${failure.message}`); }
    finally { setBusy(null); }
  }

  return <>
    <div className="sub-st-files-list">{files.map((file) => <span key={file.id} className="submitted-file">
      <button type="button" className="sub-st-file-chip" onClick={() => setOpen(file.id)} title={`View ${file.filename}`}>
        <span className="sub-st-file-ext">{ending(file.filename).toUpperCase() || 'FILE'}</span>
        <span className="sub-st-file-name">{file.filename}</span>
        <span className="submitted-file-view">View</span>
      </button>
      <button type="button" className="sub-st-file-chip" disabled={busy === file.id} onClick={() => download(file)} aria-label={`Download ${file.filename}`} title={`Download ${file.filename}`}>
        {busy === file.id ? '…' : '↓'}
      </button>
    </span>)}</div>
    {error && <p className="alert-message error" role="alert">{error}</p>}
    {open != null && <Suspense fallback={null}>
      <FileViewer files={files.map((f) => ({ id: f.id, name: f.filename, path: `${path}/${f.id}` }))} initialId={open} details={details} onClose={() => setOpen(null)} />
    </Suspense>}
  </>;
}
