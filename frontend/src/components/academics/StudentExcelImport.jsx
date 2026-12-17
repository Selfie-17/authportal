import React, { useState } from 'react';
import Pagination from '../admin/Pagination';
import { ADMIN_ACADEMIC_API, sendAcademic } from '../../services/academicsService';
import { AcademicTable, Field, Notice, Panel, Status, currentTerm } from './AcademicUI';

const PAGE_SIZE = 15;

export default function StudentExcelImport({ base, years = [], onImported }) {
  const term = currentTerm();
  const [preview, setPreview] = useState(null);
  const [skipped, setSkipped] = useState([]);
  const [page, setPage] = useState(1);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const displayedRows = preview?.rows ?? skipped;
  async function upload(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setMessage('');
    setSkipped([]);
    const form = new FormData(event.currentTarget);
    const branchMode = form.get('branchMode');
    if (base && branchMode === 'workbook') {
      form.append('useWorkbookBranch', 'true');
    }
    form.delete('branchMode');
    const confirming = event.nativeEvent.submitter?.value === 'confirm';
    if (confirming && preview) form.append('fingerprint', preview.fingerprint);
    try {
      const endpoint = base
        ? `${base}/import`
        : `${ADMIN_ACADEMIC_API}/student-import/${form.get('session')}/${form.get('semester')}`;
      const result = await sendAcademic(endpoint, form);
      setPage(1);
      if (confirming) {
        setPreview(null);
        setSkipped(result.rows.filter((row) => row.action === 'Invalid'));
        setMessage(`Import completed. ${result.additions} added, ${result.updates} updated, ${result.unchanged} unchanged, ${result.invalid} skipped.`);
        onImported();
      } else setPreview(result);
    } catch (failure) {
      setError(failure.message);
      if (confirming) setPreview(null);
    } finally { setBusy(false); }
  }
  return <Panel title="Import students from Excel" className="academic-import">
    <form className="academic-panel-body academic-form" onSubmit={upload} onChange={() => {
      setPreview(null);
      setSkipped([]);
      setMessage('');
    }}>
      <p className="academic-muted">{base
        ? 'Use a .xlsx workbook with Student ID, Name and Email columns. Include Year and Section in the workbook or set defaults below.'
        : 'Upload a student-list .xlsx workbook. The preview shows the sheet, branch, year, and section the portal identified.'}</p>
      <div className="academic-row">
        <Field label="Excel workbook"><input type="file" name="workbook" accept=".xlsx" required disabled={busy} /></Field>
        {base ? <>
          <Field label="Default branch"><select className="form-select" name="branchMode" defaultValue="workbook">
            <option value="workbook">Use workbook branch</option>
            <option value="selected">Selected branch only</option>
          </select></Field>
          <Field label="Default year"><select className="form-select" name="year" defaultValue="">
            <option value="">Use workbook year</option>
            {years.map((year) => <option key={year} value={year}>{year}</option>)}
          </select></Field>
          <Field label="Default section"><input className="form-input" name="section" maxLength={50} placeholder="Optional" /></Field>
        </> : <>
          <Field label="Session start year"><input className="form-input" name="session" type="number"
            min="2000" max="2100" defaultValue={term.year} required /></Field>
          <Field label="Semester"><select className="form-select" name="semester" defaultValue={term.semester}>
            <option value="1">Semester 1</option><option value="2">Semester 2</option>
          </select></Field>
        </>}
      </div>
      {preview?.sessionWarning && <p className="academic-import-warning" role="status">{preview.sessionWarning}</p>}
      <div className="academic-row">
        <button type="submit" className="btn-secondary" value="preview" disabled={busy}>Preview import</button>
        {preview && <button type="submit" value="confirm" className="btn-admin-add-user"
          disabled={busy || preview.invalid === preview.rows.length}>{preview.invalid ? 'Import valid students' : 'Confirm import'}</button>}
      </div>
      <Notice>{message}</Notice><Notice error>{error}</Notice>
    </form>
    {displayedRows.length > 0 && <>
      <div className="academic-import-preview">
        {preview ? <>
          <div className="academic-row" aria-label="Import totals">
            <Status tone="good">{preview.additions} added</Status>
            <Status>{preview.updates} updated</Status>
            <Status>{preview.unchanged} unchanged</Status>
            <Status tone={preview.invalid ? 'bad' : 'neutral'}>{preview.invalid} invalid</Status>
          </div>
          <p className="academic-muted">Sheet {preview.sheet}</p>
          {preview.invalid > 0 && <p className="academic-muted">{preview.invalid === preview.rows.length
            ? 'Correct at least one row before importing.' : 'Invalid rows will be skipped.'}</p>}
        </> : <strong>Skipped rows</strong>}
      </div>
      <AcademicTable rows={displayedRows.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).map((row) => ({ ...row, id: row.row }))} columns={[
        ['Row', 'row'], ['Student ID', 'studentId'], ['Name', 'name'], ['Branch', 'branch'], ['Year', 'year'], ['Section', 'section'],
        ['Result', (row) => <><Status tone={row.error ? 'bad' : row.action === 'Add' ? 'good' : 'neutral'}>{preview ? row.action : 'Skipped'}</Status>
          {row.error && <small>{row.error}</small>}</>],
      ]} />
      <Pagination currentPage={page} totalItems={displayedRows.length} itemsPerPage={PAGE_SIZE} onPageChange={setPage} />
    </>}
  </Panel>;
}
