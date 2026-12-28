import React, { useEffect, useMemo, useState, useRef } from 'react';
import { ACADEMIC_API, academicRequest, downloadEvaluations } from '../../services/academicsService';
import { EvaluationForm, EvaluationJobs } from './EvaluationJobs';
import { AcademicTable, Notice, Panel, Status, currentTerm, sessionLabel } from './AcademicUI';

const SUBMISSION_FLAGS = [
  { value: 'submitted', label: 'Submitted' },
  { value: 'not_submitted', label: 'Missing submission' },
  { value: 'missing_pdf', label: 'Missing required PDF' },
  { value: 'missing_code', label: 'Missing required code' },
  { value: 'late', label: 'Late (independent)' },
];

function formatBytes(bytes) {
  const n = Number(bytes || 0);
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

function MultiChipSelect({ label, options, selected, onToggle, onAll, getKey, getLabel }) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: '0.35rem' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <span style={{ fontSize: '0.78rem', fontWeight: 600, color: '#334155' }}>{label}</span>
        <button
          type="button"
          onClick={onAll}
          style={{ background: 'none', border: 'none', color: '#2563eb', fontSize: '0.72rem', cursor: 'pointer', padding: 0 }}
        >
          {selected.length === 0 ? 'All ✓' : 'Select All'}
        </button>
      </div>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.3rem', maxHeight: '92px', overflowY: 'auto' }}>
        {options.length === 0 ? (
          <span style={{ fontSize: '0.76rem', color: '#94a3b8' }}>No options</span>
        ) : options.map((opt) => {
          const key = getKey(opt);
          const active = selected.includes(key);
          return (
            <button
              key={key}
              type="button"
              onClick={() => onToggle(key)}
              style={{
                padding: '0.2rem 0.55rem',
                fontSize: '0.75rem',
                borderRadius: '999px',
                border: active ? '1px solid #2563eb' : '1px solid #cbd5e1',
                background: active ? '#eff6ff' : '#ffffff',
                color: active ? '#1d4ed8' : '#334155',
                cursor: 'pointer',
                whiteSpace: 'nowrap',
              }}
            >
              {getLabel(opt)}
            </button>
          );
        })}
      </div>
    </div>
  );
}

function apiPost(path, body, signal) {
  return academicRequest(`${ACADEMIC_API}/ai-exports${path}`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal,
  });
}

export default function AiExportPanel({ initialWorkId = null, initialScope }) {
  const term = useMemo(() => currentTerm(), []);
  const [filters, setFilters] = useState(() => ({
    sessionYears: initialWorkId ? [] : [initialScope?.session || term.year],
    semesters: initialWorkId ? [] : [initialScope?.semester || term.semester],
    branches: initialScope ? [initialScope.branch] : [],
    years: [],
    courseIds: [],
    sectionIds: [],
    workIds: initialWorkId ? [Number(initialWorkId)] : [],
    studentSearch: '',
    submissionFilters: [],
  }));
  const [options, setOptions] = useState({
    sessionYears: [], semesters: [], branches: [], years: [], courses: [], sections: [], works: [],
  });
  const [preview, setPreview] = useState(null);
  const [selectedWorkIds, setSelectedWorkIds] = useState(() => (initialWorkId ? [Number(initialWorkId)] : []));
  const [loadingOpts, setLoadingOpts] = useState(false);
  const [loadingPreview, setLoadingPreview] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [withPdfs, setWithPdfs] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  const [revision, setRevision] = useState(0);
  const [refresh, setRefresh] = useState(0);
  const [configuring, setConfiguring] = useState(false);
  const [subset, setSubset] = useState(null);
  const reports = useRef(null);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoadingOpts(true);
    setLoadingPreview(true);
    setError('');
    const timer = setTimeout(() => {
      apiPost('/filters', filters, signal).then(res => res.json())
        .then(data => { if (!signal.aborted) setOptions(data); })
        .catch(e => { if (!signal.aborted) setError(e.message); })
        .finally(() => { if (!signal.aborted) setLoadingOpts(false); });
      apiPost('/preview', { filters, selectedWorkIds: [] }, signal).then(res => res.json())
        .then(data => {
          if (signal.aborted) return;
          const valid = data.rows.map(r => r.workId);
          setPreview(data);
          setSelectedWorkIds(prev => {
            const kept = prev.filter(id => valid.includes(id));
            return kept.length ? kept : valid;
          });
        }).catch(e => {
          if (!signal.aborted) { setError(e.message); setPreview(null); }
        }).finally(() => { if (!signal.aborted) setLoadingPreview(false); });
    }, 220);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [filters, refresh]);

  // Full preview remains available to reselect rows. A subset has its own snapshot hash.
  const partial = !!preview && selectedWorkIds.length > 0 && selectedWorkIds.length !== preview.rows.length;
  useEffect(() => {
    if (!partial || loadingPreview) return undefined;
    const controller = new AbortController();
    const { signal } = controller;
    const timer = setTimeout(() => {
      apiPost('/preview', { filters, selectedWorkIds }, signal).then(res => res.json())
        .then(data => {
          if (signal.aborted) return;
          if (data.rows.length !== selectedWorkIds.length || data.rows.some(r => !selectedWorkIds.includes(r.workId))) {
            throw new Error('Selection changed. Refresh the preview.');
          }
          setSubset({ data, selectedWorkIds, preview });
          setError('');
        }).catch(e => { if (!signal.aborted) setError(e.message); });
    }, 150);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [partial, selectedWorkIds, filters, preview, loadingPreview]);

  const exact = !partial ? preview : subset?.selectedWorkIds === selectedWorkIds && subset.preview === preview ? subset.data : null;
  const request = !loadingPreview && selectedWorkIds.length && exact?.snapshotHash
    ? { filters, selectedWorkIds, expectedSnapshotHash: exact.snapshotHash } : null;

  const updateFilter = (key, value, cascadeReset = []) => {
    setNotice('');
    setLoadingPreview(true);
    setFilters(prev => ({ ...prev, ...Object.fromEntries(cascadeReset.map(k => [k, []])), [key]: value }));
  };

  const toggle = (key, item, cascadeReset = []) => {
    const current = filters[key] || [];
    const next = current.includes(item) ? current.filter((x) => x !== item) : [...current, item];
    updateFilter(key, next, cascadeReset);
  };

  const resetAll = () => {
    const fresh = {
      sessionYears: [term.year],
      semesters: [term.semester],
      branches: [],
      years: [],
      courseIds: [],
      sectionIds: [],
      workIds: [],
      studentSearch: '',
      submissionFilters: [],
    };
    setNotice('');
    setError('');
    setFilters(fresh);
    setSelectedWorkIds([]);
    setLoadingPreview(true);
    setConfiguring(false);
  };

  const handleDownload = async () => {
    if (!request) return;
    setDownloading(true);
    setError('');
    setNotice('');
    try {
      const res = await apiPost('/download', request);
      const disp = res.headers.get('Content-Disposition') || '';
      const match = disp.match(/filename\*?=(?:UTF-8'')?["']?([^;"']+)/i);
      const filename = match ? decodeURIComponent(match[1]) : 'RGUKT_LabExport.zip';
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
      setNotice(`Downloaded ${filename} (${selectedWorkIds.length} batch${selectedWorkIds.length === 1 ? '' : 'es'}).`);
    } catch (e) {
      setError(e.message);
      if (e.status === 409 || e.code === 'STALE_PREVIEW') {
        setRefresh(n => n + 1);
      }
    } finally {
      setDownloading(false);
    }
  };

  const handleEvaluations = async () => {
    setExporting(true);
    setError('');
    setNotice('');
    try {
      await downloadEvaluations({ workIds: selectedWorkIds, studentPdfs: withPdfs });
      setNotice('Evaluation ZIP downloaded.');
    } catch (e) {
      setError(e.message);
    } finally {
      setExporting(false);
    }
  };

  const rows = preview?.rows || [];
  const selectedRows = rows.filter((r) => selectedWorkIds.includes(r.workId));
  const totals = selectedWorkIds.length ? exact?.totals || {} : {};

  return (
    <div className="academic-detail">
      <div ref={reports}><EvaluationJobs revision={revision} /></div>
      <Panel
        title="Select lab assignments"
        actions={
          <div className="academic-row" style={{ gap: '0.5rem' }}>
            <button type="button" className="btn-secondary" onClick={resetAll}>Reset</button>
            <button
              type="button"
              className="btn-secondary"
              onClick={() => setRefresh(n => n + 1)}
              disabled={loadingPreview}
            >
              {loadingPreview ? 'Refreshing…' : 'Refresh Preview'}
            </button>
            <button
              type="button"
              className="btn-admin-add-user"
              onClick={handleDownload}
              disabled={downloading || !request}
            >
              {downloading ? 'Preparing ZIP…' : `Download submissions ZIP (${selectedWorkIds.length})`}
            </button>
          </div>
        }
      >
        <div className="academic-panel-body academic-detail">
          <p className="academic-muted" style={{ marginTop: 0 }}>
            Select labs and weeks below. Evaluate the latest submissions here or download a ZIP for offline review. All reports stay private to the admin.
          </p>
          <Notice error>{error}</Notice>
          <Notice>{notice}</Notice>

          <div className="academic-instructions academic-detail">
            <strong>Evaluation ZIP</strong>
            <span>The newest AI evaluation of each student in the selected weeks: result, OCR text, report page (HTML) and the lab manual PDF of the week.</span>
            <label className="aie-check-line" style={{ margin: 0 }}>
              <input type="checkbox" checked={withPdfs} onChange={(e) => setWithPdfs(e.target.checked)} />
              <span>Add the students’ PDF records (larger file)</span>
            </label>
            <div>
              <button type="button" className="btn-secondary" onClick={handleEvaluations} disabled={exporting || !selectedWorkIds.length}>
                {exporting ? 'Preparing ZIP…' : `Download evaluation ZIP (${selectedWorkIds.length})`}
              </button>
            </div>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 220px), 1fr))', gap: '0.9rem', marginBottom: '0.75rem' }}>
            <MultiChipSelect
              label="Academic Session"
              options={options.sessionYears || []}
              selected={filters.sessionYears}
              onToggle={(v) => toggle('sessionYears', v, ['semesters', 'branches', 'years', 'courseIds', 'sectionIds', 'workIds'])}
              onAll={() => updateFilter('sessionYears', [], ['semesters', 'branches', 'years', 'courseIds', 'sectionIds', 'workIds'])}
              getKey={(v) => v}
              getLabel={(v) => sessionLabel(v)}
            />
            <MultiChipSelect
              label="Semester"
              options={options.semesters || []}
              selected={filters.semesters}
              onToggle={(v) => toggle('semesters', v, ['branches', 'years', 'courseIds', 'sectionIds', 'workIds'])}
              onAll={() => updateFilter('semesters', [], ['branches', 'years', 'courseIds', 'sectionIds', 'workIds'])}
              getKey={(v) => v}
              getLabel={(v) => `Sem ${v}`}
            />
            <MultiChipSelect
              label="Branch"
              options={options.branches || []}
              selected={filters.branches}
              onToggle={(v) => toggle('branches', v, ['years', 'courseIds', 'sectionIds', 'workIds'])}
              onAll={() => updateFilter('branches', [], ['years', 'courseIds', 'sectionIds', 'workIds'])}
              getKey={(v) => v}
              getLabel={(v) => v}
            />
            <MultiChipSelect
              label="Year"
              options={options.years || []}
              selected={filters.years}
              onToggle={(v) => toggle('years', v, ['courseIds', 'sectionIds', 'workIds'])}
              onAll={() => updateFilter('years', [], ['courseIds', 'sectionIds', 'workIds'])}
              getKey={(v) => v}
              getLabel={(v) => v}
            />
            <MultiChipSelect
              label="Subject / Lab"
              options={options.courses || []}
              selected={filters.courseIds}
              onToggle={(v) => toggle('courseIds', v, ['sectionIds', 'workIds'])}
              onAll={() => updateFilter('courseIds', [], ['sectionIds', 'workIds'])}
              getKey={(c) => c.id}
              getLabel={(c) => (c.code ? `${c.name} (${c.code}) · ${c.branch}` : `${c.name} · ${c.branch}`)}
            />
            <MultiChipSelect
              label="Section"
              options={options.sections || []}
              selected={filters.sectionIds}
              onToggle={(v) => toggle('sectionIds', v, ['workIds'])}
              onAll={() => updateFilter('sectionIds', [], ['workIds'])}
              getKey={(s) => s.id}
              getLabel={(s) => `${s.name} (${s.yearLevel})`}
            />
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 220px), 1fr))', gap: '0.9rem', marginBottom: '0.75rem' }}>
            <div>
              <label style={{ fontSize: '0.78rem', fontWeight: 600, color: '#334155', display: 'block', marginBottom: '0.3rem' }}>
                Student ID Search (optional)
              </label>
              <input
                type="text"
                className="form-input"
                placeholder="e.g. N240443"
                value={filters.studentSearch}
                onChange={(e) => updateFilter('studentSearch', e.target.value)}
              />
            </div>
            <MultiChipSelect
              label="Submission Filters"
              options={SUBMISSION_FLAGS}
              selected={filters.submissionFilters}
              onToggle={(v) => toggle('submissionFilters', v)}
              onAll={() => updateFilter('submissionFilters', [])}
              getKey={(s) => s.value}
              getLabel={(s) => s.label}
            />
          </div>

          {loadingOpts && <p className="academic-muted">Updating filter options…</p>}

          <div style={{ display: 'flex', flexWrap: 'wrap', gap: '1rem', padding: '0.75rem 1rem', background: '#f8fafc', borderRadius: '8px', border: '1px solid #e2e8f0', fontSize: '0.84rem' }}>
            <span><strong>Selected batches:</strong> {selectedRows.length} / {rows.length}</span>
            <span><strong>Distinct students (selected):</strong> {totals.distinctStudents ?? 0}</span>
            <span><strong>Student-assignment pairs:</strong> {totals.studentAssignments ?? 0}</span>
            <span><strong>Submitted:</strong> {totals.submittedCount ?? 0}</span>
            <span><strong>Missing:</strong> {totals.missingCount ?? 0}</span>
            <span><strong>Incomplete:</strong> {totals.incompleteCount ?? 0}</span>
            <span><strong>Late:</strong> {totals.lateCount ?? 0}</span>
            <span><strong>Files:</strong> {totals.fileCount ?? 0}</span>
            <span><strong>Est. manuals:</strong> {formatBytes(totals.estimatedMaterialBytes)}</span>
          </div>

          <div className="academic-row export-selection">
            <button
              type="button"
              className="btn-secondary"
              onClick={() => setSelectedWorkIds(rows.map((r) => r.workId))}
              disabled={!rows.length}
            >
              Select all matching ({rows.length})
            </button>
            <button
              type="button"
              className="btn-secondary"
              onClick={() => setSelectedWorkIds([])}
              disabled={!selectedWorkIds.length}
            >
              Clear selection
            </button>
          </div>
        </div>

        <AcademicTable
          rows={rows}
          empty={loadingPreview ? 'Loading matching assignments…' : 'No assignments match the selected filters.'}
          columns={[
            ['Select', (row) => (
              <input
                type="checkbox"
                aria-label={`Select work ${row.workId}`}
                checked={selectedWorkIds.includes(row.workId)}
                onChange={() => setSelectedWorkIds((prev) => (
                  prev.includes(row.workId) ? prev.filter((id) => id !== row.workId) : [...prev, row.workId]
                ))}
              />
            )],
            ['Work', (row) => <><strong>W{row.weekNumber}</strong> <small className="academic-muted">#{row.workId}</small><div>{row.weekTitle || '—'}</div></>],
            ['Context', (row) => `${row.academicSession} · Sem ${row.semester} · ${row.branch} · ${row.yearLevel} · ${row.sectionName}`],
            ['Course', (row) => row.courseCode ? `${row.courseName} (${row.courseCode})` : row.courseName],
            ['Manual', (row) => row.manualAvailable ? <Status tone="good">Attached</Status> : <Status tone="warn">Missing</Status>],
            ['Aud / Sub / Miss', (row) => `${row.audienceCount} / ${row.submittedCount} / ${row.missingCount}`],
            ['Inc / Late', (row) => `${row.missingPdfCount + row.missingCodeCount} / ${row.lateCount}`],
            ['Files', (row) => row.fileCount],
          ]}
        />
        <div className="academic-panel-body academic-row">
          <button type="button" className="btn-admin-add-user" onClick={() => setConfiguring(v => !v)}
            disabled={!configuring && (!request || !totals.submittedCount)}>
            {configuring ? 'Close setup' : `Evaluate selected (${selectedRows.length})`}
          </button>
          <span className="academic-muted">{partial && !exact ? 'Checking selected assignments…' :
            `${totals.submittedCount ?? 0} submissions selected`}</span>
        </div>
      </Panel>
      {configuring && <EvaluationForm rows={selectedRows} request={totals.submittedCount ? request : null} onQueued={() => {
        setRevision(r => r + 1);
        setConfiguring(false);
        reports.current?.scrollIntoView({ behavior: 'smooth' });
      }} />}
    </div>
  );
}
