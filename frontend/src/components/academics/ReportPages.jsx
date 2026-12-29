import React, { useEffect, useState } from 'react';
import { academicData } from '../../services/academicsService';
import { Notice } from './AcademicUI';

const NAMES = { faculty: 'Faculty report', student: 'Student report', ocr: 'OCR text' };

/** One stored page. The empty sandbox keeps a report from running anything or reaching the portal. */
function PageModal({ path, view, about, onClose }) {
  const [page, setPage] = useState(null);
  const [error, setError] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    academicData(path, { signal: controller.signal, cache: 'no-store' })
      .then((data) => { if (!controller.signal.aborted) setPage(data); })
      .catch((e) => { if (!controller.signal.aborted) setError(e.message || 'Unable to load the report.'); });
    return () => controller.abort();
  }, [path]);
  useEffect(() => {
    const onKey = (e) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);
  const title = `${NAMES[view]} · ${about}`;
  return (
    <div className="aie-modal-backdrop" onClick={(e) => { e.stopPropagation(); onClose(); }} role="dialog" aria-modal="true" aria-label={title}>
      <div className="aie-modal aie-modal-pdf" onClick={(e) => e.stopPropagation()}>
        <div className="aie-modal-head">
          <div>
            <strong>{title}</strong>
            <div className="aie-muted-sm">{view === 'ocr' ? 'Automatic transcription. Check the original record.' : 'Draft. A teacher must check it before the marks count.'}</div>
          </div>
          <button type="button" className="aie-btn-ghost" onClick={onClose} aria-label="Close report" autoFocus>✕</button>
        </div>
        <div className="aie-modal-pdf-body">
          {error ? <Notice error>{error}</Notice> : !page ? <div className="aie-muted-state">Loading report…</div>
            : view === 'ocr' ? <pre className="aie-ocr-text">{page.text}</pre>
              : <iframe title={title} sandbox="" srcDoc={page.html} className="aie-pdf-frame" />}
        </div>
      </div>
    </div>
  );
}

/** Buttons for the stored pages of one result. `pathOf(view)` is the address of a page. */
export default function ReportPages({ pages, pathOf, about, className = 'aie-btn-ghost' }) {
  const [open, setOpen] = useState(null);
  return <>
    {(pages || []).map((view) => <button key={view} type="button" className={className}
      onClick={(e) => { e.preventDefault(); e.stopPropagation(); setOpen(view); }}>{NAMES[view]}</button>)}
    {open && <PageModal path={pathOf(open)} view={open} about={about} onClose={() => setOpen(null)} />}
  </>;
}
