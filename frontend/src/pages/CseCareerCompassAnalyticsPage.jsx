import React, { useState, useEffect, useCallback } from 'react';
import { useNavigate } from 'react-router-dom';
import Navbar from '../components/Navbar';
import AdminStatCard from '../components/admin/AdminStatCard';
import RoleBadge from '../components/admin/RoleBadge';
import Pagination from '../components/admin/Pagination';
import { careerCompassService } from '../services/careerCompassService';
import '../styles/portal.css';

const STATS_PAGE_SIZE = 15;

/**
 * Formats an ISO timestamp string into a readable local date & time with seconds.
 */
function formatTimestamp(isoString) {
  if (!isoString) return 'No clicks recorded yet';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return String(isoString);
  return date.toLocaleString(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

/**
 * Admin-only analytics page showing CSE Career Compass unique user clicks,
 * total clicks, and filterable detailed timestamp logs ("ALL" vs "UNIQUE").
 */
export default function CseCareerCompassAnalyticsPage() {
  const navigate = useNavigate();

  const [filterMode, setFilterMode] = useState('ALL'); // 'ALL' | 'UNIQUE'
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);
  const [analytics, setAnalytics] = useState({
    uniqueUserClicks: 0,
    totalClicks: 0,
    lastClickedAt: null,
    clicks: [],
    uniqueUsers: [],
    totalElements: 0,
  });
  const [statsPage, setStatsPage] = useState(1); // 1-based UI page

  const loadAnalytics = useCallback(async (pageNum = 1, mode = filterMode) => {
    try {
      setLoading(true);
      setError(null);
      const data = await careerCompassService.getDetailedStats(pageNum - 1, STATS_PAGE_SIZE, mode);
      setAnalytics({
        uniqueUserClicks: data.uniqueUserClicks ?? 0,
        totalClicks: data.totalClicks ?? 0,
        lastClickedAt: data.lastClickedAt || null,
        clicks: data.clicks || [],
        uniqueUsers: data.uniqueUsers || [],
        totalElements: data.totalElements ?? 0,
      });
    } catch (err) {
      setError(err.message || 'Failed to load Career Compass analytics.');
    } finally {
      setLoading(false);
    }
  }, [filterMode]);

  useEffect(() => {
    loadAnalytics(statsPage, filterMode);
  }, [statsPage, filterMode, loadAnalytics]);

  const handleSelectFilter = (nextMode) => {
    if (nextMode !== filterMode) {
      setFilterMode(nextMode);
      setStatsPage(1);
    }
  };

  const isUniqueMode = filterMode === 'UNIQUE';
  const rows = isUniqueMode ? analytics.uniqueUsers : analytics.clicks;

  return (
    <div className="portal-layout">
      <Navbar />

      <main className="portal-container">
        <div className="page-intro career-compass-analytics-page-header">
          <div>
            <h2>CSE Career Compass Analytics</h2>
            <p>
              {loading
                ? 'Loading latest click statistics...'
                : `Last click: ${formatTimestamp(analytics.lastClickedAt)}`}
            </p>
          </div>

          <div className="career-compass-admin-actions">
            <button
              type="button"
              className="btn-secondary"
              onClick={() => navigate('/cse-career-compass')}
            >
              ← Back to Career Compass
            </button>
            <button
              type="button"
              className="btn-primary"
              onClick={() => loadAnalytics(statsPage, filterMode)}
              disabled={loading}
            >
              {loading ? 'Refreshing...' : 'Refresh'}
            </button>
          </div>
        </div>

        {error && (
          <div className="alert-message error" style={{ marginBottom: '1.25rem' }}>
            <span>⚠️</span>
            <div>{error}</div>
          </div>
        )}

        <div className="career-compass-metrics-grid" style={{ marginBottom: '1.5rem' }}>
          <AdminStatCard
            icon="👤"
            label="Unique User Clicks"
            value={loading ? '…' : analytics.uniqueUserClicks}
            subtitle="Click to view unique students & click counts"
            accentColor="#2563eb"
            onClick={() => handleSelectFilter('UNIQUE')}
            isActive={isUniqueMode}
            activeBadge="Filtered"
          />
          <AdminStatCard
            icon="🖱️"
            label="Total Clicks"
            value={loading ? '…' : analytics.totalClicks}
            subtitle="Click to view all timestamped click events"
            accentColor="#7c3aed"
            onClick={() => handleSelectFilter('ALL')}
            isActive={!isUniqueMode}
            activeBadge="Filtered"
          />
        </div>

        <section className="portal-card" aria-label="Detailed Click Activity Log">
          <div className="portal-card-header">
            <div>
              <h3 className="portal-card-title">
                {isUniqueMode ? 'Unique Users & Total Clicks' : 'All Click Timestamps'}
              </h3>
              <p className="portal-card-subtitle">
                {isUniqueMode
                  ? 'Per-student click totals with first and latest click timestamps'
                  : 'Chronological timestamped record of every click on CSE Career Compass'}
              </p>
            </div>

            <div className="career-compass-filter-toolbar">
              <div className="career-compass-filter-pills" role="group" aria-label="Analytics view filter">
                <button
                  type="button"
                  className={`career-compass-filter-pill ${!isUniqueMode ? 'active' : ''}`}
                  onClick={() => handleSelectFilter('ALL')}
                >
                  All Clicks ({analytics.totalClicks})
                </button>
                <button
                  type="button"
                  className={`career-compass-filter-pill ${isUniqueMode ? 'active' : ''}`}
                  onClick={() => handleSelectFilter('UNIQUE')}
                >
                  Unique Users ({analytics.uniqueUserClicks})
                </button>
              </div>
            </div>
          </div>

          {loading ? (
            <div className="empty-state">Loading click timestamps...</div>
          ) : rows.length === 0 && !error ? (
            <div className="empty-state">
              <div className="empty-state-icon">📊</div>
              <h3>No clicks recorded yet</h3>
              <p>Detailed timestamps will appear here once users open Career Compass.</p>
            </div>
          ) : rows.length > 0 ? (
            <>
              <div className="portal-table-container">
                <table className="portal-table">
                  <thead>
                    <tr>
                      <th>#</th>
                      <th>User</th>
                      <th>Email</th>
                      <th>Role</th>
                      {isUniqueMode ? (
                        <>
                          <th>Times Clicked</th>
                          <th>First Clicked At</th>
                          <th>Last Clicked At</th>
                        </>
                      ) : (
                        <th>Clicked At</th>
                      )}
                    </tr>
                  </thead>
                  <tbody>
                    {isUniqueMode
                      ? analytics.uniqueUsers.map((entry, idx) => (
                          <tr key={entry.userId}>
                            <td>{(statsPage - 1) * STATS_PAGE_SIZE + idx + 1}</td>
                            <td>
                              <strong>{entry.userName || '—'}</strong>
                            </td>
                            <td>
                              <code>{entry.userEmail}</code>
                            </td>
                            <td>
                              <RoleBadge role={entry.userRole} />
                            </td>
                            <td>
                              <span className="career-compass-click-count-pill">
                                {entry.clickCount} {entry.clickCount === 1 ? 'click' : 'clicks'}
                              </span>
                            </td>
                            <td title={entry.firstClickedAt || ''}>
                              {formatTimestamp(entry.firstClickedAt)}
                            </td>
                            <td title={entry.lastClickedAt || ''}>
                              {formatTimestamp(entry.lastClickedAt)}
                            </td>
                          </tr>
                        ))
                      : analytics.clicks.map((entry, idx) => (
                          <tr key={entry.id}>
                            <td>{(statsPage - 1) * STATS_PAGE_SIZE + idx + 1}</td>
                            <td>
                              <strong>{entry.userName || '—'}</strong>
                            </td>
                            <td>
                              <code>{entry.userEmail}</code>
                            </td>
                            <td>
                              <RoleBadge role={entry.userRole} />
                            </td>
                            <td title={entry.clickedAt || ''}>
                              {formatTimestamp(entry.clickedAt)}
                            </td>
                          </tr>
                        ))}
                  </tbody>
                </table>
              </div>

              <Pagination
                currentPage={statsPage}
                totalItems={analytics.totalElements}
                itemsPerPage={STATS_PAGE_SIZE}
                onPageChange={setStatsPage}
              />
            </>
          ) : null}
        </section>
      </main>
    </div>
  );
}
