import React, { useEffect, useState } from 'react';
import Navbar from '../Navbar';
import { academicData, downloadAcademic } from '../../services/academicsService';
import '../../styles/academics.css';

export const BRANCHES = [
  ['CSE', 'Computer Science & Engineering'],
  ['ECE', 'Electronics & Communication Engineering'],
  ['EEE', 'Electrical & Electronics Engineering'],
  ['CSE AI & ML', 'Artificial Intelligence & Machine Learning'],
  ['MTECH', 'MTech'],
  ['MECH', 'Mechanical Engineering'],
  ['CIVIL', 'Civil Engineering'],
  ['CHEM', 'Chemical Engineering'],
  ['MME', 'Metallurgical & Materials Engineering'],
];

const dateTime = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', dateStyle: 'medium', timeStyle: 'short',
});
const inputDateTime = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

// Computers in a lab can show a wrong time, so deadlines are compared with the time of the server.
let clockOffset = 0;
export const portalNow = () => Date.now() + clockOffset;

export function istTime(timestamp) {
  return timestamp == null ? '—' : dateTime.format(timestamp);
}

export function currentTerm() {
  const month = inputDateTime.formatToParts(Date.now()).find((part) => part.type === 'month').value;
  const year = Number(inputDateTime.formatToParts(Date.now()).find((part) => part.type === 'year').value);
  return { year: Number(month) >= 6 ? year : year - 1, semester: Number(month) >= 6 && Number(month) <= 11 ? 1 : 2 };
}

export function sessionLabel(year) {
  return `${year}–${year + 1}`;
}

export function formatSectionLabel(section, branch) {
  if (section == null) return '';
  const raw = String(section).trim();
  if (!raw) return '';
  const stripped = raw.replace(/^section\s+/i, '').trim();
  if (!stripped) return '';
  if (/^\d{1,2}$/.test(stripped)) {
    const padded = stripped.padStart(2, '0');
    const b = String(branch || '').trim().toUpperCase();
    if (b === 'CSE AI & ML' || b === 'CSE-AIML' || b === 'AIML') return `CSE-AIML-${padded}`;
    if (b === 'CSE') return `CSE-${padded}`;
    if (b && b !== 'ALL') return `${b}-${padded}`;
    return `CSE-${padded}`;
  }
  return stripped;
}

export function labLabel(lab) {
  const sec = formatSectionLabel(lab.section, lab.branch);
  return `${lab.branch} · ${sessionLabel(lab.sessionYear)} · Sem ${lab.semester} · ${lab.year}${sec ? ` · ${sec}` : ''}`;
}

export function useAcademicResource(path, revision = 0) {
  const [result, setResult] = useState({});
  useEffect(() => {
    if (!path) return undefined;
    const controller = new AbortController();
    academicData(path, { signal: controller.signal })
      .then((data) => {
        if (controller.signal.aborted) return;
        if (data?.[0]?.serverTime) clockOffset = data[0].serverTime - Date.now();
        setResult({ path, data });
      })
      .catch((error) => { if (!controller.signal.aborted) setResult({ path, error }); });
    return () => controller.abort();
  }, [path, revision]);
  return result.path === path ? result : { loading: Boolean(path) };
}

export function AcademicLayout({ title, description, metaLine, headerCard = false, actions, children, navigation, className = '' }) {
  return (
    <div className="portal-layout">
      <Navbar />
      <main className={`portal-container academics${className ? ` ${className}` : ''}`}>
        {navigation && <nav className="academic-breadcrumb" aria-label="Academic navigation">{navigation}</nav>}
        <header className={headerCard ? 'academic-header-card' : 'admin-header-row academic-page-header'}>
          <div className="admin-header-info">
            <h1 className="portal-title">{title}</h1>
            {metaLine && <p className="academic-meta-line">{metaLine}</p>}
            {description && <p className="portal-subtitle">{description}</p>}
          </div>
          {actions && <div className="academic-header-actions">{actions}</div>}
        </header>
        {children}
      </main>
    </div>
  );
}

export function Panel({ title, subtitle, badge, actions, children, className }) {
  return (
    <section className={className ? `admin-card-container academic-panel ${className}` : 'admin-card-container academic-panel'}>
      {title && (
        <header className="admin-card-header-bar academic-panel-head">
          <div className="academic-panel-title-group">
            <div className="academic-panel-title-row">
              <h2 className="admin-card-header-title">{title}</h2>
              {badge != null && <span className="academic-count-badge">{badge}</span>}
            </div>
            {subtitle && <p className="admin-card-header-desc">{subtitle}</p>}
          </div>
          {actions && <div className="academic-panel-actions">{actions}</div>}
        </header>
      )}
      {children}
    </section>
  );
}

export function Resource({ result, loadingText = 'Loading…', children }) {
  if (result.loading) {
    return (
      <div className="academic-state" role="status">
        <div className="spinner academic-spinner" aria-hidden="true" />
        <p>{loadingText}</p>
      </div>
    );
  }
  if (result.error) return <Notice error>{result.error.message}</Notice>;
  return result.data == null ? null : children(result.data);
}

export function Notice({ error, children }) {
  return children ? <p className={`alert-message ${error ? 'error' : 'success'} academic-notice`}
    role={error ? 'alert' : 'status'}>{children}</p> : null;
}

export function Field({ label, children }) {
  return <label className="academic-field"><span>{label}</span>{children}</label>;
}

export function AcademicTable({ columns, rows, compact = false, empty = 'No records here yet.' }) {
  return rows.length ? <div className="modern-table-responsive academic-table-scroll" role="region" aria-label="Results table" tabIndex={0}>
    <table className={`modern-table academic-table ${compact ? 'compact-table' : 'stackable-table'}`}>
      <thead><tr>{columns.map(([heading]) => <th scope="col" key={heading}>{heading}</th>)}</tr></thead>
      <tbody>{rows.map((row, index) => <tr key={row.id ?? row.studentId ?? row.row ?? index}>
        {columns.map(([heading, accessor]) => <td key={heading} data-label={heading}>{typeof accessor === 'function' ? accessor(row) : row[accessor]}</td>)}
      </tr>)}</tbody>
    </table>
  </div> : <p className="academic-state">{empty}</p>;
}

export function Status({ children, tone = 'neutral', dot = false }) {
  return (
    <span className={`academic-status ${tone}`}>
      {dot && <span className="academic-status-dot" aria-hidden="true" />}
      {children}
    </span>
  );
}

export function DownloadButton({ path, filename, className = 'btn-secondary', children }) {
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  async function download() {
    setBusy(true);
    setError('');
    try { await downloadAcademic(path, filename); }
    catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  }
  return <><button className={className} type="button" disabled={busy} onClick={download}>
    {busy ? 'Downloading…' : children}
  </button><Notice error>{error}</Notice></>;
}
