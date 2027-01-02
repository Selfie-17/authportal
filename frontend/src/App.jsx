import React, { Suspense, lazy } from 'react';
import { BrowserRouter, Routes, Route, Navigate, useLocation } from 'react-router-dom';
import ErrorBoundary from './components/ErrorBoundary';
import { authService } from './services/authService';
import './styles/index.css';
import './styles/auth.css';
import './styles/portal.css';
import './styles/student.css';
import './styles/faculty.css';
import './styles/admin-pages.css';

// Route-level code splitting: lazy load pages on demand
const LoginPage = lazy(() => import('./pages/LoginPage'));
const ForgotPasswordPage = lazy(() => import('./pages/ForgotPasswordPage'));
const ResetPasswordPage = lazy(() => import('./pages/ResetPasswordPage'));
const CseCareerCompassPage = lazy(() => import('./pages/CseCareerCompassPage'));
const CseCareerCompassAnalyticsPage = lazy(() => import('./pages/CseCareerCompassAnalyticsPage'));
const TeacherSubmissionsPage = lazy(() => import('./pages/TeacherSubmissionsPage'));
const TeacherFeedbackPage = lazy(() => import('./pages/TeacherFeedbackPage'));
const AdminDashboardPage = lazy(() => import('./pages/AdminDashboardPage'));
const StudentRosterPage = lazy(() => import('./pages/StudentRosterPage'));
const AdminAcademicsPage = lazy(() => import('./pages/AdminAcademicsPage'));
const FacultyAcademicsPage = lazy(() => import('./pages/FacultyAcademicsPage'));
const StudentAcademicsPage = lazy(() => import('./pages/StudentAcademicsPage'));
const SubmissionsOverviewPage = lazy(() => import('./pages/SubmissionsOverviewPage'));
const ProfilePage = lazy(() => import('./pages/ProfilePage'));
const EmailReportsPage = lazy(() => import('./pages/EmailReportsPage'));
const SendReportsPage = lazy(() => import('./pages/SendReportsPage'));
const EmailTestsPage = lazy(() => import('./pages/EmailTestsPage'));
const OAuthCallbackPage = lazy(() => import('./pages/OAuthCallbackPage'));
const GmailOAuthCallbackPage = lazy(() => import('./pages/GmailOAuthCallbackPage'));
const OnlineCompilerPage = lazy(() => import('./pages/OnlineCompilerPage'));
const AdminCodingAnalyticsPage = lazy(() => import('./pages/AdminCodingAnalyticsPage'));
const SelfLearningPage = lazy(() => import('./pages/SelfLearningPage'));

/**
 * Lightweight accessible page fallback during route transitions.
 */
function PageLoadingFallback() {
  return (
    <div
      style={{
        minHeight: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        backgroundColor: '#f8fafc',
      }}
      role="status"
      aria-live="polite"
    >
      <div style={{ textAlign: 'center', color: '#64748b' }}>
        <div style={{ fontSize: '1.75rem', marginBottom: '0.5rem' }}>⏳</div>
        <p style={{ fontSize: '0.9rem', fontWeight: 500, margin: 0 }}>Loading page...</p>
      </div>
    </div>
  );
}

/**
 * Route protection wrapper verifying JWT authentication and optional role access.
 */
function ProtectedRoute({ children, allowedRoles, staffLayout = 'staff-portal' }) {
  if (!authService.isAuthenticated()) {
    return <Navigate to="/login" replace />;
  }

  const user = authService.getAuthUser();
  if (allowedRoles && user?.role && !allowedRoles.includes(user.role)) {
    // If unauthorized for this specific view, redirect to their primary role page
    if (user.role === 'ADMIN') return <Navigate to="/admin" replace />;
    if (user.role === 'TEACHER') return <Navigate to="/teacher" replace />;
    return <Navigate to="/student/labs" replace />;
  }

  if (user?.role === 'ADMIN' && staffLayout) {
    return <div className={`admin-portal ${staffLayout}`}>{children}</div>;
  }
  if (user?.role === 'TEACHER') return <div className={staffLayout}>{children}</div>;
  return user?.role === 'STUDENT' ? <div className="student-portal">{children}</div> : children;
}

/**
 * Directs authenticated users to their corresponding dashboard upon visiting root.
 */
function RootRedirect() {
  if (!authService.isAuthenticated()) {
    return <Navigate to="/login" replace />;
  }
  const user = authService.getAuthUser();
  if (user?.role === 'ADMIN') return <Navigate to="/admin" replace />;
  if (user?.role === 'TEACHER') return <Navigate to="/teacher" replace />;
  return <Navigate to="/student/labs" replace />;
}

function PageErrors({ children }) {
  return <ErrorBoundary resetKey={useLocation().pathname}>{children}</ErrorBoundary>;
}

/**
 * Root Application component configuring client-side routing.
 */
export default function App() {
  return (
    <BrowserRouter>
      <PageErrors>
      <Suspense fallback={<PageLoadingFallback />}>
        <Routes>
          <Route path="/" element={<RootRedirect />} />
          <Route path="/login" element={<LoginPage />} />
          <Route path="/register" element={<Navigate to="/login" replace />} />
          <Route path="/forgot-password" element={<ForgotPasswordPage />} />
          <Route path="/reset-password" element={<ResetPasswordPage />} />
          <Route path="/oauth2/callback" element={<OAuthCallbackPage />} />

          {/* Student Portal (redirect legacy /student directly to Assigned Labs) */}
          <Route path="/student" element={<Navigate to="/" replace />} />
          <Route
            path="/cse-career-compass"
            element={
              <ProtectedRoute allowedRoles={['STUDENT', 'ADMIN']}>
                <CseCareerCompassPage />
              </ProtectedRoute>
            }
          />
          <Route
            path="/cse-career-compass/analytics"
            element={
              <ProtectedRoute allowedRoles={['ADMIN']}>
                <CseCareerCompassAnalyticsPage />
              </ProtectedRoute>
            }
          />

          {/* Teacher Portal */}
          <Route
            path="/teacher"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']} staffLayout="faculty-dashboard">
                <TeacherSubmissionsPage />
              </ProtectedRoute>
            }
          />

          {/* Student Feedback & PDF Review Page */}
          <Route
            path="/teacher/feedback"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']}>
                <TeacherFeedbackPage />
              </ProtectedRoute>
            }
          />

          {/* Reports by mail; older reports, ZIP files and the mail settings stand behind "more" */}
          <Route
            path="/email-reports"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']}>
                <SendReportsPage />
              </ProtectedRoute>
            }
          />
          <Route
            path="/email-reports/more"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']}>
                <EmailReportsPage />
              </ProtectedRoute>
            }
          />
          <Route path="/email_reports" element={<Navigate to="/email-reports" replace />} />

          {/* Email Testing Center */}
          <Route
            path="/email-tests"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']}>
                <EmailTestsPage />
              </ProtectedRoute>
            }
          />
          <Route path="/email_tests" element={<Navigate to="/email-tests" replace />} />
          <Route path="/oauth/gmail-callback" element={<GmailOAuthCallbackPage />} />

          {/* Admin Console */}
          <Route
            path="/admin"
            element={
              <ProtectedRoute allowedRoles={['ADMIN']} staffLayout={null}>
                <AdminDashboardPage />
              </ProtectedRoute>
            }
          />

          <Route
            path="/admin/students"
            element={
              <ProtectedRoute allowedRoles={['ADMIN']}>
                <StudentRosterPage />
              </ProtectedRoute>
            }
          />

          {/* User Profile */}
          <Route
            path="/profile"
            element={
              <ProtectedRoute>
                <ProfilePage />
              </ProtectedRoute>
            }
          />

          {/* Catch-all fallback */}
          <Route
            path="/submissions"
            element={
              <ProtectedRoute allowedRoles={['TEACHER', 'ADMIN']}>
                <SubmissionsOverviewPage />
              </ProtectedRoute>
            }
          />
          <Route path="/admin/academics" element={<ProtectedRoute allowedRoles={['ADMIN']}><AdminAcademicsPage /></ProtectedRoute>} />
          <Route path="/admin/coding-analytics" element={<ProtectedRoute allowedRoles={['ADMIN']}><AdminCodingAnalyticsPage /></ProtectedRoute>} />
          <Route path="/compiler" element={<ProtectedRoute allowedRoles={['STUDENT', 'TEACHER', 'ADMIN']}><OnlineCompilerPage /></ProtectedRoute>} />
          <Route path="/teacher/labs" element={<ProtectedRoute allowedRoles={['TEACHER']}><FacultyAcademicsPage /></ProtectedRoute>} />
          <Route path="/teacher/labs/:labId" element={<ProtectedRoute allowedRoles={['TEACHER']}><FacultyAcademicsPage /></ProtectedRoute>} />
          <Route path="/teacher/labs/:labId/weeks/:weekId" element={<ProtectedRoute allowedRoles={['TEACHER']}><FacultyAcademicsPage /></ProtectedRoute>} />
          <Route path="/student/labs" element={<ProtectedRoute allowedRoles={['STUDENT']}><StudentAcademicsPage /></ProtectedRoute>} />
          <Route path="/student/labs/:labId" element={<ProtectedRoute allowedRoles={['STUDENT']}><StudentAcademicsPage /></ProtectedRoute>} />
          <Route path="/student/labs/:labId/weeks/:weekId" element={<ProtectedRoute allowedRoles={['STUDENT']}><StudentAcademicsPage /></ProtectedRoute>} />
          <Route path="/student/self-learning" element={<ProtectedRoute allowedRoles={['STUDENT', 'TEACHER', 'ADMIN']}><SelfLearningPage /></ProtectedRoute>} />
          <Route path="/student/self-learning/:courseId" element={<ProtectedRoute allowedRoles={['STUDENT', 'TEACHER', 'ADMIN']}><SelfLearningPage /></ProtectedRoute>} />
          <Route path="/student/self-learning/:courseId/:topicNumber" element={<ProtectedRoute allowedRoles={['STUDENT', 'TEACHER', 'ADMIN']}><SelfLearningPage /></ProtectedRoute>} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </Suspense>
      </PageErrors>
    </BrowserRouter>
  );
}
