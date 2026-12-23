import React, { useState, useEffect, useCallback, useRef } from 'react';
import Navbar from '../components/Navbar';
import ProfileAvatar from '../components/ProfileAvatar';
import AdminStatCard from '../components/admin/AdminStatCard';
import RoleBadge from '../components/admin/RoleBadge';
import StatusBadge from '../components/admin/StatusBadge';
import UserActionsMenu from '../components/admin/UserActionsMenu';
import Pagination from '../components/admin/Pagination';
import { adminService } from '../services/adminService';
import { authService } from '../services/authService';
import { evaluationService } from '../services/evaluationService';
import { submissionService } from '../services/submissionService';
import { emailService } from '../services/emailService';
import { extractStudentIdFromEmail } from '../utils/studentDataHelper';
import { currentTerm } from '../components/academics/AcademicUI';
import '../styles/portal.css';
import '../styles/admin-console.css';

const USERS_PER_PAGE = 8;
const SUBMISSIONS_PER_PAGE = 12;

export default function AdminDashboardPage() {
  const [activeTab, setActiveTab] = useState('users'); // 'users' | 'submissions' | 'feedbacks' | 'emailTest'
  const [stats, setStats] = useState({
    totalUsers: 0,
    studentCount: 0,
    teacherCount: 0,
    adminCount: 0,
    totalSubmissions: 0,
    totalFeedbacks: 0,
  });

  // Feedback Logs State
  const [feedbacks, setFeedbacks] = useState([]);
  const [fbQuery, setFbQuery] = useState('');
  const [fbWeek, setFbWeek] = useState('');
  const [fbReviewed, setFbReviewed] = useState('');
  const [fbLoading, setFbLoading] = useState(false);
  const [viewingFeedback, setViewingFeedback] = useState(null);
  const [deletingFbId, setDeletingFbId] = useState(null);
  const [openingPdfKey, setOpeningPdfKey] = useState(null);

  // Users State
  const [users, setUsers] = useState([]);
  const [totalUsers, setTotalUsers] = useState(0);
  const [usersRevision, setUsersRevision] = useState(0);
  const [userQuery, setUserQuery] = useState('');
  const [userRoleFilter, setUserRoleFilter] = useState('');
  const [usersLoading, setUsersLoading] = useState(false);
  const [showAddUserModal, setShowAddUserModal] = useState(false);

  // Pagination State for Users
  const [currentPage, setCurrentPage] = useState(1);

  // New User Form State
  const [newName, setNewName] = useState('');
  const [newEmail, setNewEmail] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [newRole, setNewRole] = useState('STUDENT');
  const [addUserLoading, setAddUserLoading] = useState(false);
  const [addUserError, setAddUserError] = useState(null);

  // Submissions State
  const [submissions, setSubmissions] = useState([]);
  const [submissionPage, setSubmissionPage] = useState(1);
  const [totalSubmissions, setTotalSubmissions] = useState(0);
  const [submissionRevision, setSubmissionRevision] = useState(0);
  const [subSessionYear, setSubSessionYear] = useState('');
  const [subSemester, setSubSemester] = useState('');
  const [subCourseId, setSubCourseId] = useState('');
  const [subWeek, setSubWeek] = useState('');
  const [subYear, setSubYear] = useState('');
  const [subSection, setSubSection] = useState('');
  const [subStudentId, setSubStudentId] = useState('');
  const [subLoading, setSubLoading] = useState(false);
  const [subFilterOptions, setSubFilterOptions] = useState({ years: [], sections: [], courses: [] });
  const [downloadingZip, setDownloadingZip] = useState(false);

  // Evaluation JSON Upload State (Admin Only)
  const [uploadingJson, setUploadingJson] = useState(false);
  const [uploadTargetProvider, setUploadTargetProvider] = useState('gemini');
  const [uploadSemester, setUploadSemester] = useState(() => currentTerm().semester);
  const fileInputRef = useRef(null);

  // Action Feedback
  const [bannerMsg, setBannerMsg] = useState(null);
  const [bannerErr, setBannerErr] = useState(null);

  const currentUser = authService.getUser() || {};

  // Test Email State (Admin Console)
  const [testEmailTo, setTestEmailTo] = useState('');
  const [testEmailSubject, setTestEmailSubject] = useState('');
  const [testEmailHtml, setTestEmailHtml] = useState(
`<div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto; padding: 24px; background-color: #ffffff; border: 1px solid #e2e8f0; border-radius: 8px;">
  <div style="border-bottom: 2px solid #2563eb; padding-bottom: 12px; margin-bottom: 20px;">
    <h2 style="color: #1e3a8a; margin: 0; font-size: 20px;">RGUKT Academic Portal</h2>
    <span style="color: #64748b; font-size: 13px;">System Administration Notification</span>
  </div>
  <p style="color: #334155; font-size: 15px; line-height: 1.6;">Hello,</p>
  <p style="color: #334155; font-size: 15px; line-height: 1.6;">This is a test notification email dispatched directly from the <strong>RGUKT Admin Console</strong> via <strong>Gmail SMTP</strong>.</p>
  <div style="margin: 20px 0; padding: 14px 18px; background-color: #f0fdf4; border-left: 4px solid #22c55e; border-radius: 4px;">
    <strong style="color: #166534; font-size: 14px;">SMTP Transmission Verified:</strong>
    <p style="color: #15803d; font-size: 13px; margin: 4px 0 0 0;">Outbound transmission via smtp.gmail.com:587 is operational.</p>
  </div>
  <p style="color: #64748b; font-size: 13px; margin-top: 24px; border-top: 1px solid #f1f5f9; padding-top: 16px;">
    Regards,<br />
    <strong>RGUKT Academic Portal Administration</strong>
  </p>
</div>`
  );
  const [testEmailSending, setTestEmailSending] = useState(false);
  const [testEmailResult, setTestEmailResult] = useState(null);
  const [smtpStatus, setSmtpStatus] = useState(null);

  const applyEmailTemplate = (type) => {
    if (type === 'academic') {
      setTestEmailSubject('RGUKT Academic Portal - Official System Notice');
      setTestEmailHtml(
`<div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto; padding: 24px; background-color: #ffffff; border: 1px solid #e2e8f0; border-radius: 8px;">
  <div style="border-bottom: 2px solid #2563eb; padding-bottom: 12px; margin-bottom: 20px;">
    <h2 style="color: #1e3a8a; margin: 0; font-size: 20px;">RGUKT Academic Portal</h2>
    <span style="color: #64748b; font-size: 13px;">System Administration Notification</span>
  </div>
  <p style="color: #334155; font-size: 15px; line-height: 1.6;">Hello,</p>
  <p style="color: #334155; font-size: 15px; line-height: 1.6;">This is a test notification email dispatched directly from the <strong>RGUKT Admin Console</strong> via <strong>Gmail SMTP</strong>.</p>
  <div style="margin: 20px 0; padding: 14px 18px; background-color: #f0fdf4; border-left: 4px solid #22c55e; border-radius: 4px;">
    <strong style="color: #166534; font-size: 14px;">SMTP Transmission Verified:</strong>
    <p style="color: #15803d; font-size: 13px; margin: 4px 0 0 0;">Outbound transmission via smtp.gmail.com:587 is operational.</p>
  </div>
  <p style="color: #64748b; font-size: 13px; margin-top: 24px; border-top: 1px solid #f1f5f9; padding-top: 16px;">
    Regards,<br />
    <strong>RGUKT Academic Portal Administration</strong>
  </p>
</div>`
      );
    } else if (type === 'evaluation') {
      setTestEmailSubject('Lab Evaluation Test Summary - Week 1');
      setTestEmailHtml(
`<div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto; padding: 24px; background-color: #ffffff; border: 1px solid #e2e8f0; border-radius: 8px;">
  <h2 style="color: #1e3a8a; margin: 0 0 10px 0;">RGUKT Academic Portal</h2>
  <h3 style="color: #334155; margin: 0 0 16px 0; font-size: 16px;">Lab Evaluation Test Summary</h3>
  <table style="width: 100%; border-collapse: collapse; margin-bottom: 16px;">
    <thead>
      <tr style="background: #f1f5f9;">
        <th style="padding: 8px 12px; border: 1px solid #cbd5e1; text-align: left;">Criteria</th>
        <th style="padding: 8px 12px; border: 1px solid #cbd5e1; text-align: right;">Score</th>
      </tr>
    </thead>
    <tbody>
      <tr>
        <td style="padding: 8px 12px; border: 1px solid #cbd5e1;">Logic & Implementation</td>
        <td style="padding: 8px 12px; border: 1px solid #cbd5e1; text-align: right; color: #16a34a; font-weight: bold;">10 / 10</td>
      </tr>
      <tr>
        <td style="padding: 8px 12px; border: 1px solid #cbd5e1;">Code Documentation</td>
        <td style="padding: 8px 12px; border: 1px solid #cbd5e1; text-align: right; color: #16a34a; font-weight: bold;">10 / 10</td>
      </tr>
    </tbody>
  </table>
  <p style="color: #64748b; font-size: 12px;">This is a test evaluation template rendered via Gmail SMTP.</p>
</div>`
      );
    } else if (type === 'minimal') {
      setTestEmailSubject('Admin Console - SMTP Ping');
      setTestEmailHtml(
`<p style="font-family: sans-serif; font-size: 15px; color: #1e293b;">
  Hello! This is a test email ping sent directly from the RGUKT Admin Console.
</p>`
      );
    }
  };

  const loadSmtpStatus = useCallback(async () => {
    try {
      const res = await emailService.getStatus();
      setSmtpStatus(res);
    } catch (e) {
      console.warn('Failed to load SMTP status', e);
    }
  }, []);

  const handleSendTestEmail = async (e) => {
    if (e) e.preventDefault();
    if (!testEmailTo || !testEmailTo.trim()) {
      setTestEmailResult({ success: false, message: 'Please specify a recipient email address.' });
      return;
    }

    setTestEmailSending(true);
    setTestEmailResult(null);

    try {
      const res = await emailService.sendEmail({
        to: testEmailTo.trim(),
        subject: testEmailSubject ? testEmailSubject.trim() : '',
        body: testEmailHtml || '',
        html: true,
      });

      if (res && res.success) {
        setTestEmailResult({
          success: true,
          message: `Test email dispatched successfully to ${testEmailTo.trim()} via Gmail SMTP!`,
          details: res,
        });
      } else {
        setTestEmailResult({
          success: false,
          message: res?.errorMessage || 'Failed to dispatch email via Gmail SMTP.',
          details: res,
        });
      }
    } catch (err) {
      setTestEmailResult({
        success: false,
        message: err.message || 'An unexpected error occurred during SMTP transmission.',
      });
    } finally {
      setTestEmailSending(false);
    }
  };

  const loadStats = useCallback(async () => {
    try {
      const data = await adminService.getStats();
      setStats(data);
    } catch (err) {
      console.error('Failed to load stats', err);
    }
  }, []);

  useEffect(() => {
    if (activeTab !== 'users') return;

    const controller = new AbortController();
    const page = currentPage - 1;
    setUsersLoading(true);

    const loadUsers = async () => {
      try {
        const data = await adminService.getUsers({
          query: userQuery.trim(),
          role: userRoleFilter,
          page,
          size: USERS_PER_PAGE,
          signal: controller.signal,
        });
        if (controller.signal.aborted) return;

        // Accept the legacy array during a rolling frontend/backend deployment.
        const total = Array.isArray(data) ? data.length : data.totalItems;
        const lastPage = Math.max(1, Math.ceil(total / USERS_PER_PAGE));
        if (currentPage > lastPage) {
          setCurrentPage(lastPage);
          return;
        }
        setTotalUsers(total);
        setUsers(Array.isArray(data)
          ? data.slice(page * USERS_PER_PAGE, (page + 1) * USERS_PER_PAGE)
          : data.users);
      } catch (err) {
        if (!controller.signal.aborted) setBannerErr(err.message || 'Failed to load users.');
      } finally {
        if (!controller.signal.aborted) setUsersLoading(false);
      }
    };

    const timer = setTimeout(loadUsers, userQuery.trim() ? 250 : 0);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [activeTab, currentPage, userQuery, userRoleFilter, usersRevision]);

  useEffect(() => {
    if (activeTab !== 'submissions') return;
    const controller = new AbortController();
    const page = submissionPage - 1;
    setSubLoading(true);
    const timer = setTimeout(async () => {
      try {
        const data = await adminService.getSubmissions({
          week: subWeek,
          year: subYear,
          section: subSection,
          studentId: subStudentId.trim(),
          semester: subSemester || undefined,
          sessionYear: subSessionYear || undefined,
          courseId: subCourseId || undefined,
          page,
          size: SUBMISSIONS_PER_PAGE,
          signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        const total = Array.isArray(data) ? data.length : data.totalItems;
        const lastPage = Math.max(1, Math.ceil(total / SUBMISSIONS_PER_PAGE));
        if (submissionPage > lastPage) {
          setSubmissionPage(lastPage);
          return;
        }
        setTotalSubmissions(total);
        setSubmissions(Array.isArray(data)
          ? data.slice(page * SUBMISSIONS_PER_PAGE, (page + 1) * SUBMISSIONS_PER_PAGE)
          : data.submissions);
      } catch (err) {
        if (!controller.signal.aborted) setBannerErr(err.message || 'Failed to load submissions.');
      } finally {
        if (!controller.signal.aborted) setSubLoading(false);
      }
    }, subStudentId.trim() ? 250 : 0);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [activeTab, submissionPage, subWeek, subYear, subSection, subStudentId, subSemester, subSessionYear, subCourseId, submissionRevision]);

  const loadFeedbacks = useCallback(async () => {
    setFbLoading(true);
    try {
      const data = await adminService.getFeedbacks({
        query: fbQuery || undefined,
        week: fbWeek || undefined,
        reviewed: fbReviewed !== '' ? fbReviewed : undefined,
      });
      setFeedbacks(data);
    } catch (err) {
      setBannerErr(err.message || 'Failed to load teacher feedback logs.');
    } finally {
      setFbLoading(false);
    }
  }, [fbQuery, fbWeek, fbReviewed]);


  const handleDownloadZip = async () => {
    if (!subWeek) {
      alert('Please select a specific week from the filters to download the batch ZIP archive.');
      return;
    }

    try {
      setDownloadingZip(true);
      await submissionService.downloadSubmissionsZip({
        week: Number(subWeek),
        year: subYear || undefined,
        section: subSection ? Number(subSection) : undefined,
        semester: subSemester ? Number(subSemester) : undefined,
        sessionYear: subSessionYear ? Number(subSessionYear) : undefined,
        courseId: subCourseId ? Number(subCourseId) : undefined,
      });
    } catch (err) {
      alert('Failed to download ZIP: ' + err.message);
    } finally {
      setDownloadingZip(false);
    }
  };

  const handleDownloadSingleFile = async (submissionId, fileId, filename) => {
    try {
      await submissionService.downloadFile(submissionId, fileId, filename);
    } catch (err) {
      alert('Failed to download file: ' + err.message);
    }
  };

  const suggestedZipName = subWeek
    ? (subSection ? `week-${subWeek}-sec-${subSection}.zip` : `week-${subWeek}.zip`)
    : '';

  const handleDeleteFeedback = async (id, studentId, week) => {
    if (!window.confirm(`Are you sure you want to delete the feedback record for ${studentId} (${week})?`)) {
      return;
    }
    setDeletingFbId(id);
    try {
      await adminService.deleteFeedback(id);
      setBannerMsg(`Teacher feedback for ${studentId} (${week}) deleted successfully.`);
      await loadFeedbacks();
      await loadStats();
      if (viewingFeedback?.id === id) {
        setViewingFeedback(null);
      }
    } catch (err) {
      setBannerErr(err.message || 'Failed to delete feedback record.');
    } finally {
      setDeletingFbId(null);
    }
  };

  const handleAdminViewPdf = async (studentId, week) => {
    const key = `${studentId}-${week}`;
    try {
      setOpeningPdfKey(key);
      await evaluationService.openStudentPdfInNewTab(studentId, week);
    } catch (err) {
      alert(`Could not open PDF for student ${studentId} (${week}): ${err.message}`);
    } finally {
      setOpeningPdfKey(null);
    }
  };

  useEffect(() => {
    loadStats();
  }, [loadStats]);

  useEffect(() => {
    if (activeTab === 'feedbacks') {
      loadFeedbacks();
    } else if (activeTab === 'emailTest') {
      loadSmtpStatus();
    } else if (activeTab === 'submissions') {
      adminService.getSubmissionFilters()
        .then((opts) => {
          setSubFilterOptions({
            years: Array.isArray(opts?.years) ? opts.years : [],
            sections: Array.isArray(opts?.sections) ? opts.sections : [],
            courses: Array.isArray(opts?.courses) ? opts.courses : [],
          });
        })
        .catch(() => {});
    }
  }, [activeTab, loadFeedbacks, loadSmtpStatus]);

  const handleCreateUser = async (e) => {
    e.preventDefault();
    setAddUserError(null);
    setAddUserLoading(true);

    try {
      await adminService.createUser({
        name: newName.trim(),
        email: newEmail.trim().toLowerCase(),
        password: newPassword,
        role: newRole,
      });
      setShowAddUserModal(false);
      setNewName('');
      setNewEmail('');
      setNewPassword('');
      setNewRole('STUDENT');
      setBannerMsg('User account successfully provisioned.');
      setCurrentPage(1);
      setUsersRevision((revision) => revision + 1);
      loadStats();
    } catch (err) {
      setAddUserError(err.message || 'Failed to create user.');
    } finally {
      setAddUserLoading(false);
    }
  };

  const handleRoleChange = async (userId, targetRole) => {
    setBannerMsg(null);
    setBannerErr(null);
    try {
      await adminService.updateRole(userId, targetRole);
      setBannerMsg('User role updated successfully.');
      setUsersRevision((revision) => revision + 1);
      loadStats();
    } catch (err) {
      setBannerErr(err.message || 'Failed to change role.');
    }
  };

  const handleStatusToggle = async (userId, currentEnabled) => {
    setBannerMsg(null);
    setBannerErr(null);
    try {
      await adminService.updateStatus(userId, !currentEnabled);
      setBannerMsg(`User account ${!currentEnabled ? 'enabled' : 'disabled'} successfully.`);
      setUsersRevision((revision) => revision + 1);
    } catch (err) {
      setBannerErr(err.message || 'Failed to toggle account status.');
    }
  };

  const handleDeleteSubmission = async (submissionId) => {
    if (!window.confirm('Are you sure you want to permanently delete this submission and all associated files?')) {
      return;
    }
    setBannerMsg(null);
    setBannerErr(null);
    try {
      await adminService.deleteSubmission(submissionId);
      setBannerMsg('Submission and physical files deleted successfully.');
      setSubmissionRevision((revision) => revision + 1);
      loadStats();
    } catch (err) {
      setBannerErr(err.message || 'Failed to delete submission.');
    }
  };

  const handleUploadButtonClick = (provider = 'gemini') => {
    setUploadTargetProvider(provider);
    if (fileInputRef.current) {
      fileInputRef.current.value = '';
      fileInputRef.current.click();
    }
  };

  const handleJsonFileSelected = async (e) => {
    const files = e.target.files;
    if (!files || files.length === 0) return;

    const file = files[0];
    try {
      setUploadingJson(true);
      setBannerMsg(null);
      setBannerErr(null);

      const resp = await evaluationService.uploadJsonFile(file, uploadTargetProvider, uploadSemester);
      setBannerMsg(
        `${resp.message || 'JSON processed successfully!'} Processed ${resp.processedCount} ${uploadTargetProvider.toUpperCase()} evaluations (Semester ${resp.semester || uploadSemester}) for ${resp.weeks?.join(', ') || 'selected weeks'}.`
      );
      loadStats();
    } catch (err) {
      setBannerErr(err.message || 'Failed to upload and parse JSON file.');
    } finally {
      setUploadingJson(false);
    }
  };

  return (
    <div className="portal-layout admin-console">
      <Navbar />

      <main className="portal-container" style={{ maxWidth: '1200px', margin: '0 auto', padding: '2rem 1.5rem 4rem' }}>
        {/* Top Header with Primary Action Button */}
        <div className="admin-header-row">
          <div className="admin-header-info">
            <h1 className="portal-title" style={{ fontSize: '1.65rem', fontWeight: 800, color: '#0f172a', margin: 0 }}>
              Administrator Console
            </h1>
          </div>

          <div className="admin-header-toolbar">
            <button
              type="button"
              className="btn-admin-add-user"
              onClick={() => setShowAddUserModal(true)}
              id="admin-btn-add-user"
              title="Provision a new user account"
            >
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round">
                <line x1="12" y1="5" x2="12" y2="19"></line>
                <line x1="5" y1="12" x2="19" y2="12"></line>
              </svg>
              <span>Add New User</span>
            </button>
            <select
              className="filter-select"
              style={{ width: 'auto', minWidth: '124px', height: '38px' }}
              value={uploadSemester}
              onChange={(e) => setUploadSemester(Number(e.target.value))}
              disabled={uploadingJson}
              aria-label="Target semester for evaluation JSON upload"
              title="Target semester for evaluation JSON upload"
            >
              <option value={1}>Semester 1</option>
              <option value={2}>Semester 2</option>
            </select>
            <button
              type="button"
              className="btn-upload-gemini"
              onClick={() => handleUploadButtonClick('gemini')}
              disabled={uploadingJson}
              id="admin-btn-upload-gemini"
              title="Upload Google Gemini AI evaluation JSON report"
            >
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
                <polyline points="17 8 12 3 7 8"></polyline>
                <line x1="12" y1="3" x2="12" y2="15"></line>
              </svg>
              <span>{uploadingJson && uploadTargetProvider === 'gemini' ? 'Uploading...' : 'Upload Gemini JSON'}</span>
            </button>
            <button
              type="button"
              className="btn-upload-ollama"
              onClick={() => handleUploadButtonClick('ollama')}
              disabled={uploadingJson}
              id="admin-btn-upload-ollama"
              title="Upload Ollama (local model) evaluation JSON report"
            >
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
                <polyline points="17 8 12 3 7 8"></polyline>
                <line x1="12" y1="3" x2="12" y2="15"></line>
              </svg>
              <span>{uploadingJson && uploadTargetProvider === 'ollama' ? 'Uploading...' : 'Upload Ollama JSON'}</span>
            </button>
          </div>
        </div>

        {/* Global Hidden File Input for Header & Tab Upload Actions */}
        <input
          type="file"
          ref={fileInputRef}
          accept=".json,application/json"
          style={{ display: 'none' }}
          onChange={handleJsonFileSelected}
        />

        {/* Global Feedback Banners */}
        {bannerMsg && (
          <div className="alert-message success" style={{ marginBottom: '1.5rem' }}>
            <span>✅</span>
            <div>{bannerMsg}</div>
            <button
              type="button"
              onClick={() => setBannerMsg(null)}
              style={{ background: 'none', border: 'none', color: 'inherit', marginLeft: 'auto', cursor: 'pointer' }}
            >
              ×
            </button>
          </div>
        )}
        {bannerErr && (
          <div className="alert-message error" style={{ marginBottom: '1.5rem' }}>
            <span>⚠️</span>
            <div>{bannerErr}</div>
            <button
              type="button"
              onClick={() => setBannerErr(null)}
              style={{ background: 'none', border: 'none', color: 'inherit', marginLeft: 'auto', cursor: 'pointer' }}
            >
              ×
            </button>
          </div>
        )}

        {/* Five Modern Metric Cards */}
        <div className="admin-stats-grid">
          <AdminStatCard
            icon="👥"
            label="Total Users"
            value={stats.totalUsers}
            accentColor="#2563eb"
          />
          <AdminStatCard
            icon="🎓"
            label="Students"
            value={stats.studentCount}
            accentColor="#3b82f6"
          />
          <AdminStatCard
            icon="👨‍🏫"
            label="Teachers"
            value={stats.teacherCount}
            accentColor="#10b981"
          />
          <AdminStatCard
            icon="🛡️"
            label="Administrators"
            value={stats.adminCount}
            accentColor="#8b5cf6"
          />
          <AdminStatCard
            icon="📦"
            label="Submissions"
            value={stats.totalSubmissions}
            accentColor="#f59e0b"
          />
          <AdminStatCard
            icon="📝"
            label="Feedbacks Given"
            value={stats.totalFeedbacks || 0}
            accentColor="#06b6d4"
          />
        </div>

        {/* Modern Tabs Navigation */}
        <div className="admin-tabs-nav">
          <button
            type="button"
            className={`admin-tab-btn ${activeTab === 'users' ? 'active' : ''}`}
            aria-pressed={activeTab === 'users'}
            onClick={() => setActiveTab('users')}
          >
            <span className="tab-full">User Accounts</span>
            <span className="tab-short">Users</span>
            <span className="admin-tab-badge">{stats.totalUsers}</span>
          </button>
          <button
            type="button"
            className={`admin-tab-btn ${activeTab === 'submissions' ? 'active' : ''}`}
            aria-pressed={activeTab === 'submissions'}
            onClick={() => setActiveTab('submissions')}
          >
            <span className="tab-full">📁 Student File Submissions & Batch ZIP</span>
            <span className="tab-short">Submissions</span>
            <span className="admin-tab-badge">{stats.totalSubmissions}</span>
          </button>
          <button
            type="button"
            className={`admin-tab-btn ${activeTab === 'feedbacks' ? 'active' : ''}`}
            aria-pressed={activeTab === 'feedbacks'}
            onClick={() => setActiveTab('feedbacks')}
          >
            <span className="tab-full">Teacher Feedback Logs</span>
            <span className="tab-short">Feedback</span>
            <span className="admin-tab-badge">{stats.totalFeedbacks !== undefined ? stats.totalFeedbacks : feedbacks.length}</span>
          </button>
          <button
            type="button"
            className={`admin-tab-btn ${activeTab === 'emailTest' ? 'active' : ''}`}
            aria-pressed={activeTab === 'emailTest'}
            onClick={() => setActiveTab('emailTest')}
          >
            <span className="tab-full">✉️ Test Email</span>
            <span className="tab-short">Test Email</span>
            <span className="admin-tab-badge">Single Recipient</span>
          </button>
        </div>

        {/* ====================================================================== */}
        {/* TAB 1: USER MANAGEMENT (MODERN HYBRID CARD/TABLE)                      */}
        {/* ====================================================================== */}
        {activeTab === 'users' && (
          <div className="admin-card-container">
            {/* Header Description */}
            <div className="admin-card-header-bar">
              <h2 className="admin-card-header-title">User Management</h2>
            </div>

            {/* Filter and Search Bar */}
            <div className="admin-filters-bar">
              <div className="admin-search-wrapper">
                <span className="search-icon">🔍</span>
                <input
                  type="text"
                  className="admin-search-input"
                  placeholder="Search by name, email, or Student ID..."
                  value={userQuery}
                  onChange={(e) => { setUserQuery(e.target.value); setCurrentPage(1); }}
                />
                {userQuery && (
                  <button
                    type="button"
                    className="btn-clear-search"
                    onClick={() => { setUserQuery(''); setCurrentPage(1); }}
                    title="Clear search text"
                  >
                    ✕
                  </button>
                )}
              </div>

              <div>
                <select
                  className="admin-role-select"
                  value={userRoleFilter}
                  onChange={(e) => { setUserRoleFilter(e.target.value); setCurrentPage(1); }}
                >
                  <option value="">All Roles</option>
                  <option value="STUDENT">Students</option>
                  <option value="TEACHER">Teachers</option>
                  <option value="ADMIN">Administrators</option>
                </select>
              </div>
            </div>

            {/* Users Table / Loading / Empty */}
            {usersLoading ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem' }}>
                <div className="spinner" style={{ margin: '0 auto 1rem' }} />
                <p style={{ color: '#64748b' }}>Loading institutional user accounts...</p>
              </div>
            ) : users.length === 0 ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
                <div style={{ fontSize: '2rem', marginBottom: '0.5rem' }}>🔍</div>
                <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>No user accounts found</h4>
                <p style={{ fontSize: '0.85rem' }}>No institutional accounts matched your current query or role filter.</p>
                {(userQuery || userRoleFilter) && (
                  <button
                    type="button"
                    className="btn-secondary"
                    onClick={() => {
                      setUserQuery('');
                      setUserRoleFilter('');
                      setCurrentPage(1);
                    }}
                    style={{ marginTop: '1rem', padding: '0.4rem 0.85rem' }}
                  >
                    Clear Filter
                  </button>
                )}
              </div>
            ) : (
              <div className="modern-table-responsive">
                <table className="modern-table console-accounts">
                  <thead>
                    <tr>
                      <th style={{ width: '50px' }}>#</th>
                      <th>User</th>
                      <th>Email</th>
                      <th>Role</th>
                      <th>Provider</th>
                      <th>Status</th>
                      <th style={{ textAlign: 'right', paddingRight: '1.75rem' }}>Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {users.map((u, idx) => {
                      const absoluteIndex = (currentPage - 1) * USERS_PER_PAGE + idx + 1;
                      const studentId = extractStudentIdFromEmail(u.email);
                      const isCurrentUser = u.id === currentUser.id;

                      return (
                        <tr key={u.id}>
                          <td style={{ color: '#94a3b8', fontWeight: 600, fontSize: '0.8rem' }}>
                            {absoluteIndex}
                          </td>

                          {/* User Identity Column: Avatar + Name + Student ID underneath */}
                          <td>
                            <div className="user-identity-cell">
                              <ProfileAvatar source={u.profilePicture} name={u.name} className="user-avatar-circle" />

                              <div className="user-identity-text">
                                <div className="user-name-row">
                                  <span className="user-name-bold">{u.name}</span>
                                  {isCurrentUser && <span className="user-you-tag">(You)</span>}
                                </div>
                                {studentId ? (
                                  <span className="user-id-subtext">{studentId}</span>
                                ) : (
                                  <span className="user-id-subtext" style={{ opacity: 0.6 }}>
                                    {u.role ? u.role.toLowerCase() : 'user'}
                                  </span>
                                )}
                              </div>
                            </div>
                          </td>

                          {/* Email */}
                          <td style={{ color: '#475569', fontSize: '0.85rem' }}>{u.email}</td>

                          {/* Role Badge */}
                          <td>
                            <RoleBadge role={u.role} />
                          </td>

                          {/* Auth Provider */}
                          <td>
                            <span className={`provider-badge ${u.authProvider === 'GOOGLE' ? 'google' : ''}`}>
                              {u.authProvider === 'GOOGLE' ? 'G Google' : u.authProvider || 'LOCAL'}
                            </span>
                          </td>

                          {/* Status */}
                          <td>
                            <StatusBadge enabled={u.enabled} />
                          </td>

                          {/* Actions: Three-dot menu */}
                          <td style={{ textAlign: 'right', paddingRight: '1.75rem' }}>
                            <UserActionsMenu
                              user={u}
                              isCurrentUser={isCurrentUser}
                              onRoleChange={handleRoleChange}
                              onStatusToggle={handleStatusToggle}
                              onSendTestEmail={(targetEmail) => {
                                setTestEmailTo(targetEmail);
                                setActiveTab('emailTest');
                                setBannerMsg(`Target recipient set to: ${targetEmail}`);
                              }}
                            />
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}

            {/* Pagination Controls */}
            <Pagination
              currentPage={currentPage}
              totalItems={totalUsers}
              itemsPerPage={USERS_PER_PAGE}
              onPageChange={(p) => setCurrentPage(p)}
            />
          </div>
        )}

        {/* ====================================================================== */}
        {/* TAB 2: STUDENT FILE SUBMISSIONS & BATCH ZIP                            */}
        {/* ====================================================================== */}
        {activeTab === 'submissions' && (
          <div className="admin-card-container">
            {/* Header with Title & Batch ZIP Action */}
            <div className="admin-card-header-bar" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: '1rem' }}>
              <div>
                <h2 className="admin-card-header-title">Student File Submissions & Batch ZIP</h2>
              </div>

              <div className="zip-download-box" style={{ display: 'flex', alignItems: 'center', gap: '0.75rem', flexWrap: 'wrap' }}>
                {subWeek && suggestedZipName && (
                  <span
                    className="zip-badge"
                    style={{
                      padding: '0.4rem 0.75rem',
                      background: '#f1f5f9',
                      border: '1px solid #cbd5e1',
                      borderRadius: '6px',
                      fontSize: '0.8rem',
                      fontWeight: 600,
                      color: '#334155',
                    }}
                  >
                    📁 {suggestedZipName}
                  </span>
                )}
                <button
                  type="button"
                  className="btn-primary"
                  onClick={handleDownloadZip}
                  disabled={downloadingZip || totalSubmissions === 0}
                  title={subWeek ? `Download batch ZIP for Week ${subWeek}` : 'Select a week in the filters below to download batch ZIP'}
                  style={{ display: 'inline-flex', alignItems: 'center', gap: '0.4rem', whiteSpace: 'nowrap' }}
                >
                  {downloadingZip ? '📦 Creating ZIP...' : '⬇️ Download Batch ZIP'}
                </button>
              </div>
            </div>

            {/* Submissions Filter Bar */}
            <div className="admin-filters-bar">
              <div className="console-sub-filters" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))', gap: '0.75rem', width: '100%' }}>
                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Academic Year</label>
                  <select
                    className="filter-select"
                    value={subSessionYear}
                    onChange={(e) => { setSubSessionYear(e.target.value); setSubCourseId(''); setSubmissionPage(1); }}
                  >
                    <option value="">All Academic Years</option>
                    {[currentTerm().year - 1, currentTerm().year, currentTerm().year + 1].map((yr) => (
                      <option key={yr} value={yr}>{yr}–{yr + 1}</option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Semester</label>
                  <select
                    className="filter-select"
                    value={subSemester}
                    onChange={(e) => { setSubSemester(e.target.value); setSubCourseId(''); setSubmissionPage(1); }}
                  >
                    <option value="">All Semesters</option>
                    <option value="1">Semester 1</option>
                    <option value="2">Semester 2</option>
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Subject / Lab</label>
                  <select
                    className="filter-select"
                    value={subCourseId}
                    onChange={(e) => { setSubCourseId(e.target.value); setSubmissionPage(1); }}
                  >
                    <option value="">All Subjects / Labs</option>
                    {(subFilterOptions.courses || [])
                      .filter((c) => (!subSessionYear || String(c.sessionYear) === String(subSessionYear))
                        && (!subSemester || String(c.semester) === String(subSemester)))
                      .map((c) => (
                        <option key={c.courseId} value={String(c.courseId)}>
                          {c.branch ? `${c.labName} — ${c.branch}` : c.labName}
                        </option>
                      ))}
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Week</label>
                  <select
                    className="filter-select"
                    value={subWeek}
                    onChange={(e) => { setSubWeek(e.target.value); setSubmissionPage(1); }}
                  >
                    <option value="">All Weeks</option>
                    {[...Array(12)].map((_, i) => (
                      <option key={i + 1} value={i + 1}>Week {i + 1}</option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Year</label>
                  <select
                    className="filter-select"
                    value={subYear}
                    onChange={(e) => { setSubYear(e.target.value); setSubmissionPage(1); }}
                  >
                    <option value="">All Years</option>
                    {subFilterOptions.years.map((yr) => (
                      <option key={yr} value={yr}>{yr}</option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Section</label>
                  <select
                    className="filter-select"
                    value={subSection}
                    onChange={(e) => { setSubSection(e.target.value); setSubmissionPage(1); }}
                  >
                    <option value="">All Sections</option>
                    {subFilterOptions.sections.map((s) => (
                      <option key={s} value={s}>{`CSE-${String(s).padStart(2, '0')}`}</option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="filter-label" style={{ fontSize: '0.75rem' }}>Student ID</label>
                  <input
                    type="text"
                    className="filter-search-input"
                    placeholder="e.g. N210001"
                    value={subStudentId}
                    onChange={(e) => { setSubStudentId(e.target.value); setSubmissionPage(1); }}
                  />
                </div>
              </div>
            </div>

            {/* Submissions Table */}
            {subLoading ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem' }}>
                <div className="spinner" style={{ margin: '0 auto 1rem' }} />
                <p style={{ color: '#64748b' }}>Loading submissions...</p>
              </div>
            ) : submissions.length === 0 ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
                <div style={{ fontSize: '2rem', marginBottom: '0.5rem' }}>🔍</div>
                <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>No submissions found</h4>
                <p style={{ fontSize: '0.85rem' }}>No student submissions matched the selected filter criteria.</p>
              </div>
            ) : (
              <div className="modern-table-responsive">
                <table className="modern-table console-files">
                  <thead>
                    <tr>
                      <th>Student</th>
                      <th>Week</th>
                      <th>Year</th>
                      <th>Section</th>
                      <th>Files ({submissions.reduce((acc, s) => acc + (s.files?.length || 0), 0)})</th>
                      <th>Rev</th>
                      <th>Submitted</th>
                      <th style={{ textAlign: 'right', paddingRight: '1.5rem' }}>Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {submissions.map((sub) => (
                      <tr key={sub.id}>
                        <td>
                          <code className="student-id-badge">{sub.studentId}</code>
                          {sub.userName && (
                            <div style={{ fontSize: '0.785rem', color: '#64748b', marginTop: '0.15rem' }}>
                              {sub.userName}
                            </div>
                          )}
                        </td>
                        <td>Week {sub.week}</td>
                        <td data-label="Year">{sub.year}</td>
                        <td>Sec {sub.section}</td>
                        <td>
                          <div className="file-chips" style={{ display: 'flex', gap: '0.35rem', flexWrap: 'wrap' }}>
                            {sub.files && sub.files.length > 0 ? (
                              sub.files.map((f) => (
                                <button
                                  key={f.id}
                                  type="button"
                                  className="btn-file-chip"
                                  onClick={() => handleDownloadSingleFile(sub.id, f.id, f.originalFilename)}
                                  title={`Download ${f.originalFilename}`}
                                  style={{
                                    padding: '0.25rem 0.6rem',
                                    fontSize: '0.75rem',
                                    borderRadius: '6px',
                                    border: '1px solid #cbd5e1',
                                    background: '#f8fafc',
                                    cursor: 'pointer',
                                    display: 'inline-flex',
                                    alignItems: 'center',
                                    gap: '0.3rem',
                                    transition: 'all 150ms ease',
                                  }}
                                >
                                  ⬇️ {f.originalFilename}
                                </button>
                              ))
                            ) : (
                              <span style={{ color: '#94a3b8', fontSize: '0.75rem' }}>No files</span>
                            )}
                          </div>
                        </td>
                        <td>
                          <span className="revision-badge">v{sub.version}</span>
                        </td>
                        <td data-label="Submitted" style={{ fontSize: '0.8rem', color: '#64748b' }}>
                          {new Date(sub.updatedAt || sub.createdAt).toLocaleDateString(undefined, {
                            month: 'short',
                            day: 'numeric',
                            hour: '2-digit',
                            minute: '2-digit',
                          })}
                        </td>
                        <td style={{ textAlign: 'right', paddingRight: '1.5rem' }}>
                          <button
                            type="button"
                            onClick={() => handleDeleteSubmission(sub.id)}
                            style={{
                              padding: '0.35rem 0.75rem',
                              fontSize: '0.8rem',
                              fontWeight: 600,
                              background: '#fee2e2',
                              color: '#dc2626',
                              border: '1px solid #fecaca',
                              borderRadius: '6px',
                              cursor: 'pointer',
                              transition: 'all 150ms ease',
                            }}
                          >
                            Delete
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
            {!subLoading && <Pagination currentPage={submissionPage} totalItems={totalSubmissions}
              itemsPerPage={SUBMISSIONS_PER_PAGE} onPageChange={setSubmissionPage} />}
          </div>
        )}

        {/* ====================================================================== */}
        {/* TAB 3: TEACHER FEEDBACK LOGS (SEARCH, INSPECT, MANAGE)                */}
        {/* ====================================================================== */}
        {activeTab === 'feedbacks' && (
          <div className="admin-card-container">
            {/* Header Description */}
            <div className="admin-card-header-bar">
              <div>
                <h2 className="admin-card-header-title">Teacher Feedback Logs</h2>
              </div>
              <button
                type="button"
                className="btn-sync-action"
                onClick={() => { loadFeedbacks(); loadStats(); }}
                disabled={fbLoading}
                title="Refresh feedback logs"
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: '0.4rem',
                  padding: '0.5rem 1rem',
                  borderRadius: '8px',
                  border: '1px solid #cbd5e1',
                  background: '#ffffff',
                  color: '#334155',
                  fontWeight: 600,
                  fontSize: '0.85rem',
                  cursor: 'pointer',
                  marginLeft: 'auto',
                }}
              >
                <span>🔄</span>
                <span>{fbLoading ? 'Refreshing...' : 'Refresh Logs'}</span>
              </button>
            </div>

            {/* Filter and Search Bar */}
            <div className="admin-filters-bar">
              <div className="admin-search-wrapper" style={{ flex: '1 1 320px' }}>
                <span className="search-icon">🔍</span>
                <input
                  type="text"
                  className="admin-search-input"
                  placeholder="Search by student ID, teacher email, or feedback keywords..."
                  value={fbQuery}
                  onChange={(e) => setFbQuery(e.target.value)}
                />
                {fbQuery && (
                  <button
                    type="button"
                    className="btn-clear-search"
                    onClick={() => setFbQuery('')}
                    title="Clear search"
                  >
                    ✕
                  </button>
                )}
              </div>

              <div className="admin-filter-group" style={{ display: 'flex', gap: '0.75rem', flexWrap: 'wrap' }}>
                <div>
                  <select
                    className="filter-select"
                    value={fbWeek}
                    onChange={(e) => setFbWeek(e.target.value)}
                  >
                    <option value="">All Weeks</option>
                    {[...Array(12)].map((_, i) => (
                      <option key={i + 1} value={`Week ${i + 1}`}>Week {i + 1}</option>
                    ))}
                  </select>
                </div>

                <div>
                  <select
                    className="filter-select"
                    value={fbReviewed}
                    onChange={(e) => setFbReviewed(e.target.value)}
                  >
                    <option value="">All Review Statuses</option>
                    <option value="true">Reviewed Only (✅)</option>
                    <option value="false">Pending Review (⏳)</option>
                  </select>
                </div>

                {(fbQuery || fbWeek || fbReviewed) && (
                  <button
                    type="button"
                    onClick={() => { setFbQuery(''); setFbWeek(''); setFbReviewed(''); }}
                    style={{
                      padding: '0.45rem 0.85rem',
                      background: '#f1f5f9',
                      border: '1px solid #cbd5e1',
                      borderRadius: '6px',
                      color: '#475569',
                      fontSize: '0.8rem',
                      fontWeight: 600,
                      cursor: 'pointer',
                    }}
                  >
                    Clear Filters
                  </button>
                )}
              </div>
            </div>

            {/* Feedback Logs Table */}
            {fbLoading ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem' }}>
                <div className="spinner" style={{ margin: '0 auto 1rem' }} />
                <p style={{ color: '#64748b' }}>Loading teacher feedback records...</p>
              </div>
            ) : feedbacks.length === 0 ? (
              <div style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
                <div style={{ fontSize: '2.5rem', marginBottom: '0.5rem' }}>📝</div>
                <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>No feedback logs found</h4>
                <p style={{ fontSize: '0.85rem' }}>
                  {fbQuery || fbWeek || fbReviewed
                    ? 'No teacher feedback matches the applied filters.'
                    : 'No teacher reviews or feedbacks have been submitted yet.'}
                </p>
              </div>
            ) : (
              <div className="modern-table-responsive">
                <table className="modern-table console-feedback">
                  <thead>
                    <tr>
                      <th style={{ width: '130px' }}>Student</th>
                      <th style={{ width: '90px' }}>Week</th>
                      <th style={{ width: '120px' }}>Status</th>
                      <th>Evaluator (Teacher)</th>
                      <th>Feedback Comments</th>
                      <th style={{ width: '150px' }}>Updated</th>
                      <th style={{ width: '220px', textAlign: 'right', paddingRight: '1.5rem' }}>Actions</th>
                    </tr>
                  </thead>
                  <tbody>
                    {feedbacks.map((fb) => (
                      <tr key={fb.id || `${fb.studentId}-${fb.week}`}>
                        <td>
                          <code className="student-id-badge" style={{ fontWeight: 700 }}>
                            {fb.studentId}
                          </code>
                        </td>
                        <td>
                          <span style={{
                            display: 'inline-block',
                            padding: '0.2rem 0.5rem',
                            background: '#f1f5f9',
                            border: '1px solid #e2e8f0',
                            borderRadius: '4px',
                            fontWeight: 600,
                            fontSize: '0.8rem',
                            color: '#334155',
                          }}>
                            {fb.week}
                          </span>
                        </td>
                        <td>
                          {fb.reviewed ? (
                            <span style={{
                              display: 'inline-flex',
                              alignItems: 'center',
                              gap: '0.25rem',
                              padding: '0.2rem 0.6rem',
                              background: '#dcfce7',
                              color: '#166534',
                              borderRadius: '9999px',
                              fontSize: '0.75rem',
                              fontWeight: 700,
                              border: '1px solid #bbf7d0',
                            }}>
                              ✓ Reviewed
                            </span>
                          ) : (
                            <span style={{
                              display: 'inline-flex',
                              alignItems: 'center',
                              gap: '0.25rem',
                              padding: '0.2rem 0.6rem',
                              background: '#fef3c7',
                              color: '#92400e',
                              borderRadius: '9999px',
                              fontSize: '0.75rem',
                              fontWeight: 700,
                              border: '1px solid #fde68a',
                            }}>
                              ⏳ Pending
                            </span>
                          )}
                        </td>
                        <td data-label="Evaluator" style={{ fontSize: '0.85rem', color: '#1e293b' }}>
                          {fb.teacherEmail ? (
                            <span style={{ fontFamily: 'monospace', color: '#0369a1', fontWeight: 500 }}>
                              {fb.teacherEmail}
                            </span>
                          ) : (
                            <span style={{ color: '#94a3b8', fontStyle: 'italic' }}>System / Unassigned</span>
                          )}
                        </td>
                        <td>
                          <div
                            style={{
                              maxWidth: '320px',
                              overflow: 'hidden',
                              textOverflow: 'ellipsis',
                              whiteSpace: 'nowrap',
                              fontSize: '0.85rem',
                              color: fb.feedbackText ? '#334155' : '#94a3b8',
                              cursor: fb.feedbackText ? 'pointer' : 'default',
                            }}
                            onClick={() => fb.feedbackText && setViewingFeedback(fb)}
                            title={fb.feedbackText ? 'Click to read full feedback' : 'No comments provided'}
                          >
                            {fb.feedbackText || '(No comments provided)'}
                          </div>
                        </td>
                        <td data-label="Updated" style={{ fontSize: '0.8rem', color: '#64748b' }}>
                          {fb.updatedAt ? new Date(fb.updatedAt).toLocaleString() : '—'}
                        </td>
                        <td style={{ textAlign: 'right', paddingRight: '1.5rem' }}>
                          <div style={{ display: 'inline-flex', gap: '0.4rem', alignItems: 'center' }}>
                            <button
                              type="button"
                              onClick={() => handleAdminViewPdf(fb.studentId, fb.week)}
                              disabled={openingPdfKey === `${fb.studentId}-${fb.week}`}
                              style={{
                                padding: '0.3rem 0.65rem',
                                fontSize: '0.75rem',
                                fontWeight: 600,
                                background: '#f0fdf4',
                                color: '#166534',
                                border: '1px solid #bbf7d0',
                                borderRadius: '6px',
                                cursor: openingPdfKey === `${fb.studentId}-${fb.week}` ? 'wait' : 'pointer',
                                display: 'inline-flex',
                                alignItems: 'center',
                                gap: '0.25rem',
                                transition: 'all 150ms ease',
                              }}
                              title={`Open submitted PDF for ${fb.studentId} (${fb.week}) in a new tab`}
                            >
                              <span>{openingPdfKey === `${fb.studentId}-${fb.week}` ? '⏳' : '📄'}</span>
                              <span>View PDF ↗</span>
                            </button>
                            {fb.feedbackText && (
                              <button
                                type="button"
                                onClick={() => setViewingFeedback(fb)}
                                style={{
                                  padding: '0.3rem 0.65rem',
                                  fontSize: '0.75rem',
                                  fontWeight: 600,
                                  background: '#eff6ff',
                                  color: '#2563eb',
                                  border: '1px solid #bfdbfe',
                                  borderRadius: '6px',
                                  cursor: 'pointer',
                                }}
                                title="View full feedback note"
                              >
                                View Note
                              </button>
                            )}
                            <button
                              type="button"
                              onClick={() => handleDeleteFeedback(fb.id, fb.studentId, fb.week)}
                              disabled={deletingFbId === fb.id}
                              style={{
                                padding: '0.3rem 0.65rem',
                                fontSize: '0.75rem',
                                fontWeight: 600,
                                background: '#fee2e2',
                                color: '#dc2626',
                                border: '1px solid #fecaca',
                                borderRadius: '6px',
                                cursor: 'pointer',
                                opacity: deletingFbId === fb.id ? 0.6 : 1,
                              }}
                              title="Delete this feedback entry"
                            >
                              {deletingFbId === fb.id ? 'Deleting...' : 'Delete'}
                            </button>
                          </div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}

        {/* ====================================================================== */}
        {/* TAB 4: TEST EMAIL TO SINGLE RECIPIENT (ADMIN CONSOLE)                 */}
        {/* ====================================================================== */}
        {activeTab === 'emailTest' && (
          <div className="admin-card-container">
            {/* Header Bar */}
            <div
              className="admin-card-header-bar"
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'flex-start',
                flexWrap: 'wrap',
                gap: '1rem',
              }}
            >
              <div>
                <h2 className="admin-card-header-title">✉️ Send Test Email</h2>
              </div>
              <div>
                <span className={`smtp-status-pill ${smtpStatus?.configured ? 'connected' : 'not-configured'}`}>
                  <span className="smtp-status-dot" />
                  {smtpStatus?.configured ? (
                    <>
                      <span>Gmail SMTP Connected</span>
                      {smtpStatus.sender && <span className="smtp-sender-tag">{smtpStatus.sender}</span>}
                    </>
                  ) : (
                    <span>Gmail SMTP Not Configured</span>
                  )}
                </span>
              </div>
            </div>

            {/* Test Email Alert Result Banner */}
            {testEmailResult && (
              <div
                style={{
                  margin: '1.25rem 1.75rem 0 1.75rem',
                  padding: '1rem 1.25rem',
                  borderRadius: '8px',
                  display: 'flex',
                  alignItems: 'flex-start',
                  justifyContent: 'space-between',
                  gap: '1rem',
                  background: testEmailResult.success ? '#f0fdf4' : '#fef2f2',
                  border: `1px solid ${testEmailResult.success ? '#bbf7d0' : '#fecaca'}`,
                  color: testEmailResult.success ? '#166534' : '#991b1b',
                }}
              >
                <div style={{ display: 'flex', gap: '0.75rem', alignItems: 'flex-start' }}>
                  <span style={{ fontSize: '1.25rem' }}>{testEmailResult.success ? '✓' : '✕'}</span>
                  <div>
                    <h4 style={{ margin: '0 0 0.25rem 0', fontWeight: 700, fontSize: '0.95rem' }}>
                      {testEmailResult.success ? 'Email Dispatched Successfully' : 'Email Transmission Failed'}
                    </h4>
                    <p style={{ margin: 0, fontSize: '0.85rem' }}>{testEmailResult.message}</p>
                    {testEmailResult.details?.messageId && (
                      <p style={{ margin: '0.35rem 0 0 0', fontSize: '0.75rem', fontFamily: 'monospace', opacity: 0.85 }}>
                        Message ID: {testEmailResult.details.messageId}
                      </p>
                    )}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => setTestEmailResult(null)}
                  style={{
                    background: 'transparent',
                    border: 'none',
                    fontSize: '1.1rem',
                    cursor: 'pointer',
                    color: 'inherit',
                    padding: '0 0.25rem',
                  }}
                  title="Dismiss notification"
                >
                  ✕
                </button>
              </div>
            )}

            {/* Main Tester Layout: 2 Columns on desktop */}
            <div
              className="admin-email-tester-grid"
              style={{
                padding: '1.5rem 1.75rem',
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(360px, 1fr))',
                gap: '1.75rem',
              }}
            >
              {/* Left Column: Form Controls */}
              <div className="admin-email-form-col">
                <form onSubmit={handleSendTestEmail}>
                  {/* Recipient Email (Required) */}
                  <div className="admin-email-field-group" style={{ marginBottom: '1.25rem' }}>
                    <label style={{ display: 'block', fontWeight: 700, fontSize: '0.85rem', color: '#1e293b', marginBottom: '0.4rem' }}>
                      Recipient Email <span style={{ color: '#ef4444' }}>*</span>
                    </label>
                    <input
                      type="email"
                      value={testEmailTo}
                      onChange={(e) => setTestEmailTo(e.target.value)}
                      placeholder="Enter recipient email"
                      required
                      className="admin-search-input"
                      style={{ width: '100%', padding: '0.65rem 0.85rem', fontSize: '0.9rem' }}
                    />
                    <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', marginTop: '0.4rem', flexWrap: 'wrap' }}>
                      <span style={{ fontSize: '0.75rem', color: '#64748b' }}>Quick target:</span>
                      {currentUser?.email && (
                        <button
                          type="button"
                          onClick={() => setTestEmailTo(currentUser.email)}
                          style={{
                            background: '#f1f5f9',
                            border: '1px solid #cbd5e1',
                            borderRadius: '4px',
                            padding: '0.15rem 0.5rem',
                            fontSize: '0.72rem',
                            cursor: 'pointer',
                            color: '#334155',
                          }}
                        >
                          Use my email ({currentUser.email})
                        </button>
                      )}
                      {users.length > 0 && users[0].email !== currentUser?.email && (
                        <button
                          type="button"
                          onClick={() => setTestEmailTo(users[0].email)}
                          style={{
                            background: '#f1f5f9',
                            border: '1px solid #cbd5e1',
                            borderRadius: '4px',
                            padding: '0.15rem 0.5rem',
                            fontSize: '0.72rem',
                            cursor: 'pointer',
                            color: '#334155',
                          }}
                        >
                          Sample User ({users[0].email})
                        </button>
                      )}
                    </div>
                  </div>

                  {/* Subject (Optional) */}
                  <div className="admin-email-field-group" style={{ marginBottom: '1.25rem' }}>
                    <label style={{ display: 'block', fontWeight: 700, fontSize: '0.85rem', color: '#1e293b', marginBottom: '0.4rem' }}>
                      Subject <span style={{ fontWeight: 400, color: '#64748b', fontSize: '0.78rem' }}>(Optional)</span>
                    </label>
                    <input
                      type="text"
                      value={testEmailSubject}
                      onChange={(e) => setTestEmailSubject(e.target.value)}
                      placeholder="Enter email subject"
                      className="admin-search-input"
                      style={{ width: '100%', padding: '0.65rem 0.85rem', fontSize: '0.9rem' }}
                    />
                  </div>

                  {/* HTML Content (Optional) */}
                  <div className="admin-email-field-group" style={{ marginBottom: '1.5rem' }}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.45rem', flexWrap: 'wrap', gap: '0.5rem' }}>
                      <label style={{ fontWeight: 700, fontSize: '0.85rem', color: '#1e293b' }}>
                        Message / HTML Input <span style={{ fontWeight: 400, color: '#64748b', fontSize: '0.78rem' }}>(Optional - HTML Supported)</span>
                      </label>
                    </div>

                    {/* Quick Template Presets */}
                    <div style={{ display: 'flex', gap: '0.4rem', marginBottom: '0.6rem', flexWrap: 'wrap' }}>
                      <span style={{ fontSize: '0.74rem', color: '#64748b', alignSelf: 'center' }}>Presets:</span>
                      <button
                        type="button"
                        onClick={() => applyEmailTemplate('academic')}
                        className="btn-template-chip"
                      >
                        🏛️ Academic Notice
                      </button>
                      <button
                        type="button"
                        onClick={() => applyEmailTemplate('evaluation')}
                        className="btn-template-chip"
                      >
                        📊 Evaluation Summary
                      </button>
                      <button
                        type="button"
                        onClick={() => applyEmailTemplate('minimal')}
                        className="btn-template-chip"
                      >
                        ⚡ Minimal Ping
                      </button>
                      <button
                        type="button"
                        onClick={() => setTestEmailHtml('')}
                        className="btn-template-chip"
                        style={{ color: '#ef4444' }}
                      >
                        🗑️ Blank
                      </button>
                    </div>

                    <textarea
                      rows={14}
                      value={testEmailHtml}
                      onChange={(e) => setTestEmailHtml(e.target.value)}
                      placeholder="Enter HTML or plain text..."
                      spellCheck="false"
                      style={{
                        width: '100%',
                        padding: '0.75rem',
                        fontFamily: 'Consolas, Monaco, "Courier New", monospace',
                        fontSize: '0.82rem',
                        lineHeight: 1.5,
                        borderRadius: '6px',
                        border: '1px solid #cbd5e1',
                        background: '#f8fafc',
                        color: '#0f172a',
                        resize: 'vertical',
                      }}
                    />
                  </div>

                  {/* Form Submission Actions */}
                  <div className="console-email-actions" style={{ display: 'flex', gap: '0.75rem', alignItems: 'center' }}>
                    <button
                      type="submit"
                      disabled={testEmailSending || !testEmailTo.trim()}
                      className="btn-primary"
                      style={{
                        padding: '0.65rem 1.4rem',
                        fontWeight: 700,
                        fontSize: '0.9rem',
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: '0.5rem',
                        background: '#2563eb',
                        color: '#ffffff',
                        border: 'none',
                        borderRadius: '6px',
                        cursor: testEmailSending || !testEmailTo.trim() ? 'not-allowed' : 'pointer',
                        opacity: testEmailSending || !testEmailTo.trim() ? 0.6 : 1,
                      }}
                    >
                      {testEmailSending ? (
                        <>
                          <span className="spinner-small" />
                          <span>Sending via Gmail SMTP...</span>
                        </>
                      ) : (
                        <>
                          <span>✉️ Send Test Email</span>
                        </>
                      )}
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        setTestEmailTo('');
                        setTestEmailSubject('');
                        setTestEmailHtml('');
                        setTestEmailResult(null);
                      }}
                      style={{
                        padding: '0.65rem 1rem',
                        background: '#f1f5f9',
                        color: '#475569',
                        border: '1px solid #cbd5e1',
                        borderRadius: '6px',
                        fontSize: '0.85rem',
                        fontWeight: 600,
                        cursor: 'pointer',
                      }}
                    >
                      Clear Form
                    </button>
                  </div>
                </form>
              </div>

              {/* Right Column: Live Render Preview */}
              <div className="admin-email-preview-col" style={{ display: 'flex', flexDirection: 'column' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.6rem' }}>
                  <span style={{ fontWeight: 700, fontSize: '0.85rem', color: '#1e293b' }}>
                    Live Render Preview
                  </span>
                  <span style={{ fontSize: '0.75rem', color: '#64748b' }}>
                    WYSIWYG Email Client Appearance
                  </span>
                </div>

                <div
                  style={{
                    flex: 1,
                    minHeight: '380px',
                    background: '#ffffff',
                    border: '1px solid #e2e8f0',
                    borderRadius: '8px',
                    boxShadow: '0 1px 3px rgba(0,0,0,0.05)',
                    display: 'flex',
                    flexDirection: 'column',
                    overflow: 'hidden',
                  }}
                >
                  {/* Email Header Preview Simulation */}
                  <div style={{ background: '#f8fafc', padding: '0.75rem 1rem', borderBottom: '1px solid #e2e8f0', fontSize: '0.8rem' }}>
                    <div style={{ display: 'flex', marginBottom: '0.35rem' }}>
                      <span style={{ width: '65px', color: '#64748b', fontWeight: 600 }}>From:</span>
                      <span style={{ color: '#1e293b', fontWeight: 500 }}>
                        {smtpStatus?.sender ? `${smtpStatus.sender} (via Gmail SMTP)` : 'RGUKT Academic Portal <noreply@rguktn.ac.in>'}
                      </span>
                    </div>
                    <div style={{ display: 'flex', marginBottom: '0.35rem' }}>
                      <span style={{ width: '65px', color: '#64748b', fontWeight: 600 }}>To:</span>
                      <span style={{ color: testEmailTo ? '#1e293b' : '#94a3b8', fontStyle: testEmailTo ? 'normal' : 'italic' }}>
                        {testEmailTo || '(Recipient email not specified yet)'}
                      </span>
                    </div>
                    <div style={{ display: 'flex' }}>
                      <span style={{ width: '65px', color: '#64748b', fontWeight: 600 }}>Subject:</span>
                      <span style={{ color: testEmailSubject ? '#0f172a' : '#94a3b8', fontWeight: testEmailSubject ? 700 : 400 }}>
                        {testEmailSubject || '(No Subject - Optional)'}
                      </span>
                    </div>
                  </div>

                  {/* Email Body Preview Sandbox */}
                  <div
                    style={{
                      flex: 1,
                      padding: '1.25rem',
                      overflowY: 'auto',
                      background: '#ffffff',
                    }}
                  >
                    {testEmailHtml && testEmailHtml.trim() ? (
                      <div
                        dangerouslySetInnerHTML={{ __html: testEmailHtml }}
                        style={{ fontFamily: 'inherit' }}
                      />
                    ) : (
                      <div style={{ textAlign: 'center', padding: '3rem 1rem', color: '#94a3b8' }}>
                        <div style={{ fontSize: '1.75rem', marginBottom: '0.5rem' }}>📄</div>
                        <p style={{ margin: 0, fontSize: '0.85rem' }}>
                          No message content entered (Message is optional).
                        </p>
                        <p style={{ margin: '0.35rem 0 0 0', fontSize: '0.75rem', color: '#cbd5e1' }}>
                          An empty body will be transmitted if left blank.
                        </p>
                      </div>
                    )}
                  </div>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* View Full Feedback Note Modal */}
        {viewingFeedback && (
          <div className="admin-modal-overlay" onClick={() => setViewingFeedback(null)}>
            <div className="admin-modal-card" style={{ maxWidth: '580px' }} onClick={(e) => e.stopPropagation()}>
              <div className="admin-modal-header">
                <div className="admin-modal-header-info">
                  <div className="admin-modal-icon-badge" style={{ background: '#e0f2fe', color: '#0284c7' }}>
                    <span>📝</span>
                  </div>
                  <div>
                    <h2 className="admin-modal-title">Teacher Feedback Note</h2>
                    <p className="admin-modal-subtitle">
                      Student: <strong style={{ color: '#0284c7' }}>{viewingFeedback.studentId}</strong> &bull; {viewingFeedback.week}
                    </p>
                  </div>
                </div>
                <button
                  type="button"
                  className="admin-modal-close-btn"
                  onClick={() => setViewingFeedback(null)}
                  title="Close modal"
                >
                  &times;
                </button>
              </div>

              <div className="console-note" style={{ padding: '1.25rem 1.75rem' }}>
                <div style={{
                  display: 'grid',
                  gridTemplateColumns: 'repeat(2, 1fr)',
                  gap: '0.75rem',
                  padding: '0.85rem 1rem',
                  background: '#f8fafc',
                  border: '1px solid #e2e8f0',
                  borderRadius: '8px',
                  marginBottom: '1.25rem',
                  fontSize: '0.85rem',
                }}>
                  <div>
                    <span style={{ color: '#64748b', display: 'block', fontSize: '0.75rem', textTransform: 'uppercase' }}>Status</span>
                    {viewingFeedback.reviewed ? (
                      <span style={{ color: '#166534', fontWeight: 700 }}>✓ Reviewed</span>
                    ) : (
                      <span style={{ color: '#92400e', fontWeight: 700 }}>⏳ Pending Review</span>
                    )}
                  </div>
                  <div>
                    <span style={{ color: '#64748b', display: 'block', fontSize: '0.75rem', textTransform: 'uppercase' }}>Evaluator</span>
                    <span style={{ color: '#0369a1', fontFamily: 'monospace', fontWeight: 600 }}>
                      {viewingFeedback.teacherEmail || 'System / Unassigned'}
                    </span>
                  </div>
                  <div>
                    <span style={{ color: '#64748b', display: 'block', fontSize: '0.75rem', textTransform: 'uppercase' }}>Created At</span>
                    <span style={{ color: '#334155' }}>
                      {viewingFeedback.createdAt ? new Date(viewingFeedback.createdAt).toLocaleString() : '—'}
                    </span>
                  </div>
                  <div>
                    <span style={{ color: '#64748b', display: 'block', fontSize: '0.75rem', textTransform: 'uppercase' }}>Last Updated</span>
                    <span style={{ color: '#334155' }}>
                      {viewingFeedback.updatedAt ? new Date(viewingFeedback.updatedAt).toLocaleString() : '—'}
                    </span>
                  </div>
                </div>

                {/* PDF Link in View Feedback Modal */}
                <div style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  padding: '0.75rem 1rem',
                  background: '#f0fdf4',
                  border: '1px solid #bbf7d0',
                  borderRadius: '8px',
                  marginBottom: '1.25rem',
                  gap: '0.75rem',
                  flexWrap: 'wrap',
                }}>
                  <div>
                    <div style={{ fontSize: '0.85rem', color: '#166534', fontWeight: 700 }}>
                      📄 Student Lab Report PDF
                    </div>
                    <div style={{ fontSize: '0.75rem', color: '#64748b' }}>
                      Open the original submitted PDF lab report for {viewingFeedback.studentId} ({viewingFeedback.week})
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => handleAdminViewPdf(viewingFeedback.studentId, viewingFeedback.week)}
                    disabled={openingPdfKey === `${viewingFeedback.studentId}-${viewingFeedback.week}`}
                    style={{
                      display: 'inline-flex',
                      alignItems: 'center',
                      gap: '0.35rem',
                      padding: '0.45rem 0.95rem',
                      borderRadius: '6px',
                      background: '#16a34a',
                      color: '#ffffff',
                      border: 'none',
                      fontWeight: 600,
                      fontSize: '0.825rem',
                      cursor: openingPdfKey === `${viewingFeedback.studentId}-${viewingFeedback.week}` ? 'wait' : 'pointer',
                      boxShadow: '0 1px 2px rgba(0,0,0,0.05)',
                    }}
                  >
                    <span>{openingPdfKey === `${viewingFeedback.studentId}-${viewingFeedback.week}` ? '⏳ Opening...' : '📄 Open PDF in New Tab ↗'}</span>
                  </button>
                </div>

                <div>
                  <label style={{ display: 'block', fontWeight: 600, fontSize: '0.85rem', color: '#1e293b', marginBottom: '0.5rem' }}>
                    Feedback Comments
                  </label>
                  <div style={{
                    padding: '1rem',
                    background: '#f8fafc',
                    border: '1px solid #cbd5e1',
                    borderRadius: '8px',
                    minHeight: '120px',
                    maxHeight: '260px',
                    overflowY: 'auto',
                    fontSize: '0.9rem',
                    lineHeight: '1.5',
                    color: '#1e293b',
                    whiteSpace: 'pre-wrap',
                    wordBreak: 'break-word',
                  }}>
                    {viewingFeedback.feedbackText || '(No comments entered)'}
                  </div>
                </div>

                <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: '1.5rem', gap: '0.75rem' }}>
                  <button
                    type="button"
                    onClick={() => handleDeleteFeedback(viewingFeedback.id, viewingFeedback.studentId, viewingFeedback.week)}
                    style={{
                      padding: '0.5rem 1rem',
                      background: '#fee2e2',
                      color: '#dc2626',
                      border: '1px solid #fecaca',
                      borderRadius: '6px',
                      fontWeight: 600,
                      fontSize: '0.85rem',
                      cursor: 'pointer',
                    }}
                  >
                    Delete Feedback
                  </button>
                  <button
                    type="button"
                    onClick={() => setViewingFeedback(null)}
                    style={{
                      padding: '0.5rem 1.25rem',
                      background: '#2563eb',
                      color: '#ffffff',
                      border: 'none',
                      borderRadius: '6px',
                      fontWeight: 600,
                      fontSize: '0.85rem',
                      cursor: 'pointer',
                    }}
                  >
                    Close
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* Add User Modal (Modernized & Formatted) */}
        {showAddUserModal && (
          <div className="admin-modal-overlay" onClick={() => setShowAddUserModal(false)}>
            <div className="admin-modal-card" onClick={(e) => e.stopPropagation()}>
              <div className="admin-modal-header">
                <div className="admin-modal-header-info">
                  <div className="admin-modal-icon-badge">
                    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                      <path d="M16 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"></path>
                      <circle cx="8.5" cy="7" r="4"></circle>
                      <line x1="20" y1="8" x2="20" y2="14"></line>
                      <line x1="23" y1="11" x2="17" y2="11"></line>
                    </svg>
                  </div>
                  <div>
                    <h2 className="admin-modal-title">Provision New User</h2>
                  </div>
                </div>
                <button
                  type="button"
                  className="admin-modal-close-btn"
                  onClick={() => setShowAddUserModal(false)}
                  title="Close dialog"
                >
                  &times;
                </button>
              </div>

              {addUserError && (
                <div className="alert-message error" style={{ margin: '1rem 1.5rem 0' }}>
                  <span>⚠️</span>
                  <span>{addUserError}</span>
                </div>
              )}

              <form onSubmit={handleCreateUser}>
                <div className="admin-modal-body">
                  <div className="admin-modal-field">
                    <label className="admin-modal-label" htmlFor="new-user-name">
                      Full Name <span className="required-star">*</span>
                    </label>
                    <input
                      id="new-user-name"
                      type="text"
                      className="admin-modal-input"
                      value={newName}
                      onChange={(e) => setNewName(e.target.value)}
                      placeholder="Enter full name"
                      required
                    />
                  </div>

                  <div className="admin-modal-field">
                    <label className="admin-modal-label" htmlFor="new-user-email">
                      Email <span className="required-star">*</span>
                    </label>
                    <input
                      id="new-user-email"
                      type="email"
                      className="admin-modal-input"
                      value={newEmail}
                      onChange={(e) => setNewEmail(e.target.value)}
                      placeholder="Enter email"
                      required
                    />
                  </div>

                  <div className="admin-modal-field">
                    <label className="admin-modal-label" htmlFor="new-user-password">
                      Initial Password <span className="required-star">*</span>
                    </label>
                    <input
                      id="new-user-password"
                      type="password"
                      className="admin-modal-input"
                      value={newPassword}
                      onChange={(e) => setNewPassword(e.target.value)}
                      placeholder="Minimum 8 characters"
                      minLength={8}
                      required
                    />
                  </div>

                  <div className="admin-modal-field" style={{ marginBottom: 0 }}>
                    <label className="admin-modal-label" htmlFor="new-user-role">
                      System Role <span className="required-star">*</span>
                    </label>
                    <select
                      id="new-user-role"
                      className="admin-modal-select"
                      value={newRole}
                      onChange={(e) => setNewRole(e.target.value)}
                    >
                      <option value="STUDENT">STUDENT — Lab Learner & Submissions</option>
                      <option value="TEACHER">TEACHER — Faculty & Rubric Evaluator</option>
                      <option value="ADMIN">ADMIN — Institutional System Controller</option>
                    </select>
                  </div>
                </div>

                <div className="admin-modal-footer">
                  <button
                    type="button"
                    className="admin-modal-btn-cancel"
                    onClick={() => setShowAddUserModal(false)}
                  >
                    Cancel
                  </button>
                  <button
                    type="submit"
                    className="admin-modal-btn-submit"
                    disabled={addUserLoading}
                  >
                    {addUserLoading ? (
                      <>
                        <span>⏳</span>
                        <span>Provisioning...</span>
                      </>
                    ) : (
                      <>
                        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round">
                          <polyline points="20 6 9 17 4 12"></polyline>
                        </svg>
                        <span>Create Account</span>
                      </>
                    )}
                  </button>
                </div>
              </form>
            </div>
          </div>
        )}
      </main>
    </div>
  );
}
