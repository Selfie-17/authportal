import React, { useState, useEffect, useMemo } from 'react';
import Pagination from '../components/admin/Pagination';
import Navbar from '../components/Navbar';
import { adminCodingAnalyticsService } from '../services/codingAnalyticsService';
import '../styles/portal.css';
import '../styles/compiler.css';

const SESSION_PAGE_SIZE = 12;

function formatDuration(ms) {
  if (ms == null) return '—';
  const totalSec = Math.floor(ms / 1000);
  const min = Math.floor(totalSec / 60);
  const sec = totalSec % 60;
  return min > 0 ? `${min}m ${sec}s` : `${sec}s`;
}

function formatTs(ts) {
  if (!ts) return '—';
  return new Date(ts).toLocaleString();
}

function formatTimeOnly(ts) {
  if (!ts) return '--:--:--';
  return new Date(ts).toLocaleTimeString();
}

function computeLineDiff(beforeText, afterText) {
  const a = (beforeText || '').split('\n');
  const b = (afterText || '').split('\n');
  const aSet = new Set(a);
  const bSet = new Set(b);
  return {
    beforeLines: a.map((line) => ({ line, removed: !bSet.has(line) })),
    afterLines: b.map((line) => ({ line, added: !aSet.has(line) })),
  };
}

export default function AdminCodingAnalyticsPage() {
  const [filters, setFilters] = useState({
    studentId: '',
    studentName: '',
    language: 'ALL',
    status: 'ALL',
  });
  const [sessionPage, setSessionPage] = useState(1);
  const detailRef = React.useRef(null);
  const sessionsRef = React.useRef(null);
  const [overview, setOverview] = useState(null);
  const [trackingEnabled, setTrackingEnabled] = useState(false);
  const [statusBusy, setStatusBusy] = useState(false);
  const [statusNotice, setStatusNotice] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  const [selectedSessionId, setSelectedSessionId] = useState(null);
  const [detail, setDetail] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);

  const [snapIndex, setSnapIndex] = useState(0);
  const [beforeSnap, setBeforeSnap] = useState(null);
  const [afterSnap, setAfterSnap] = useState(null);
  const [diffFile, setDiffFile] = useState('');
  const [playing, setPlaying] = useState(false);

  // Paging and refreshing keep the filters that were applied, not those still being typed.
  const appliedRef = React.useRef(filters);

  const loadRef = React.useRef(0);

  const loadOverview = async (page = 1) => {
    const load = ++loadRef.current; // a slower answer to an earlier choice is ignored
    setLoading(true);
    setError('');
    try {
      const [data, status] = await Promise.all([
        adminCodingAnalyticsService.getOverview({ ...appliedRef.current, page: page - 1, size: SESSION_PAGE_SIZE }),
        adminCodingAnalyticsService.getStatus(),
      ]);
      if (load !== loadRef.current) return;
      const lastPage = Math.max(1, Math.ceil((data?.totalSessions || 0) / SESSION_PAGE_SIZE));
      if (page > lastPage) {
        await loadOverview(lastPage);
        return;
      }
      setOverview(data);
      setSessionPage(page);
      setTrackingEnabled(Boolean(status?.enabled ?? data?.trackingEnabled));
    } catch (err) {
      if (load === loadRef.current) setError(err.message || 'Failed to load coding analytics.');
    } finally {
      if (load === loadRef.current) setLoading(false);
    }
  };

  const toggleTracking = async () => {
    const next = !trackingEnabled;
    setStatusBusy(true);
    setError('');
    setStatusNotice('');
    try {
      const updated = await adminCodingAnalyticsService.setStatus(next);
      setTrackingEnabled(Boolean(updated?.enabled));
      setStatusNotice(
        updated?.enabled
          ? 'Code tracking and snapshots are now enabled.'
          : 'Code tracking and snapshots are now paused (disabled).'
      );
    } catch (err) {
      setError(err.message || 'Failed to update tracking status.');
    } finally {
      setStatusBusy(false);
    }
  };

  useEffect(() => {
    loadOverview();
  }, []);

  const openSession = async (sessionId) => {
    setSelectedSessionId(sessionId);
    setDetail(null);
    setDetailLoading(true);
    setPlaying(false);
    try {
      const data = await adminCodingAnalyticsService.getSessionDetail(sessionId);
      setDetail(data);
      setSnapIndex(Math.max(0, (data.snapshots?.length || 1) - 1));
    } catch (err) {
      setError(err.message || 'Failed to load session details.');
    } finally {
      setDetailLoading(false);
    }
  };

  useEffect(() => {
    if (detail && !detailLoading) {
      detailRef.current?.focus({ preventScroll: true });
      detailRef.current?.scrollIntoView({ block: 'start' });
    }
  }, [detail, detailLoading]);

  // Load before/after snapshots for the Code Evolution Viewer
  useEffect(() => {
    const snaps = detail?.snapshots || [];
    if (!selectedSessionId || snaps.length === 0) {
      setBeforeSnap(null);
      setAfterSnap(null);
      return;
    }
    const idx = Math.min(snapIndex, snaps.length - 1);
    const afterMeta = snaps[idx];
    const beforeMeta = idx > 0 ? snaps[idx - 1] : null;

    let cancelled = false;
    Promise.all([
      beforeMeta ? adminCodingAnalyticsService.getSnapshot(selectedSessionId, beforeMeta.snapshotSeq) : Promise.resolve(null),
      adminCodingAnalyticsService.getSnapshot(selectedSessionId, afterMeta.snapshotSeq),
    ])
      .then(([b, a]) => {
        if (cancelled) return;
        setBeforeSnap(b);
        setAfterSnap(a);
        const firstPath = a?.activeFile || a?.files?.[0]?.path || '';
        setDiffFile((prev) => (a?.files?.some((f) => f.path === prev) ? prev : firstPath));
      })
      .catch((err) => { if (!cancelled) setError(err.message || 'The code snapshot could not be loaded.'); });

    return () => {
      cancelled = true;
    };
  }, [selectedSessionId, detail, snapIndex]);

  // Snapshot playback timer
  useEffect(() => {
    const snaps = detail?.snapshots || [];
    if (!playing || snaps.length <= 1) return undefined;
    const t = setInterval(() => {
      setSnapIndex((prev) => {
        if (prev + 1 >= snaps.length) {
          setPlaying(false);
          return prev;
        }
        return prev + 1;
      });
    }, 1200);
    return () => clearInterval(t);
  }, [playing, detail]);

  const diffData = useMemo(() => {
    const beforeContent = beforeSnap?.files?.find((f) => f.path === diffFile)?.content || '';
    const afterContent = afterSnap?.files?.find((f) => f.path === diffFile)?.content || '';
    return computeLineDiff(beforeContent, afterContent);
  }, [beforeSnap, afterSnap, diffFile]);

  return (
    <div className="portal-layout">
      <Navbar />

      <main className="portal-container coding-analytics">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12, marginBottom: 18 }}>
          <div style={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 10 }}>
            <h1>Coding analytics</h1>
            <span
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 6,
                padding: '4px 10px',
                borderRadius: 9999,
                fontSize: '0.78rem',
                fontWeight: 500,
                background: trackingEnabled ? '#DCFCE7' : '#FEF3C7',
                color: trackingEnabled ? '#166534' : '#92400E',
                border: `1px solid ${trackingEnabled ? '#86EFAC' : '#FCD34D'}`,
              }}
            >
              <span
                aria-hidden="true"
                style={{
                  width: 7,
                  height: 7,
                  borderRadius: '50%',
                  background: trackingEnabled ? '#16A34A' : '#D97706',
                }}
              />
              {trackingEnabled ? 'Tracking on' : 'Tracking paused'}
            </span>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <button
              type="button"
              disabled={statusBusy}
              onClick={toggleTracking}
              style={{
                padding: '8px 14px',
                borderRadius: 8,
                fontSize: '0.84rem',
                fontWeight: 500,
                cursor: statusBusy ? 'not-allowed' : 'pointer',
                border: trackingEnabled ? '1px solid #FECACA' : '1px solid var(--color-primary)',
                background: trackingEnabled ? '#FEF2F2' : 'var(--color-primary)',
                color: trackingEnabled ? '#DC2626' : '#FFFFFF',
                opacity: statusBusy ? 0.65 : 1,
              }}
            >
              {statusBusy
                ? 'Updating...'
                : trackingEnabled
                  ? 'Disable Tracking'
                  : 'Enable Tracking'}
            </button>
            <button type="button" className="ide-btn" onClick={() => loadOverview(sessionPage)}>
              Refresh
            </button>
          </div>
        </div>

        {!trackingEnabled && (
          <div
            style={{
              marginBottom: 16,
              padding: '10px 14px',
              borderRadius: 10,
              background: '#FFFBEB',
              border: '1px solid #FDE68A',
              color: '#92400E',
              fontSize: '0.86rem',
              fontWeight: 500,
            }}
          >
            Tracking is paused. New sessions and code snapshots won’t be recorded.
          </div>
        )}

        {statusNotice && (
          <div
            style={{
              marginBottom: 16,
              padding: '10px 14px',
              borderRadius: 10,
              background: 'var(--color-primary-light)',
              border: '1px solid var(--color-primary-border)',
              color: 'var(--color-primary-hover)',
              fontSize: '0.86rem',
              fontWeight: 600,
            }}
          >
            {statusNotice}
          </div>
        )}

        {error && (
          <div className="alert-error" style={{ marginBottom: 16 }}>
            {error}
          </div>
        )}

        {/* Overview KPIs */}
        {overview && (
          <section className="ca-grid-kpi" aria-label="Analytics Overview">
            <div className="ca-kpi">
              <span>Total Sessions</span>
              <strong>{overview.totalSessions}</strong>
            </div>
            <div className="ca-kpi">
              <span>Active Students</span>
              <strong>{overview.totalStudents}</strong>
            </div>
            <div className="ca-kpi">
              <span>Total Tracked Time</span>
              <strong>{formatDuration(overview.totalTrackedMs)}</strong>
            </div>
            <div className="ca-kpi">
              <span>Compile Attempts</span>
              <strong>{overview.totalCompileAttempts}</strong>
            </div>
            <div className="ca-kpi">
              <span>Compile Success / Fail</span>
              <strong>
                <span style={{ color: '#16A34A' }}>{overview.totalCompileSuccesses}</span>
                {' / '}
                <span style={{ color: '#DC2626' }}>{overview.totalCompileFailures}</span>
              </strong>
            </div>
            <div className="ca-kpi">
              <span>Runtime Errors</span>
              <strong style={{ color: '#D97706' }}>{overview.totalRuntimeErrors}</strong>
            </div>
          </section>
        )}

        {/* Filters */}
        <section className="portal-card" style={{ marginBottom: 18, padding: 16 }}>
          <form className="session-filters" onSubmit={(event) => { event.preventDefault(); appliedRef.current = filters; loadOverview(); }}>
            <div>
              <label htmlFor="session-studentId">ID or email</label>
              <input
                type="text"
                id="session-studentId"
                value={filters.studentId}
                onChange={(e) => setFilters((f) => ({ ...f, studentId: e.target.value }))}
                placeholder="e.g. N210001"
              />
            </div>
            <div>
              <label htmlFor="session-studentName">Name</label>
              <input
                type="text"
                id="session-studentName"
                value={filters.studentName}
                onChange={(e) => setFilters((f) => ({ ...f, studentName: e.target.value }))}
                placeholder="Search name..."
              />
            </div>
            <div>
              <label htmlFor="session-language">Language</label>
              <select
                id="session-language"
                value={filters.language}
                onChange={(e) => setFilters((f) => ({ ...f, language: e.target.value }))}
              >
                <option value="ALL">All Languages</option>
                <option value="c">C</option>
                <option value="java">Java</option>
              </select>
            </div>
            <div>
              <label htmlFor="session-status">Status</label>
              <select
                id="session-status"
                value={filters.status}
                onChange={(e) => setFilters((f) => ({ ...f, status: e.target.value }))}
              >
                <option value="ALL">All Statuses</option>
                <option value="ACTIVE">Active</option>
                <option value="ENDED">Ended</option>
              </select>
            </div>
            <button type="submit" className="btn-primary">Apply filters</button>
          </form>
        </section>

        {/* Sessions Table */}
        <section className="portal-card recorded-sessions" ref={sessionsRef} tabIndex={-1}>
          <h2>Recorded sessions</h2>
          {loading ? (
            <p style={{ color: '#64748B' }}>Loading sessions...</p>
          ) : !overview?.sessions?.length ? (
            <p style={{ color: '#64748B' }}>No coding sessions recorded yet.</p>
          ) : (
            <div style={{ overflowX: 'auto' }}>
              <table className="modern-table admin-records session-records">
                <thead>
                  <tr>
                    <th>Student</th>
                    <th>Language</th>
                    <th>Status</th>
                    <th>Started</th>
                    <th>Active Time</th>
                    <th>Compiles (OK/Fail)</th>
                    <th>Events / Snaps</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {overview.sessions.map((s) => (
                    <tr key={s.sessionId}>
                      <td>
                        <strong>{s.userName}</strong>
                        <div style={{ fontSize: '0.78rem', color: '#64748B' }}>{s.userEmail}</div>
                      </td>
                      <td data-label="Language">{s.language?.toUpperCase()}</td>
                      <td data-label="Status">{s.status}</td>
                      <td data-label="Started">{formatTs(s.startedAt)}</td>
                      <td data-label="Active time">{formatDuration(s.activeDurationMs)}</td>
                      <td data-label="Compiles (OK/fail)">
                        {s.compileAttempts} ({s.compileSuccesses}/{s.compileFailures})
                      </td>
                      <td data-label="Events / snapshots">
                        {s.totalEvents} / {s.snapshotCount}
                      </td>
                      <td>
                        <button type="button" className="ide-btn" onClick={() => openSession(s.sessionId)}>
                          Inspect
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {overview.totalSessions > SESSION_PAGE_SIZE && (
                <Pagination currentPage={sessionPage} totalItems={overview.totalSessions}
                  itemsPerPage={SESSION_PAGE_SIZE} onPageChange={(next) => {
                    loadOverview(next);
                    sessionsRef.current?.scrollIntoView({ block: 'start' });
                  }} />
              )}
            </div>
          )}
        </section>

        {/* Session Detail, Journey Timeline, Code Evolution & Exports */}
        {selectedSessionId && (
          <section className="portal-card session-detail" tabIndex={-1} ref={detailRef} aria-label="Session details">
            {detailLoading ? (
              <p style={{ color: '#64748B' }}>Loading session analytics...</p>
            ) : detail ? (
              <>
                <button className="session-back" type="button" onClick={() => {
                  sessionsRef.current?.focus({ preventScroll: true });
                  sessionsRef.current?.scrollIntoView({ block: 'start' });
                }}>↑ Back to sessions</button>
                <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, marginBottom: 16 }}>
                  <div>
                    <h2 style={{ margin: 0, fontSize: '1.15rem' }}>
                      Session: {detail.session.userName} ({detail.session.language?.toUpperCase()})
                    </h2>
                    <p style={{ margin: '4px 0 0', fontSize: '0.82rem', color: '#64748B' }}>
                      ID: {detail.session.sessionId} • Started: {formatTs(detail.session.startedAt)}
                    </p>
                  </div>
                  <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                    {['session', 'events', 'snapshots', 'analytics', 'evolution'].map((type) => (
                      <button
                        key={type}
                        type="button"
                        className="ide-btn"
                        onClick={() => adminCodingAnalyticsService.downloadExport(selectedSessionId, type)}
                      >
                        Export {type.toUpperCase()}
                      </button>
                    ))}
                  </div>
                </div>

                {/* Measured vs Derived Metrics */}
                <div className="ca-grid-kpi" style={{ marginBottom: 18 }}>
                  <div className="ca-kpi">
                    <span>Active Editing (Measured)</span>
                    <strong>{formatDuration(detail.analytics.activeEditingMs)}</strong>
                  </div>
                  <div className="ca-kpi">
                    <span>Inactivity Gaps (Derived &gt;60s)</span>
                    <strong>{formatDuration(detail.analytics.inactivityMs)}</strong>
                  </div>
                  <div className="ca-kpi">
                    <span>Avg Error-to-Fix (Derived)</span>
                    <strong>{formatDuration(detail.analytics.avgErrorToFixMs)}</strong>
                  </div>
                  <div className="ca-kpi">
                    <span>Corrections / Revisions (Derived)</span>
                    <strong>
                      {detail.analytics.successfulCorrections} / {detail.analytics.majorRevisions}
                    </strong>
                  </div>
                </div>

                {/* Code Evolution & Diff Viewer */}
                <div style={{ marginBottom: 22 }}>
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 10 }}>
                    <h3 style={{ margin: 0, fontSize: '1rem' }}>
                      Code Evolution Viewer ({detail.snapshots.length} snapshots)
                    </h3>
                    {detail.snapshots.length > 0 && (
                      <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
                        <select
                          value={diffFile}
                          onChange={(e) => setDiffFile(e.target.value)}
                          style={{ padding: '5px 8px', borderRadius: 6, border: '1px solid #CBD5E1' }}
                        >
                          {(afterSnap?.files || []).map((f) => (
                            <option key={f.path} value={f.path}>
                              {f.path}
                            </option>
                          ))}
                        </select>
                        <button
                          type="button"
                          className="ide-btn"
                          disabled={snapIndex <= 0}
                          onClick={() => setSnapIndex((i) => Math.max(0, i - 1))}
                        >
                          Prev
                        </button>
                        <button
                          type="button"
                          className="ide-btn"
                          onClick={() => {
                            if (!playing && snapIndex >= detail.snapshots.length - 1) setSnapIndex(0);
                            setPlaying((p) => !p);
                          }}
                        >
                          {playing ? 'Pause' : 'Play'}
                        </button>
                        <button
                          type="button"
                          className="ide-btn"
                          disabled={snapIndex >= detail.snapshots.length - 1}
                          onClick={() => setSnapIndex((i) => Math.min(detail.snapshots.length - 1, i + 1))}
                        >
                          Next
                        </button>
                        <span style={{ fontSize: '0.8rem', color: '#475569' }}>
                          #{snapIndex + 1} / {detail.snapshots.length} ({detail.snapshots[snapIndex]?.snapshotType})
                        </span>
                      </div>
                    )}
                  </div>

                  {afterSnap ? (
                    <div className="ca-diff-view">
                      <div className="ca-code-box">
                        <header>
                          {beforeSnap
                            ? `Before — Snapshot #${beforeSnap.snapshotSeq} (${formatTimeOnly(beforeSnap.timestamp)})`
                            : 'Initial State (Empty)'}
                        </header>
                        <pre>
                          {diffData.beforeLines.map((row, idx) => (
                            <span key={idx} className={row.removed ? 'ca-diff-rem' : ''}>
                              {row.line}
                              {'\n'}
                            </span>
                          ))}
                        </pre>
                      </div>
                      <div className="ca-code-box">
                        <header>
                          After — Snapshot #{afterSnap.snapshotSeq} ({formatTimeOnly(afterSnap.timestamp)})
                        </header>
                        <pre>
                          {diffData.afterLines.map((row, idx) => (
                            <span key={idx} className={row.added ? 'ca-diff-add' : ''}>
                              {row.line}
                              {'\n'}
                            </span>
                          ))}
                        </pre>
                      </div>
                    </div>
                  ) : (
                    <p style={{ color: '#64748B', fontSize: '0.86rem' }}>No snapshots captured for this session yet.</p>
                  )}
                </div>

                {/* Coding Journey Timeline */}
                <div>
                  <h3 style={{ margin: '0 0 10px', fontSize: '1rem' }}>
                    Coding Journey Timeline ({detail.events.length} events)
                  </h3>
                  <div style={{ maxHeight: 280, overflowY: 'auto', border: '1px solid #E2E8F0', borderRadius: 10, padding: 10, background: '#F8FAFC' }}>
                    {detail.events.length === 0 ? (
                      <p style={{ margin: 0, color: '#64748B', fontSize: '0.84rem' }}>No events recorded.</p>
                    ) : (
                      detail.events.map((ev) => (
                        <div
                          key={ev.eventId}
                          style={{ fontFamily: 'ui-monospace, monospace', fontSize: '0.78rem', padding: '4px 0', borderBottom: '1px solid #E2E8F0' }}
                        >
                          <span style={{ color: '#64748B' }}>{formatTimeOnly(ev.timestamp)}</span>
                          {' — '}
                          <strong style={{ color: ev.type.includes('FAILURE') || ev.type.includes('ERROR') ? '#DC2626' : 'var(--color-primary-hover)' }}>
                            {ev.type}
                          </strong>
                          {ev.filePath ? ` (${ev.filePath})` : ''}
                          {ev.metadata ? ` ${JSON.stringify(ev.metadata)}` : ''}
                        </div>
                      ))
                    )}
                  </div>
                </div>
              </>
            ) : null}
          </section>
        )}
      </main>
    </div>
  );
}
