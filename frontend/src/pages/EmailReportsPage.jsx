import React, { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import { Link } from 'react-router-dom';
import { studentDisplayName } from '../utils/studentDataHelper';
import Navbar from '../components/Navbar';
import Pagination from '../components/admin/Pagination';
import AutomaticEmailQueue from '../components/AutomaticEmailQueue';
import { emailService } from '../services/emailService';
import { authService } from '../services/authService';
import '../styles/portal.css';

const HISTORY_PAGE_SIZE = 20;
const WEEKS = Array.from({ length: 12 }, (_, i) => `Week ${i + 1}`);

/** The real class of a student, for example "ECE-02". */
const sectionLabel = ({ branch, section }) => {
  if (!section) return '';
  const value = String(section);
  return value.includes('-') || !branch ? value : `${branch}-${value.padStart(2, '0')}`;
};

/** A student can have one report per subject in the same week. */
const recipientKey = (r) => `${r.studentId}:${r.courseId ?? ''}`;

export default function EmailReportsPage() {
  const currentUser = authService.getAuthUser();

  // Primary tabs: 'send' | 'zip' | 'history'
  const [activeTab, setActiveTab] = useState('send');

  // Gmail / SMTP connection state
  const [smtpStatus, setSmtpStatus] = useState(null);
  const [connectingOAuth, setConnectingOAuth] = useState(false);

  // Settings modal (keeps main UI minimal)
  const [showSettingsModal, setShowSettingsModal] = useState(false);
  const [automationConfig, setAutomationConfig] = useState(null);
  const [savingAutomation, setSavingAutomation] = useState(false);
  const [testEmailRecipient, setTestEmailRecipient] = useState(currentUser?.email || '');
  const [testStudentId, setTestStudentId] = useState('');
  const [testSending, setTestSending] = useState(false);
  const [testResult, setTestResult] = useState(null);

  // Send Reports tab state
  const [selectedWeek, setSelectedWeek] = useState('Week 1');
  const [selectedSection, setSelectedSection] = useState('ALL');
  const [searchTerm, setSearchTerm] = useState('');
  const [readyOnly, setReadyOnly] = useState(false);
  const [facultyMessage, setFacultyMessage] = useState('');
  const [loadingRecipients, setLoadingRecipients] = useState(false);
  const [recipients, setRecipients] = useState([]);
  const [selectedStudentIds, setSelectedStudentIds] = useState(new Set());

  // Send flow modals
  const [isConfirmOpen, setIsConfirmOpen] = useState(false);
  const [isSending, setIsSending] = useState(false);
  const [sendProgress, setSendProgress] = useState({ current: 0, total: 0, currentStudent: '' });
  const [sendSummary, setSendSummary] = useState(null);

  // ZIP Upload tab state
  const [zipFile, setZipFile] = useState(null);
  const [zipWeek, setZipWeek] = useState('Week 1');
  const [zipMessage, setZipMessage] = useState('');
  const [analyzingZip, setAnalyzingZip] = useState(false);
  const [zipParsedData, setZipParsedData] = useState(null);
  const [selectedZipStudentIds, setSelectedZipStudentIds] = useState(new Set());
  const [previewZipReport, setPreviewZipReport] = useState(null);
  const [isZipConfirmOpen, setIsZipConfirmOpen] = useState(false);
  const [isZipSending, setIsZipSending] = useState(false);
  const [zipSendResult, setZipSendResult] = useState(null);
  const zipFileInputRef = useRef(null);

  // History tab state (unified All / Failed view)
  const [historyFilterMode, setHistoryFilterMode] = useState('all'); // 'all' | 'failed'
  const [historyFilterTerm, setHistoryFilterTerm] = useState('');
  const [historyItems, setHistoryItems] = useState([]);
  const [historyPage, setHistoryPage] = useState(1);
  const [historyTotal, setHistoryTotal] = useState(0);
  const [historyRevision, setHistoryRevision] = useState(0);
  const [loadingHistory, setLoadingHistory] = useState(false);
  const [retryingId, setRetryingId] = useState(null);
  const [viewHistoryItem, setViewHistoryItem] = useState(null);

  // Toast notification
  const [toast, setToast] = useState(null);
  const showToast = (type, message) => {
    setToast({ type, message });
    setTimeout(() => setToast(null), 5000);
  };

  // Load SMTP status
  const loadStatus = useCallback(async () => {
    try {
      const res = await emailService.getStatus();
      setSmtpStatus(res);
    } catch {
      setSmtpStatus({ configured: false, provider: 'GMAIL_SMTP' });
    }
  }, []);

  useEffect(() => {
    loadStatus();
  }, [loadStatus]);

  // Load automation config when settings modal opens
  useEffect(() => {
    if (showSettingsModal) {
      emailService.getAutomationConfig().then(setAutomationConfig)
        .catch((err) => showToast('error', err.message || 'The email settings could not be loaded.'));
    }
  }, [showSettingsModal]);

  // Load candidate recipients for selected week
  const recipientLoadRef = useRef(0);
  const loadRecipients = useCallback(async () => {
    const load = ++recipientLoadRef.current;
    setLoadingRecipients(true);
    // Nobody of another week may stay selected while the new list loads, or when it fails.
    setRecipients([]);
    setSelectedStudentIds(new Set());
    try {
      const res = await emailService.previewBatch({
        week: selectedWeek,
        year: 'ALL',
        branch: 'ALL',
        section: 'ALL',
        provider: 'all',
        reportFormat: 'html',
      });
      if (load === recipientLoadRef.current) setRecipients(res?.recipients || []);
    } catch (err) {
      if (load === recipientLoadRef.current) showToast('error', `Could not load recipients: ${err.message}`);
    } finally {
      if (load === recipientLoadRef.current) setLoadingRecipients(false);
    }
  }, [selectedWeek]);

  useEffect(() => {
    if (activeTab === 'send') {
      loadRecipients();
    }
  }, [activeTab, loadRecipients]);

  // Dynamic sections derived strictly from returned recipients
  const availableSections = useMemo(() => {
    const secs = new Set();
    recipients.forEach((r) => {
      if (r.section) secs.add(sectionLabel(r));
    });
    return [...secs].sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));
  }, [recipients]);

  const filteredRecipients = useMemo(() => {
    const term = searchTerm.trim().toLowerCase();
    return recipients.filter((r) => {
      if (selectedSection !== 'ALL' && sectionLabel(r) !== selectedSection) return false;
      if (readyOnly && !(r.eligible)) return false;
      if (term) {
        const hit =
          r.studentId.toLowerCase().includes(term) ||
          (r.name && r.name.toLowerCase().includes(term)) ||
          (r.email && r.email.toLowerCase().includes(term));
        if (!hit) return false;
      }
      return true;
    });
  }, [recipients, selectedSection, readyOnly, searchTerm]);

  const handleToggleSelectAll = (e) => {
    const next = new Set(selectedStudentIds);
    if (e.target.checked) {
      filteredRecipients.forEach((r) => {
        if (r.eligible) next.add(recipientKey(r));
      });
    } else {
      filteredRecipients.forEach((r) => next.delete(recipientKey(r)));
    }
    setSelectedStudentIds(next);
  };

  const handleToggleStudent = (key) => {
    const next = new Set(selectedStudentIds);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    setSelectedStudentIds(next);
  };

  // Send reports flow
  const selectedCount = selectedStudentIds.size;
  const isConnected = Boolean(smtpStatus?.configured);

  const handleInitiateSend = () => {
    if (selectedCount === 0) {
      showToast('error', 'Select at least one student to send reports.');
      return;
    }
    if (!isConnected) {
      showToast('error', 'Gmail is not connected. Open Settings to connect Gmail.');
      return;
    }
    setIsConfirmOpen(true);
  };

  const handleExecuteSend = async () => {
    setIsConfirmOpen(false);
    const targets = recipients.filter((r) => selectedStudentIds.has(recipientKey(r)));
    const repeated = targets.filter((r) => r.alreadySent).length;
    if (repeated > 0 && !window.confirm(`${repeated} of these reports were already sent. Send them again?`)) return;
    setIsSending(true);
    setSendSummary(null);

    setSendProgress({ current: 0, total: targets.length, currentStudent: '' });

    let successCount = 0;
    let failedCount = 0;
    const failedItems = [];

    for (let i = 0; i < targets.length; i++) {
      const student = targets[i];
      setSendProgress({
        current: i + 1,
        total: targets.length,
        currentStudent: `${student.studentId} (${student.email})`,
      });

      try {
        await emailService.sendStudentReport({
          studentId: student.studentId,
          week: selectedWeek,
          semester: student.semester,
          sessionYear: student.sessionYear,
          courseId: student.courseId,
          recipientEmail: student.email,
          reportFormat: 'html',
          customMessage: facultyMessage.trim() || undefined,
          forceResend: student.alreadySent,
        });
        successCount++;
      } catch (err) {
        failedCount++;
        failedItems.push({
          studentId: student.studentId,
          email: student.email,
          error: err.message,
        });
      }
      await new Promise((r) => setTimeout(r, 200));
    }

    setIsSending(false);
    setSendSummary({ successCount, failedCount, failedItems });
    loadRecipients();
    setHistoryRevision((rev) => rev + 1);
  };

  // ZIP Upload handlers
  const handleZipFileChange = async (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setZipFile(file);
    setAnalyzingZip(true);
    setZipSendResult(null);

    try {
      const formData = new FormData();
      formData.append('file', file);
      const result = await emailService.parseZipReports(formData);
      if (result.success && result.reports?.length > 0) {
        setZipParsedData(result);
        setSelectedZipStudentIds(new Set());
        showToast('success', `Detected ${result.reports.length} student reports in ZIP.`);
      } else {
        setZipParsedData(null);
        showToast('error', result.message || result.errorMessage || 'No HTML reports found in ZIP.');
      }
    } catch (err) {
      showToast('error', err.message || 'Failed to read ZIP archive.');
      setZipParsedData(null);
    } finally {
      setAnalyzingZip(false);
    }
  };

  const handleToggleZipSelectAll = () => {
    if (!zipParsedData?.reports) return;
    if (selectedZipStudentIds.size === zipParsedData.reports.length) {
      setSelectedZipStudentIds(new Set());
    } else {
      setSelectedZipStudentIds(new Set(zipParsedData.reports.map((r) => r.studentId)));
    }
  };

  const handleToggleZipStudent = (sId) => {
    const next = new Set(selectedZipStudentIds);
    if (next.has(sId)) next.delete(sId);
    else next.add(sId);
    setSelectedZipStudentIds(next);
  };

  const handleExecuteZipSend = async () => {
    if (!zipFile) return;
    setIsZipConfirmOpen(false);
    setIsZipSending(true);
    setZipSendResult(null);

    try {
      const formData = new FormData();
      formData.append('file', zipFile);
      formData.append('week', zipWeek);
      if (zipMessage.trim()) formData.append('facultyMessage', zipMessage.trim());
      Array.from(selectedZipStudentIds).forEach((id) => formData.append('selectedStudentIds', id));

      const response = await emailService.sendZipReports(formData);
      setZipSendResult(response);
      showToast('success', response.message || 'ZIP reports sent.');
      setHistoryRevision((rev) => rev + 1);
    } catch (err) {
      showToast('error', err.message || 'Failed to send ZIP reports.');
    } finally {
      setIsZipSending(false);
    }
  };

  // History loader
  useEffect(() => {
    if (activeTab !== 'history') return;
    const failedOnly = historyFilterMode === 'failed';
    const query = historyFilterTerm.trim().toLowerCase();
    const page = historyPage - 1;
    const controller = new AbortController();
    setLoadingHistory(true);

    const timer = setTimeout(async () => {
      try {
        const data = await emailService.getHistory({
          page,
          size: HISTORY_PAGE_SIZE,
          failedOnly,
          query,
          signal: controller.signal,
        });
        if (controller.signal.aborted) return;

        const legacyItems = Array.isArray(data)
          ? data.filter(
              (item) =>
                (!failedOnly || item.status === 'FAILED') &&
                (!query ||
                  [item.studentId, item.email, item.studentName].some((v) =>
                    v?.toLowerCase().includes(query)
                  ))
            )
          : null;

        const total = legacyItems ? legacyItems.length : data.totalItems;
        const lastPage = Math.max(1, Math.ceil(total / HISTORY_PAGE_SIZE));
        if (historyPage > lastPage) {
          setHistoryPage(lastPage);
          return;
        }
        setHistoryTotal(total);
        setHistoryItems(
          legacyItems
            ? legacyItems.slice(page * HISTORY_PAGE_SIZE, (page + 1) * HISTORY_PAGE_SIZE)
            : data.items
        );
      } catch (err) {
        if (!controller.signal.aborted) {
          showToast('error', `Could not load history: ${err.message}`);
        }
      } finally {
        if (!controller.signal.aborted) setLoadingHistory(false);
      }
    }, query ? 250 : 0);

    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [activeTab, historyFilterMode, historyFilterTerm, historyPage, historyRevision]);

  const handleRetryRecipient = async (recipientId) => {
    try {
      setRetryingId(recipientId);
      const res = await emailService.retryEmail(recipientId);
      showToast('success', `Retry status: ${res.status}`);
      setHistoryRevision((rev) => rev + 1);
    } catch (err) {
      showToast('error', `Retry failed: ${err.message}`);
    } finally {
      setRetryingId(null);
    }
  };

  // Settings actions
  const handleToggleAutomation = async () => {
    if (!automationConfig) return;
    try {
      setSavingAutomation(true);
      const updated = await emailService.saveAutomationConfig({
        ...automationConfig,
        enabled: !automationConfig.enabled,
      });
      setAutomationConfig(updated);
      showToast('success', `Auto-send ${updated.enabled ? 'enabled' : 'paused'}.`);
    } catch (err) {
      showToast('error', `Failed to update setting: ${err.message}`);
    } finally {
      setSavingAutomation(false);
    }
  };

  const handleConnectGmailOAuth = async () => {
    try {
      setConnectingOAuth(true);
      const redirectUri = `${window.location.origin}/oauth/gmail-callback`;
      const res = await emailService.getOAuthConnectUrl(redirectUri);
      if (res?.url) window.location.href = res.url;
    } catch (err) {
      showToast('error', err.message || 'Failed to start Gmail connection.');
      setConnectingOAuth(false);
    }
  };

  const handleSendTestEmail = async (e) => {
    e.preventDefault();
    if (!testEmailRecipient.trim()) return;
    try {
      setTestSending(true);
      setTestResult(null);
      const res = await emailService.sendTestReport({
        studentId: testStudentId.trim(),
        week: selectedWeek,
        testRecipientEmail: testEmailRecipient.trim(),
        reportFormat: 'html',
        customMessage: 'Test evaluation report from RGUKT Lab Portal.',
        provider: 'all',
      });
      setTestResult({ success: true, message: res.message });
      showToast('success', `Test email sent to ${testEmailRecipient.trim()}`);
    } catch (err) {
      setTestResult({ success: false, error: err.message });
      showToast('error', `Test email failed: ${err.message}`);
    } finally {
      setTestSending(false);
    }
  };

  return (
    <div className="portal-page-container">
      <Navbar />

      <main className="email-reports-main" style={{ maxWidth: '1040px' }} role="main">
        {toast && (
          <div className={`portal-toast toast-${toast.type}`} role="alert">
            <span>{toast.type === 'success' ? '✓' : toast.type === 'error' ? '✕' : 'ℹ'}</span>
            <span>{toast.message}</span>
            <button type="button" onClick={() => setToast(null)} className="toast-close-btn">
              ✕
            </button>
          </div>
        )}

        {/* Compact Minimal Header */}
        <header className="email-page-header" style={{ marginBottom: '1.25rem', paddingBottom: '1rem' }}>
          <div className="header-text-block">
            <Link to="/email-reports" className="email-back-link">← Send reports</Link>
            <h1 className="email-page-title">Semester 1 reports and ZIP files</h1>
          </div>

          <div className="header-status-indicator">
            <div className={`smtp-status-pill ${isConnected ? 'connected' : 'disconnected'}`}>
              <span className="smtp-status-dot" />
              <span className="smtp-status-text">
                {isConnected ? 'Gmail Connected' : 'Gmail Not Connected'}
              </span>
              {isConnected && smtpStatus?.sender && (
                <span className="smtp-sender-tag">{smtpStatus.sender}</span>
              )}
            </div>

            <button
              type="button"
              className="btn-secondary"
              style={{ height: '34px', padding: '0 0.85rem', fontSize: '0.82rem' }}
              onClick={() => setShowSettingsModal(true)}
            >
              Settings
            </button>
          </div>
        </header>

        {/* 3 Clean Tabs */}
        <div className="email-nav-tabs" role="tablist" style={{ marginBottom: '1.25rem' }}>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'send'}
            className={`email-nav-tab ${activeTab === 'send' ? 'active' : ''}`}
            onClick={() => setActiveTab('send')}
          >
            Send Reports
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'zip'}
            className={`email-nav-tab ${activeTab === 'zip' ? 'active' : ''}`}
            onClick={() => setActiveTab('zip')}
          >
            Upload ZIP
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'history'}
            className={`email-nav-tab ${activeTab === 'history' ? 'active' : ''}`}
            onClick={() => {
              setActiveTab('history');
              setHistoryPage(1);
            }}
          >
            History
          </button>
        </div>

        {/* ================================================================== */}
        {/* Tab 1: Send Reports (Minimal Single-Card Workflow)                 */}
        {/* ================================================================== */}
        {activeTab === 'send' && (
          <section className="academic-card" style={{ padding: '1.25rem 1.5rem' }}>
            {/* Minimal Filter Bar */}
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                flexWrap: 'wrap',
                gap: '0.75rem',
                marginBottom: '1rem',
              }}
            >
              <div className="recipient-filters" style={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: '0.65rem', flex: 1 }}>
                <select
                  aria-label="Week"
                  className="filter-select"
                  style={{ width: 'auto', minWidth: '120px' }}
                  value={selectedWeek}
                  onChange={(e) => {
                    setSelectedWeek(e.target.value);
                    setSelectedSection('ALL');
                  }}
                >
                  {WEEKS.map((w) => (
                    <option key={w} value={w}>
                      {w}
                    </option>
                  ))}
                </select>

                {availableSections.length > 1 && (
                  <select
                    aria-label="Section"
                    className="filter-select"
                    style={{ width: 'auto', minWidth: '130px' }}
                    value={selectedSection}
                    onChange={(e) => setSelectedSection(e.target.value)}
                  >
                    <option value="ALL">All Sections</option>
                    {availableSections.map((s) => (
                      <option key={s} value={s}>
                        {s}
                      </option>
                    ))}
                  </select>
                )}

                <input
                  type="text"
                  aria-label="Search student ID, name or email"
                  placeholder="Student ID, name or email"
                  value={searchTerm}
                  onChange={(e) => setSearchTerm(e.target.value)}
                  className="student-search-input"
                  style={{
                    flex: '1 1 220px',
                    maxWidth: '320px',
                    padding: '0.5rem 0.75rem',
                    borderRadius: '8px',
                    border: '1px solid #cbd5e1',
                    fontSize: '0.86rem',
                  }}
                />
              </div>

              <div style={{ display: 'flex', alignItems: 'center', gap: '0.85rem' }}>
                <label style={{ display: 'inline-flex', alignItems: 'center', gap: '0.4rem', fontSize: '0.82rem', color: '#475569', cursor: 'pointer' }}>
                  <input
                    type="checkbox"
                    checked={readyOnly}
                    onChange={(e) => setReadyOnly(e.target.checked)}
                  />
                  <span>Ready only</span>
                </label>

                <span className="selection-count-badge">
                  {selectedCount} Selected
                </span>
              </div>
            </div>

            {/* Clean Recipients Table */}
            <div className="recipient-table-container" style={{ maxHeight: '420px', border: '1px solid #e2e8f0', borderRadius: '8px' }}>
              {loadingRecipients ? (
                <div className="recipient-loading-state">
                  <div className="loading-spinner" />
                  <span>Loading students...</span>
                </div>
              ) : filteredRecipients.length === 0 ? (
                <div className="recipient-empty-state">
                  <p>No students found for {selectedWeek}.</p>
                </div>
              ) : (
                <table className="recipient-compact-table">
                  <thead>
                    <tr>
                      <th style={{ width: '40px' }}>
                        <input
                          type="checkbox"
                          aria-label="Select all eligible students"
                          checked={
                            filteredRecipients.some((r) => r.eligible) &&
                            filteredRecipients
                              .filter((r) => r.eligible)
                              .every((r) => selectedStudentIds.has(recipientKey(r)))
                          }
                          onChange={handleToggleSelectAll}
                        />
                      </th>
                      <th>Student</th>
                      <th>Email</th>
                      <th>Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    {filteredRecipients.map((r) => {
                      const isSelected = selectedStudentIds.has(recipientKey(r));
                      const isEligible = r.eligible;
                      return (
                        <tr
                          key={recipientKey(r)}
                          className={`recipient-row ${isSelected ? 'row-selected' : ''}`}
                          onClick={() => isEligible && handleToggleStudent(recipientKey(r))}
                        >
                          <td>
                            <input
                              type="checkbox"
                              checked={isSelected}
                              disabled={!isEligible}
                              onChange={() => handleToggleStudent(recipientKey(r))}
                              onClick={(e) => e.stopPropagation()}
                            />
                          </td>
                          <td>
                            <div className="student-id-cell">
                              <strong>{r.studentId}</strong>
                              {r.name && r.name !== r.studentId && (
                                <span className="student-name-sub">{studentDisplayName(r.name, r.studentId)}</span>
                              )}
                              {r.subject && <span className="student-name-sub">{r.subject}</span>}
                            </div>
                          </td>
                          <td>
                            <span className="email-address-text">{r.email || '—'}</span>
                          </td>
                          <td>
                            {r.status === 'Ready' && <span className="status-tag tag-ready">Ready</span>}
                            {r.status === 'Already Sent' && <span className="status-tag tag-sent">Sent</span>}
                            {r.status === 'Missing Report' && <span className="status-tag tag-disabled">No Report</span>}
                            {r.status === 'Conflicting Marks' && (
                              <span className="status-tag tag-disabled" title="This week has marks in an evaluation report and in a lab submission. Compare them on the marks page first.">
                                Conflicting Marks
                              </span>
                            )}
                            {r.status === 'Missing Email' && <span className="status-tag tag-disabled">No Email</span>}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              )}
            </div>

            {/* Clean Optional Note & Primary Send Button */}
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                flexWrap: 'wrap',
                gap: '0.75rem',
                marginTop: '1rem',
                paddingTop: '1rem',
                borderTop: '1px solid #f1f5f9',
              }}
            >
              <input
                type="text"
                value={facultyMessage}
                onChange={(e) => setFacultyMessage(e.target.value)}
                placeholder="Optional note to include in the email..."
                className="form-input"
                style={{ flex: '1 1 280px' }}
              />

              <button
                type="button"
                className="btn-send-reports"
                disabled={selectedCount === 0 || !isConnected || isSending}
                onClick={handleInitiateSend}
              >
                Send Reports ({selectedCount})
              </button>
            </div>
          </section>
        )}

        {/* ================================================================== */}
        {/* Tab 2: Upload ZIP (Minimal Flow)                                   */}
        {/* ================================================================== */}
        {activeTab === 'zip' && (
          <section className="academic-card" style={{ padding: '1.25rem 1.5rem' }}>
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                flexWrap: 'wrap',
                gap: '0.75rem',
                marginBottom: '1rem',
              }}
            >
              <button
                type="button"
                className="btn-secondary"
                onClick={() => zipFileInputRef.current?.click()}
                disabled={analyzingZip}
              >
                {zipFile ? `Selected: ${zipFile.name}` : 'Choose .zip Archive'}
              </button>
              <input
                ref={zipFileInputRef}
                type="file"
                accept=".zip"
                onChange={handleZipFileChange}
                style={{ display: 'none' }}
              />

              <select
                aria-label="ZIP Week"
                className="filter-select"
                style={{ width: 'auto', minWidth: '120px' }}
                value={zipWeek}
                onChange={(e) => setZipWeek(e.target.value)}
              >
                {WEEKS.map((w) => (
                  <option key={w} value={w}>
                    {w}
                  </option>
                ))}
              </select>

              <input
                type="text"
                value={zipMessage}
                onChange={(e) => setZipMessage(e.target.value)}
                placeholder="Optional note for students..."
                className="form-input"
                style={{ flex: '1 1 240px' }}
              />

              {zipParsedData?.reports?.length > 0 && (
                <button
                  type="button"
                  className="btn-send-reports"
                  disabled={isZipSending || selectedZipStudentIds.size === 0}
                  onClick={() => setIsZipConfirmOpen(true)}
                >
                  Send ({selectedZipStudentIds.size})
                </button>
              )}
            </div>

            {analyzingZip ? (
              <div className="recipient-loading-state">
                <div className="loading-spinner" />
                <span>Analyzing ZIP archive...</span>
              </div>
            ) : !zipParsedData?.reports?.length ? (
              <div
                onClick={() => zipFileInputRef.current?.click()}
                style={{
                  border: '2px dashed #cbd5e1',
                  borderRadius: '10px',
                  padding: '2.75rem 1rem',
                  textAlign: 'center',
                  background: '#f8fafc',
                  cursor: 'pointer',
                }}
              >
                <div style={{ fontWeight: 600, color: '#1e293b', marginBottom: '0.25rem' }}>
                  Click to upload a `.zip` file of HTML lab reports
                </div>
                <div style={{ fontSize: '0.84rem', color: '#64748b' }}>
                  Student IDs and institutional emails will be matched automatically.
                </div>
              </div>
            ) : (
              <div className="email-table-container">
                <table className="email-table">
                  <thead>
                    <tr>
                      <th style={{ width: '40px' }}>
                        <input
                          type="checkbox"
                          checked={selectedZipStudentIds.size === zipParsedData.reports.length}
                          onChange={handleToggleZipSelectAll}
                        />
                      </th>
                      <th>Student ID</th>
                      <th>Email</th>
                      <th>Report File</th>
                      <th style={{ textAlign: 'right' }}>Preview</th>
                    </tr>
                  </thead>
                  <tbody>
                    {zipParsedData.reports.map((report) => {
                      const isSelected = selectedZipStudentIds.has(report.studentId);
                      return (
                        <tr key={report.studentId} className={isSelected ? 'selected-row' : ''}>
                          <td>
                            <input
                              type="checkbox"
                              checked={isSelected}
                              onChange={() => handleToggleZipStudent(report.studentId)}
                            />
                          </td>
                          <td>
                            <strong>{report.studentId}</strong>
                          </td>
                          <td>{report.email}</td>
                          <td>{report.htmlFileName}</td>
                          <td style={{ textAlign: 'right' }}>
                            <button
                              type="button"
                              className="btn-table-action view"
                              onClick={() => setPreviewZipReport(report)}
                            >
                              Preview
                            </button>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}

            {zipSendResult && (
              <div
                style={{
                  marginTop: '1rem',
                  padding: '0.85rem 1rem',
                  borderRadius: '8px',
                  background: zipSendResult.success ? '#f0fdf4' : '#fef2f2',
                  border: `1px solid ${zipSendResult.success ? '#bbf7d0' : '#fecaca'}`,
                  color: zipSendResult.success ? '#166534' : '#991b1b',
                  fontSize: '0.86rem',
                  fontWeight: 600,
                }}
              >
                {zipSendResult.message} (Sent: {zipSendResult.successfulCount} · Failed: {zipSendResult.failedCount})
              </div>
            )}
          </section>
        )}

        {/* ================================================================== */}
        {/* Tab 3: Unified Delivery History                                    */}
        {/* ================================================================== */}
        {activeTab === 'history' && (
          <section className="academic-card" style={{ padding: '1.25rem 1.5rem' }}>
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                flexWrap: 'wrap',
                gap: '0.75rem',
                marginBottom: '1rem',
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                <button
                  type="button"
                  className={`email-nav-tab ${historyFilterMode === 'all' ? 'active' : ''}`}
                  style={{ padding: '0.4rem 0.85rem', fontSize: '0.82rem' }}
                  onClick={() => {
                    setHistoryFilterMode('all');
                    setHistoryPage(1);
                  }}
                >
                  All
                </button>
                <button
                  type="button"
                  className={`email-nav-tab ${historyFilterMode === 'failed' ? 'active' : ''}`}
                  style={{ padding: '0.4rem 0.85rem', fontSize: '0.82rem' }}
                  onClick={() => {
                    setHistoryFilterMode('failed');
                    setHistoryPage(1);
                  }}
                >
                  Failed Only
                </button>
              </div>

              <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem', flex: '1 1 240px', justifyContent: 'flex-end' }}>
                <input
                  type="text"
                  placeholder="Search by Student ID or Email..."
                  value={historyFilterTerm}
                  onChange={(e) => {
                    setHistoryFilterTerm(e.target.value);
                    setHistoryPage(1);
                  }}
                  className="history-search-input"
                />
                <button
                  type="button"
                  onClick={() => setHistoryRevision((r) => r + 1)}
                  className="btn-refresh"
                >
                  Refresh
                </button>
              </div>
            </div>

            {loadingHistory ? (
              <div className="history-loading">
                <div className="loading-spinner" />
                <span>Loading history...</span>
              </div>
            ) : historyItems.length === 0 ? (
              <div className="history-empty">
                <p>No {historyFilterMode === 'failed' ? 'failed ' : ''}email records found.</p>
              </div>
            ) : (
              <>
                <div className="email-table-container">
                  <table className="history-table">
                    <thead>
                      <tr>
                        <th>Student</th>
                        <th>Email</th>
                        <th>Sent At</th>
                        <th>Status</th>
                        <th style={{ textAlign: 'right' }}>Actions</th>
                      </tr>
                    </thead>
                    <tbody>
                      {historyItems.map((item) => (
                        <tr key={item.id}>
                          <td>
                            <strong>{item.studentId}</strong>
                            {item.studentName && item.studentName !== item.studentId && (
                              <div className="history-student-sub">{studentDisplayName(item.studentName, item.studentId)}</div>
                            )}
                          </td>
                          <td>
                            <span className="mono-text small">{item.email}</span>
                          </td>
                          <td>
                            {item.sentAt
                              ? new Date(item.sentAt).toLocaleString([], {
                                  dateStyle: 'short',
                                  timeStyle: 'short',
                                })
                              : '—'}
                          </td>
                          <td>
                            <span className={`status-badge badge-${item.status?.toLowerCase()}`}>
                              {item.status}
                            </span>
                          </td>
                          <td style={{ textAlign: 'right' }}>
                            <div className="history-row-actions" style={{ justifyContent: 'flex-end' }}>
                              <button
                                type="button"
                                className="btn-table-action view"
                                onClick={() => setViewHistoryItem(item)}
                              >
                                Details
                              </button>
                              {item.status === 'FAILED' && (
                                <button
                                  type="button"
                                  className="btn-table-action retry"
                                  disabled={retryingId === item.id}
                                  onClick={() => handleRetryRecipient(item.id)}
                                >
                                  {retryingId === item.id ? 'Retrying...' : 'Retry'}
                                </button>
                              )}
                            </div>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>

                <Pagination
                  currentPage={historyPage}
                  totalItems={historyTotal}
                  itemsPerPage={HISTORY_PAGE_SIZE}
                  onPageChange={setHistoryPage}
                />
              </>
            )}
          </section>
        )}

        {/* ================================================================== */}
        {/* Minimal Gmail Settings Modal                                       */}
        {/* ================================================================== */}
        {showSettingsModal && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true" onClick={() => setShowSettingsModal(false)}>
            <div className="confirmation-modal-card" style={{ maxWidth: '480px' }} onClick={(e) => e.stopPropagation()}>
              <div className="modal-header">
                <h3>Email Settings</h3>
                <button type="button" onClick={() => setShowSettingsModal(false)} className="modal-close-btn">
                  ✕
                </button>
              </div>

              <div className="modal-body" style={{ display: 'flex', flexDirection: 'column', gap: '1.15rem' }}>
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '0.75rem', padding: '0.85rem', background: '#f8fafc', borderRadius: '8px', border: '1px solid #e2e8f0' }}>
                  <div>
                    <div style={{ fontWeight: 700, fontSize: '0.88rem', color: '#0f172a' }}>
                      {isConnected ? 'Gmail Connected' : 'Gmail Not Connected'}
                    </div>
                    <div style={{ fontSize: '0.78rem', color: '#64748b' }}>
                      {smtpStatus?.sender || 'Connect your Gmail account to send reports'}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={handleConnectGmailOAuth}
                    disabled={connectingOAuth}
                    className="btn-primary"
                    style={{ padding: '0.45rem 0.9rem', fontSize: '0.8rem' }}
                  >
                    {connectingOAuth ? 'Redirecting...' : isConnected ? 'Reconnect' : 'Connect Gmail'}
                  </button>
                </div>

                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '0.25rem 0' }}>
                  <div>
                    <div style={{ fontWeight: 600, fontSize: '0.86rem', color: '#0f172a' }}>Auto-send on feedback save</div>
                    <div style={{ fontSize: '0.77rem', color: '#64748b' }}>Automatically email students when a teacher finalizes feedback</div>
                  </div>
                  <button
                    type="button"
                    disabled={savingAutomation || !automationConfig}
                    onClick={handleToggleAutomation}
                    className={`toggle-switch-btn ${automationConfig?.enabled ? 'enabled' : 'disabled'}`}
                  >
                    {automationConfig?.enabled ? 'ON' : 'OFF'}
                  </button>
                </div>

                <AutomaticEmailQueue />

                <form onSubmit={handleSendTestEmail} style={{ display: 'flex', flexDirection: 'column', gap: '0.65rem', paddingTop: '0.75rem', borderTop: '1px solid #f1f5f9' }}>
                  <label style={{ fontWeight: 600, fontSize: '0.82rem', color: '#334155' }}>Send Test Email</label>
                  <div style={{ display: 'flex', gap: '0.5rem' }}>
                    <input
                      type="email"
                      required
                      value={testEmailRecipient}
                      onChange={(e) => setTestEmailRecipient(e.target.value)}
                      placeholder="Recipient email..."
                      className="form-input"
                      style={{ flex: 2 }}
                    />
                    <input
                      type="text"
                      value={testStudentId}
                      onChange={(e) => setTestStudentId(e.target.value)}
                      placeholder="Student ID"
                      className="form-input"
                      style={{ flex: 1 }}
                    />
                  </div>
                  <button type="submit" disabled={testSending || !isConnected} className="btn-secondary">
                    {testSending ? 'Sending...' : 'Send Test'}
                  </button>
                  {testResult && (
                    <div className={`test-result-box ${testResult.success ? 'success' : 'failure'}`}>
                      {testResult.success ? '✓ Test email sent!' : `✕ ${testResult.error}`}
                    </div>
                  )}
                </form>
              </div>
            </div>
          </div>
        )}

        {/* Confirm Send Modal */}
        {isConfirmOpen && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true">
            <div className="confirmation-modal-card" style={{ maxWidth: '420px' }}>
              <div className="modal-header">
                <h3>Send {selectedCount} Report{selectedCount === 1 ? '' : 's'}?</h3>
                <button type="button" onClick={() => setIsConfirmOpen(false)} className="modal-close-btn">✕</button>
              </div>
              <div className="modal-body">
                <p style={{ margin: 0, fontSize: '0.9rem', color: '#475569' }}>
                  Each selected student will receive their <strong>{selectedWeek}</strong> evaluation report by email.
                </p>
              </div>
              <div className="modal-footer">
                <button type="button" onClick={() => setIsConfirmOpen(false)} className="btn-secondary">Cancel</button>
                <button type="button" onClick={handleExecuteSend} className="btn-primary">Send Now</button>
              </div>
            </div>
          </div>
        )}

        {/* Send Progress & Summary Modal */}
        {(isSending || sendSummary) && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true">
            <div className="progress-modal-card">
              {isSending ? (
                <>
                  <h3>Sending Reports...</h3>
                  <div className="progress-bar-container">
                    <div
                      className="progress-bar-fill"
                      style={{ width: `${Math.round((sendProgress.current / Math.max(1, sendProgress.total)) * 100)}%` }}
                    />
                  </div>
                  <div className="progress-counter">{sendProgress.current} / {sendProgress.total}</div>
                  <div className="progress-current-student">{sendProgress.currentStudent}</div>
                </>
              ) : (
                <>
                  <h3>Done</h3>
                  <div className="summary-results-box">
                    <div className="summary-stat-row success">
                      <span>Sent:</span>
                      <strong>{sendSummary?.successCount}</strong>
                    </div>
                    {sendSummary?.failedCount > 0 && (
                      <div className="summary-stat-row failed">
                        <span>Failed:</span>
                        <strong>{sendSummary?.failedCount}</strong>
                      </div>
                    )}
                  </div>
                  {sendSummary?.failedItems?.length > 0 && (
                    <div className="failed-items-list">
                      <ul>
                        {sendSummary.failedItems.map((f) => (
                          <li key={f.studentId}>
                            <strong>{f.studentId}</strong>: {f.error}
                          </li>
                        ))}
                      </ul>
                    </div>
                  )}
                  <div className="modal-footer">
                    <button type="button" onClick={() => setSendSummary(null)} className="btn-primary">Close</button>
                  </div>
                </>
              )}
            </div>
          </div>
        )}

        {/* ZIP Confirm & Preview Modals */}
        {isZipConfirmOpen && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true">
            <div className="confirmation-modal-card" style={{ maxWidth: '420px' }}>
              <div className="modal-header">
                <h3>Send {selectedZipStudentIds.size} ZIP Reports?</h3>
                <button type="button" onClick={() => setIsZipConfirmOpen(false)} className="modal-close-btn">✕</button>
              </div>
              <div className="modal-body">
                <p style={{ margin: 0, fontSize: '0.9rem', color: '#475569' }}>
                  Matched students will receive their HTML evaluation report for <strong>{zipWeek}</strong>.
                </p>
              </div>
              <div className="modal-footer">
                <button type="button" onClick={() => setIsZipConfirmOpen(false)} className="btn-secondary">Cancel</button>
                <button type="button" onClick={handleExecuteZipSend} className="btn-primary">Send Now</button>
              </div>
            </div>
          </div>
        )}

        {isZipSending && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true">
            <div className="progress-modal-card">
              <h3>Sending ZIP Reports...</h3>
              <p style={{ margin: '0.5rem 0 0', fontSize: '0.85rem', color: '#64748b' }}>
                Dispatching {selectedZipStudentIds.size} reports. Please wait...
              </p>
            </div>
          </div>
        )}

        {previewZipReport && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true" onClick={() => setPreviewZipReport(null)}>
            <div
              className="confirmation-modal-card"
              onClick={(e) => e.stopPropagation()}
              style={{ maxWidth: '820px', width: '90%', maxHeight: '90vh', display: 'flex', flexDirection: 'column' }}
            >
              <div className="modal-header">
                <h3>Preview: {previewZipReport.studentId}</h3>
                <button type="button" className="modal-close-btn" onClick={() => setPreviewZipReport(null)}>✕</button>
              </div>
              <div style={{ flex: 1, overflowY: 'auto', padding: '1rem', background: '#f8fafc' }}>
                <iframe
                  title="Report Preview"
                  srcDoc={previewZipReport.htmlContent}
                  style={{ width: '100%', minHeight: '500px', border: '1px solid #e2e8f0', borderRadius: '6px', background: '#ffffff' }}
                  sandbox=""
                />
              </div>
            </div>
          </div>
        )}

        {/* History Record Detail Modal */}
        {viewHistoryItem && (
          <div className="portal-modal-backdrop" role="dialog" aria-modal="true" onClick={() => setViewHistoryItem(null)}>
            <div className="history-detail-modal-card" onClick={(e) => e.stopPropagation()}>
              <div className="modal-header">
                <h3>Delivery Details</h3>
                <button type="button" onClick={() => setViewHistoryItem(null)} className="modal-close-btn">✕</button>
              </div>
              <div className="modal-body">
                <div className="confirm-summary-list">
                  <div className="confirm-item">
                    <span className="item-label">Student:</span>
                    <strong>{viewHistoryItem.studentId}</strong>
                  </div>
                  <div className="confirm-item">
                    <span className="item-label">Email:</span>
                    <strong>{viewHistoryItem.email}</strong>
                  </div>
                  <div className="confirm-item">
                    <span className="item-label">Status:</span>
                    <span className={`status-badge badge-${viewHistoryItem.status?.toLowerCase()}`}>{viewHistoryItem.status}</span>
                  </div>
                  <div className="confirm-item">
                    <span className="item-label">Sent At:</span>
                    <span>{viewHistoryItem.sentAt ? new Date(viewHistoryItem.sentAt).toLocaleString() : '—'}</span>
                  </div>
                  {viewHistoryItem.errorMessage && (
                    <div className="confirm-item">
                      <span className="item-label">Error:</span>
                      <span className="failed-error-callout">{viewHistoryItem.errorMessage}</span>
                    </div>
                  )}
                </div>
              </div>
              <div className="modal-footer">
                <button type="button" onClick={() => setViewHistoryItem(null)} className="btn-primary">Close</button>
              </div>
            </div>
          </div>
        )}
      </main>
    </div>
  );
}
