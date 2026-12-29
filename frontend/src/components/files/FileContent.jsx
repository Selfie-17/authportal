import React, { useEffect, useMemo, useRef, useState } from 'react';
import { PdfPageCanvas } from '../teacher/UploadedPdfViewer';
import { openPdf } from '../../utils/pdfEngine';
import { ending, highlight, languageOf, lines } from '../../utils/highlight';
import { decodeText, isPdf, readNotebook, readOffice, readZip } from '../../utils/fileContent';

const MOST_LINES = 10_000;
const MOST_COLOURED = 400_000; // characters
const IMAGES = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp' };
const size = (bytes) => (bytes < 1024 ? `${bytes} B` : bytes < 1024 * 1024 ? `${(bytes / 1024).toFixed(1)} KB` : `${(bytes / 1024 / 1024).toFixed(1)} MB`);

/** Text with line numbers, coloured when the language is known. */
export function Code({ text, language }) {
  const all = useMemo(() => lines(text.length > MOST_COLOURED ? [['', text]] : highlight(text, language)), [text, language]);
  return <>
    {all.length > MOST_LINES && <p className="file-note">Only the first {MOST_LINES.toLocaleString('en-IN')} of {all.length.toLocaleString('en-IN')} lines are shown. Download the file for the rest.</p>}
    <pre className="file-code"><code>{all.slice(0, MOST_LINES).map((line, i) => (
      <span className="file-line" key={i}>{line.map(([kind, part], j) => (kind ? <span className={`code-${kind}`} key={j}>{part}</span> : part))}{'\n'}</span>
    ))}</code></pre>
  </>;
}

/** Draws a page only once it is near the visible part, so a document of many pages stays light. */
function LazyPage({ pdf, number, width }) {
  const ref = useRef(null);
  const [near, setNear] = useState(false);
  const [scale, setScale] = useState(null);
  const [height, setHeight] = useState(Math.round(width * 1.41));

  useEffect(() => {
    const observer = new IntersectionObserver(([entry]) => setNear(entry.isIntersecting), {
      root: ref.current.closest('.pdf-modal-body'), rootMargin: '900px 0px', // the margin counts only for the part that scrolls
    });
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

  return <div ref={ref} style={{ minHeight: height, maxWidth: '100%' }}>
    {near && scale && <PdfPageCanvas pdfDoc={pdf} pageNumber={number} scale={scale} />}
  </div>;
}

function Pdf({ bytes, onProblem }) {
  const box = useRef(null);
  const [pdf, setPdf] = useState(null);
  useEffect(() => {
    let current = true;
    const task = openPdf({ data: bytes.slice() }); // the engine keeps what it gets
    task.promise.then((loaded) => { if (current) setPdf(loaded); }).catch((error) => {
      if (!current) return;
      onProblem(error.name === 'InvalidPDFException' ? 'This PDF is damaged and cannot be shown.'
        : error.name === 'PasswordException' ? 'This PDF is protected with a password and cannot be shown.'
          : error.message || 'The PDF could not be opened.');
    });
    return () => { current = false; task.destroy().catch(() => {}); }; // nothing of this document stays in memory
  }, [bytes, onProblem]);
  const width = Math.min(900, (box.current?.clientWidth || 800) - 32);
  return <div className="file-pages" ref={box}>
    {pdf ? <>
      <p className="file-note">{pdf.numPages} {pdf.numPages === 1 ? 'page' : 'pages'}</p>
      {Array.from({ length: pdf.numPages }, (_, i) => <LazyPage key={i} pdf={pdf} number={i + 1} width={width} />)}
    </> : <Waiting />}
  </div>;
}

export function Waiting() {
  return <div className="file-state" role="status"><div className="spinner" />Opening the file…</div>;
}

function Picture({ bytes, type, name }) {
  const [url, setUrl] = useState('');
  useEffect(() => {
    const made = URL.createObjectURL(new Blob([bytes], { type }));
    setUrl(made);
    return () => URL.revokeObjectURL(made);
  }, [bytes, type]);
  return url && <div className="file-pages"><img src={url} alt={name} /></div>;
}

function Notebook({ cells }) {
  return <div className="file-notebook">
    <p className="file-note">{cells.length} {cells.length === 1 ? 'cell' : 'cells'}. Saved outputs are shown as they were handed in. Nothing is run.</p>
    {cells.map((cell, i) => <section key={i} aria-label={`Cell ${i + 1}`}>
      <small>{cell.kind === 'code' ? `Code [${cell.number ?? ' '}]` : cell.kind === 'markdown' ? 'Text' : 'Other'}</small>
      {cell.kind === 'code' ? <Code text={cell.text} language="python" /> : <pre className="file-text">{cell.text}</pre>}
      {cell.outputs.map((output, j) => (output.image ? <img key={j} src={output.image} alt={`Output of cell ${i + 1}`} />
        : <pre key={j} className={`file-output${output.error ? ' error' : ''}`}>{output.text.slice(0, 100_000)}</pre>))}
    </section>)}
  </div>;
}

function Office({ parts }) {
  return <div className="file-notebook">
    <p className="file-note">Text only. Download the file to see its layout and pictures.</p>
    {parts.map((part, i) => <section key={i}>
      {part.title && <small>{part.title}</small>}
      {part.rows ? <div className="file-table"><table><tbody>{part.rows.map((row, j) => <tr key={j}>{row.map((cell, k) => <td key={k}>{cell}</td>)}</tr>)}</tbody></table></div>
        : <div className="file-text">{part.lines.map((line, j) => <p key={j}>{line}</p>)}</div>}
    </section>)}
  </div>;
}

function Zip({ entries, onProblem }) {
  const [inner, setInner] = useState(null);
  if (inner) return <>
    <p className="file-note"><button type="button" className="btn-secondary" onClick={() => setInner(null)}>← All files of the ZIP</button> {inner.name}</p>
    <FileContent {...inner} onProblem={onProblem} />
  </>;
  const show = (entry) => entry.read().then((bytes) => setInner({ name: entry.name, bytes })).catch((error) => onProblem(`${entry.name}: ${error.message}`));
  return <div className="file-notebook">
    <p className="file-note">{entries.length} {entries.length === 1 ? 'file' : 'files'} in this ZIP</p>
    <ul className="file-entries">{entries.slice(0, 1000).map((entry, i) => <li key={i}>
      <span>{entry.name}</span><small>{size(entry.size)}</small>
      <button type="button" className="btn-secondary" onClick={() => show(entry)} aria-label={`View ${entry.name}`}>View</button>
    </li>)}</ul>
  </div>;
}

/** What a file holds: { show, value } for the parts above. */
async function read(name, bytes) {
  const kind = ending(name);
  if (!bytes.length) throw new Error('This file is empty.');
  if (kind === 'pdf') {
    if (!isPdf(bytes)) throw new Error('This file is not a PDF, although its name says so.');
    return { show: 'pdf' };
  }
  if (IMAGES[kind]) return { show: 'image' };
  if (['docx', 'pptx', 'xlsx'].includes(kind)) return { show: 'office', value: await readOffice(bytes, kind) };
  if (kind === 'zip') return { show: 'zip', value: readZip(bytes) };
  const text = decodeText(bytes);
  if (text == null) {
    throw new Error(['doc', 'ppt', 'xls'].includes(kind) ? 'A browser cannot show this older Office format. Download the file to open it.'
      : 'This type of file cannot be shown in the browser. Download it to open it.');
  }
  if (kind === 'ipynb') {
    try { return { show: 'notebook', value: readNotebook(text) }; } catch { /* a damaged notebook is still readable as text */ }
  }
  return { show: 'text', value: text };
}

/** Shows one file. The content decides together with the name, and nothing in the file is ever run. */
export default function FileContent({ name, bytes, onProblem }) {
  const [content, setContent] = useState(null);
  useEffect(() => {
    let current = true;
    setContent(null);
    read(name, bytes).then((result) => { if (current) setContent(result); })
      .catch((error) => { if (current) onProblem(error.message || 'This file could not be opened.'); });
    return () => { current = false; };
  }, [name, bytes, onProblem]);
  switch (content?.show) {
    case 'pdf': return <Pdf bytes={bytes} onProblem={onProblem} />;
    case 'image': return <Picture bytes={bytes} type={IMAGES[ending(name)]} name={name} />;
    case 'office': return <Office parts={content.value} />;
    case 'zip': return <Zip entries={content.value} onProblem={onProblem} />;
    case 'notebook': return <Notebook cells={content.value} />;
    case 'text': return <Code text={content.value} language={languageOf(name)} />;
    default: return <Waiting />;
  }
}
