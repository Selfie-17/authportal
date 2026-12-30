import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import FileContent, { Waiting } from './FileContent';
import { useFileBytes } from './useFileBytes';
import { downloadAcademic } from '../../services/academicsService';
import '../../styles/file-viewer.css';

/**
 * Shows the uploaded files of one submission: files = [{ id, name, path }]. The server checks the right to open each file.
 * Every file arrives with the login of the person and is drawn here, so no download is needed to read it.
 */
export default function FileViewer({ files, initialId, details, onClose }) {
  const [id, setId] = useState(initialId);
  const closeRef = useRef(null);
  const file = files.find((f) => f.id === id);
  const { bytes, error, problem, retry } = useFileBytes(file.path);
  const close = useRef(onClose);
  close.current = onClose;

  useEffect(() => {
    const before = document.activeElement;
    closeRef.current?.focus();
    const onKey = (e) => { if (e.key === 'Escape') close.current(); };
    document.addEventListener('keydown', onKey);
    const { overflow } = document.body.style;
    document.body.style.overflow = 'hidden';
    return () => {
      document.removeEventListener('keydown', onKey);
      document.body.style.overflow = overflow;
      before?.focus?.();
    };
  }, []);

  const download = () => downloadAcademic(file.path, file.name).catch((failure) => problem(`The file could not be downloaded: ${failure.message}`));

  return createPortal(
    <div className="pdf-modal-overlay file-viewer" onClick={(e) => { e.stopPropagation(); onClose(); }}>
      <div className="pdf-modal-container" role="dialog" aria-modal="true" aria-label={`File ${file.name}`} onClick={(e) => e.stopPropagation()}>
        <div className="pdf-modal-header">
          <div className="pdf-modal-title-group">
            <span className="pdf-modal-filename">{file.name}</span>
            {details && <span className="pdf-modal-subtitle">{details}</span>}
          </div>
          <div className="pdf-modal-actions">
            {files.length > 1 && (
              <select className="filter-select" aria-label="File" value={id} onChange={(e) => setId(files.find((f) => String(f.id) === e.target.value).id)}>
                {files.map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
              </select>
            )}
            <button type="button" className="btn-secondary" onClick={download}>Download</button>
            <button type="button" ref={closeRef} className="btn-modal-close" onClick={onClose} aria-label="Close preview">✕</button>
          </div>
        </div>
        <div className="pdf-modal-body">
          {error ? (
            <div className="file-state" role="alert">
              <h4>Preview not available</h4>
              <p>{error}</p>
              <div>
                <button type="button" className="btn-secondary" onClick={retry}>Try again</button>{' '}
                <button type="button" className="btn-secondary" onClick={download}>Download instead</button>
              </div>
            </div>
          ) : bytes ? <FileContent key={file.path} name={file.name} bytes={bytes} onProblem={problem} /> : <Waiting />}
        </div>
      </div>
    </div>, document.body);
}
