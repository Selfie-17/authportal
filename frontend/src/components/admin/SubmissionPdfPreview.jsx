import React, { useEffect, useRef, useState } from 'react';
import * as pdfjsLib from 'pdfjs-dist';
import { PdfPageCanvas } from '../teacher/UploadedPdfViewer';
import { academicYear, downloadSubmissionFile } from './AdminSubmissions';
import { ACADEMIC_API } from '../../services/academicsService';
import { fetchPdf } from '../../utils/pdfFile';

/** Draws a page only once it is near the visible part, so a document of many pages stays light. */
function LazyPage({ pdf, number, width }) {
  const ref = useRef(null);
  const [near, setNear] = useState(false);
  const [scale, setScale] = useState(null);
  const [height, setHeight] = useState(Math.round(width * 1.41));

  useEffect(() => {
    const observer = new IntersectionObserver(([entry]) => setNear(entry.isIntersecting), { rootMargin: '900px 0px' });
    observer.observe(ref.current);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    if (!near) return undefined;
    let current = true;
    pdf.getPage(number).then((page) => {
      if (!current) return;
      const natural = page.getViewport({ scale: 1 });
      setScale(width / natural.width);
      setHeight(Math.round((width / natural.width) * natural.height));
    }).catch(() => {});
    return () => { current = false; };
  }, [near, pdf, number, width]);

  return (
    <div ref={ref} style={{ minHeight: height, maxWidth: '100%' }}>
      {near && scale && <PdfPageCanvas pdfDoc={pdf} pageNumber={number} scale={scale} />}
    </div>
  );
}

/** Shows the PDF files of one submission. The server checks the right to open each file. */
export default function SubmissionPdfPreview({ submission, files, initialFileId, onClose }) {
  const [fileId, setFileId] = useState(initialFileId);
  const [pdf, setPdf] = useState(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  const bodyRef = useRef(null);
  const closeRef = useRef(null);
  const file = files.find((f) => f.id === fileId);

  useEffect(() => {
    const controller = new AbortController();
    let task = null;
    setPdf(null);
    setError('');
    const path = submission.source === 'LAB' ? `${ACADEMIC_API}/files/${fileId}` : `/api/submissions/${submission.id}/files/${fileId}`;
    fetchPdf(path, controller.signal)
      .then((data) => {
        if (controller.signal.aborted) return null;
        task = pdfjsLib.getDocument({ data, isEvalSupported: false });
        return task.promise;
      })
      .then((loaded) => { if (loaded && !controller.signal.aborted) setPdf(loaded); })
      .catch((err) => {
        if (controller.signal.aborted) return;
        setError(err.name === 'InvalidPDFException' ? 'This PDF is damaged and cannot be shown.'
          : err.name === 'PasswordException' ? 'This PDF is protected with a password and cannot be shown.'
            : err.message || 'The PDF could not be loaded.');
      });
    return () => {
      controller.abort(); // nothing of this document stays in memory
      task?.destroy().catch(() => {});
    };
  }, [submission, fileId, attempt]);

  useEffect(() => {
    const before = document.activeElement;
    closeRef.current?.focus();
    const onKey = (e) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    const { overflow } = document.body.style;
    document.body.style.overflow = 'hidden';
    return () => {
      document.removeEventListener('keydown', onKey);
      document.body.style.overflow = overflow;
      before?.focus?.();
    };
  }, []);

  const download = async () => {
    try {
      await downloadSubmissionFile(submission, file);
    } catch (err) {
      setError('The file could not be downloaded: ' + err.message);
    }
  };

  const width = Math.min(900, (bodyRef.current?.clientWidth || 800) - 32);
  return (
    <div className="pdf-modal-overlay console-pdf" onClick={onClose}>
      <div className="pdf-modal-container" role="dialog" aria-modal="true" aria-label={`PDF of ${submission.studentId}`} onClick={(e) => e.stopPropagation()}>
        <div className="pdf-modal-header">
          <div className="pdf-modal-title-group">
            <span className="pdf-modal-filename">{file.originalFilename}</span>
            <span className="pdf-modal-subtitle">
              {[submission.studentId, submission.userName, `Week ${submission.week}`, submission.courseName,
                `${submission.branch || ''} ${submission.year} Section ${submission.section}`.trim(),
                `${academicYear(submission.sessionYear)}, Semester ${submission.semester}`, `v${submission.version}`,
                pdf && `${pdf.numPages} ${pdf.numPages === 1 ? 'page' : 'pages'}`].filter(Boolean).join(' · ')}
            </span>
          </div>
          <div className="pdf-modal-actions">
            {files.length > 1 && (
              <select className="filter-select" aria-label="PDF file" value={fileId} onChange={(e) => setFileId(Number(e.target.value))}>
                {files.map((f) => <option key={f.id} value={f.id}>{f.originalFilename}</option>)}
              </select>
            )}
            <button type="button" className="btn-secondary" onClick={download}>Download</button>
            <button type="button" ref={closeRef} className="btn-modal-close" onClick={onClose} aria-label="Close preview">✕</button>
          </div>
        </div>
        <div className="pdf-modal-body" ref={bodyRef}>
          {error ? (
            <div role="alert" style={{ textAlign: 'center', padding: '3rem 1rem', color: '#64748b' }}>
              <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>Preview not available</h4>
              <p style={{ fontSize: '0.85rem', marginBottom: '1rem' }}>{error}</p>
              <div style={{ display: 'flex', gap: '0.5rem', justifyContent: 'center' }}>
                <button type="button" className="btn-secondary" onClick={() => setAttempt((now) => now + 1)}>Try again</button>
                <button type="button" className="btn-secondary" onClick={download}>Download instead</button>
              </div>
            </div>
          ) : !pdf ? (
            <div role="status" style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
              <div className="spinner" style={{ margin: '0 auto 1rem' }} />
              Loading PDF…
            </div>
          ) : (
            <div className="console-pdf-pages">
              {Array.from({ length: pdf.numPages }, (_, i) => <LazyPage key={`${fileId}:${i}`} pdf={pdf} number={i + 1} width={width} />)}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
