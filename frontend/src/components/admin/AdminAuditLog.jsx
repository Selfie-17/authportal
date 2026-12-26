import React, { useEffect, useRef, useState } from 'react';
import LoadFailure from './LoadFailure';
import Pagination from './Pagination';
import { Choice } from './AdminSubmissions';
import { istTime } from '../academics/AcademicUI';
import { adminService } from '../../services/adminService';
import { MODULE_NAMES, actionName, actorName, targetName } from '../../utils/audit';

const NO_FILTERS = { from: '', to: '', module: '', action: '', role: '', actor: '', outcome: '', search: '' };
const ROLE_NAMES = { ADMIN: 'Administrator', TEACHER: 'Teacher', STUDENT: 'Student', SYSTEM: 'System' };
const muted = { fontSize: '0.785rem', color: '#64748b', marginTop: '0.15rem' };

function TextFilter({ label, type = 'text', ...input }) {
  return (
    <div>
      <label className="filter-label" style={{ fontSize: '0.75rem' }}>{label}
        <input type={type} className="filter-search-input" {...input} onChange={(e) => input.onChange(e.target.value)} />
      </label>
    </div>
  );
}

/** Who changed what and when. The records can only be read. */
export default function AdminAuditLog() {
  const [filters, setFilters] = useState(NO_FILTERS);
  const [options, setOptions] = useState(null);
  const [oldestFirst, setOldestFirst] = useState(false);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(25);
  const [data, setData] = useState({ items: [], totalItems: 0 });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [revision, setRevision] = useState(0);
  const [open, setOpen] = useState(null);
  const typedRef = useRef(false);
  const wrongRange = filters.from && filters.to && filters.to < filters.from;

  const choose = (change) => {
    typedRef.current = 'actor' in change || 'search' in change;
    setFilters((now) => ({ ...now, ...change }));
    setPage(1);
  };

  useEffect(() => {
    if (wrongRange) return undefined;
    const controller = new AbortController();
    setLoading(true);
    const timer = setTimeout(async () => {
      try {
        const next = await adminService.getAuditEvents({
          ...Object.fromEntries(Object.entries(filters).map(([name, value]) => [name, value.trim()])),
          oldestFirst, page: page - 1, size, signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        const lastPage = Math.max(1, Math.ceil(next.totalItems / size));
        if (page > lastPage) {
          setPage(lastPage);
          return;
        }
        setData(next);
        setError('');
        setLoading(false);
      } catch (err) {
        if (controller.signal.aborted) return;
        setError(err.message || 'Failed to load the audit records.');
        setLoading(false);
      }
    }, typedRef.current ? 250 : 0);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [filters, wrongRange, oldestFirst, page, size, revision]);

  useEffect(() => {
    if (options) return undefined;
    let current = true;
    adminService.getAuditEvents({}, '/options')
      .then((found) => { if (current) setOptions(found); })
      .catch((err) => console.error('Failed to load the audit filters:', err));
    return () => { current = false; };
  }, [options, filters, revision]);

  const { items, totalItems } = data;
  const filtered = Object.values(filters).some(Boolean);

  return (
    <div className="admin-card-container">
      <div className="admin-card-header-bar" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '1rem' }}>
        <h2 className="admin-card-header-title">Audit Log</h2>
        <button type="button" className="btn-secondary" disabled={loading} onClick={() => setRevision((now) => now + 1)}>Refresh</button>
      </div>

      <div className="admin-filters-bar">
        <div className="console-sub-filters console-audit-filters" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))', gap: '0.75rem', width: '100%' }}>
          <TextFilter label="From" type="date" value={filters.from} max={filters.to || undefined} onChange={(from) => choose({ from })} />
          <TextFilter label="To" type="date" value={filters.to} min={filters.from || undefined} onChange={(to) => choose({ to })} />
          <Choice label="Module" all="All modules" value={filters.module} onChange={(module) => choose({ module })}>
            {(options?.modules || []).map((name) => <option key={name} value={name}>{MODULE_NAMES[name] || name}</option>)}
          </Choice>
          <Choice label="Action" all="All actions" value={filters.action} onChange={(action) => choose({ action })}>
            {(options?.actions || []).map((name) => <option key={name} value={name}>{actionName(name)}</option>)}
          </Choice>
          <Choice label="Role" all="All roles" value={filters.role} onChange={(role) => choose({ role })}>
            {(options?.roles || []).map((name) => <option key={name} value={name}>{ROLE_NAMES[name] || name}</option>)}
          </Choice>
          <Choice label="Result" all="Any result" value={filters.outcome} onChange={(outcome) => choose({ outcome })}>
            <option value="DONE">Done</option>
            <option value="FAILED">Failed or refused</option>
          </Choice>
          <TextFilter label="Person" placeholder="Part of the name" maxLength={100} value={filters.actor} onChange={(actor) => choose({ actor })} />
          <TextFilter label="Search" placeholder="Record, details or request ID" maxLength={100} value={filters.search} onChange={(search) => choose({ search })} />
        </div>
        <div style={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: '0.75rem', fontSize: '0.8rem', color: '#64748b', width: '100%' }}>
          <span aria-live="polite" style={{ marginRight: 'auto' }}>
            {loading || error || wrongRange ? ' ' : `${totalItems} ${totalItems === 1 ? 'event' : 'events'}`}
          </span>
          <label style={{ display: 'inline-flex', alignItems: 'center', gap: '0.4rem' }}>Rows per page
            <select className="filter-select" style={{ width: 'auto', minWidth: 0 }} value={size} onChange={(e) => { setSize(Number(e.target.value)); setPage(1); }}>
              {[25, 50, 100].map((n) => <option key={n} value={n}>{n}</option>)}
            </select>
          </label>
          <button type="button" className="btn-secondary" disabled={!filtered} onClick={() => { typedRef.current = false; setFilters(NO_FILTERS); setPage(1); }}>
            Reset filters
          </button>
        </div>
      </div>

      {wrongRange ? (
        <p role="alert" style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>The end date is before the start date.</p>
      ) : loading ? (
        <div style={{ textAlign: 'center', padding: '3.5rem 1rem' }}>
          <div className="spinner" style={{ margin: '0 auto 1rem' }} />
          <p style={{ color: '#64748b' }}>Loading audit records...</p>
        </div>
      ) : error ? (
        <LoadFailure message={error} onRetry={() => setRevision((now) => now + 1)} />
      ) : items.length === 0 ? (
        <div style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
          <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>No events found</h4>
          <p style={{ fontSize: '0.85rem' }}>{filtered ? 'No recorded action matched the selected filters.' : 'Actions appear here as soon as they are recorded.'}</p>
        </div>
      ) : (
        <>
          <div className="modern-table-responsive">
            <table className="modern-table console-audit">
              <thead>
                <tr>
                  <th aria-sort={oldestFirst ? 'ascending' : 'descending'}>
                    <button type="button" className="console-sort" title="Sort by date" onClick={() => { setOldestFirst((now) => !now); setPage(1); }}>
                      Date and time <span aria-hidden="true">{oldestFirst ? '▲' : '▼'}</span>
                    </button>
                  </th>
                  <th>Action</th>
                  <th>Person</th>
                  <th>Record</th>
                  <th>Result</th>
                  <th style={{ textAlign: 'right' }}>Details</th>
                </tr>
              </thead>
              <tbody>
                {items.map((event) => (
                  <React.Fragment key={event.id}>
                    <tr>
                      <td data-label="Date and time">{istTime(event.createdAt)}</td>
                      <td data-label="Action"><strong>{actionName(event.action)}</strong><div style={muted}>{MODULE_NAMES[event.module] || event.module}</div></td>
                      <td data-label="Person">{actorName(event)}<div style={muted}>{ROLE_NAMES[event.actorRole] || event.actorRole}</div></td>
                      <td data-label="Record">{targetName(event)}</td>
                      <td data-label="Result"><span style={{ fontWeight: 600, color: event.outcome === 'DONE' ? '#047857' : '#b91c1c' }}>{event.outcome === 'DONE' ? 'Done' : 'Failed'}</span></td>
                      <td data-label="Details" style={{ textAlign: 'right' }}>
                        <button type="button" className="btn-secondary" aria-expanded={open === event.id}
                          aria-label={`${open === event.id ? 'Hide' : 'Show'} details of event ${event.id}`}
                          onClick={() => setOpen(open === event.id ? null : event.id)}>
                          {open === event.id ? 'Hide' : 'Show'}
                        </button>
                      </td>
                    </tr>
                    {open === event.id && (
                      <tr className="console-audit-detail">
                        <td colSpan={6}>
                          <div>{event.details || 'No further details were recorded.'}</div>
                          <div style={muted}>Event {event.id} · Request ID {event.requestId || 'none'}</div>
                        </td>
                      </tr>
                    )}
                  </React.Fragment>
                ))}
              </tbody>
            </table>
          </div>
          <Pagination currentPage={page} totalItems={totalItems} itemsPerPage={size} onPageChange={setPage} />
        </>
      )}
    </div>
  );
}
