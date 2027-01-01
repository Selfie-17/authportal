import React, { lazy, Suspense, useState, useEffect, useMemo, useRef } from 'react';
import Navbar from '../components/Navbar';
import ReportFilters from '../components/teacher/ReportFilters';
import StudentScoreTable from '../components/teacher/StudentScoreTable';
import WaitingDrafts from '../components/teacher/WaitingDrafts';
import { evaluationService } from '../services/evaluationService';
import { yearCode } from '../utils/studentDataHelper';
import { formatSectionLabel } from '../components/academics/AcademicUI';
import { EVALUATION_STATES, matchesEvaluation } from '../utils/evaluationStatus';
import { useBackgroundTick } from '../utils/useBackgroundTick';
import '../styles/portal.css';

const TeacherReportView = lazy(() => import('../components/TeacherReportView'));
const LabReportView = lazy(() => import('../components/teacher/LabReportView'));

export default function TeacherSubmissionsPage() {
  // Selected report for single-student full report viewer (TeacherReportView)
  const [selectedReport, setSelectedReport] = useState(null);

  // ==============================================================================
  // Evaluation Table State
  // ==============================================================================
  const [gridData, setGridData] = useState({ weeks: [], rows: [], totalStudents: 0, semesters: [1, 2], sessionYears: [] });
  const [gridLoading, setGridLoading] = useState(false);
  const [providerFilter] = useState('all');
  const [pageAlert, setPageAlert] = useState(null);
  const [selectedSemester, setSelectedSemester] = useState(null);
  const [selectedSessionYear, setSelectedSessionYear] = useState(null);
  const [selectedCourseId, setSelectedCourseId] = useState('ALL');

  const studentMetaMap = useMemo(() => Object.fromEntries((gridData.rows || []).filter((row) => row.studentId).map((row) => [
    row.studentId.toUpperCase(),
    { name: row.studentName, profilePicture: row.profilePicture, branch: row.branch, year: row.year, section: row.section },
  ])), [gridData.rows]);

  const [filterBranch, setFilterBranch] = useState('ALL');
  const [filterEngineering, setFilterEngineering] = useState('ALL');
  const [filterSection, setFilterSection] = useState('ALL');
  const [filterSearch, setFilterSearch] = useState('');
  const [filterEvaluation, setFilterEvaluation] = useState('EVALUATED');
  const [pageSize, setPageSize] = useState(0); // Zero keeps the full assigned roster visible.
  const [page, setPage] = useState(1);

  const activeSemester = selectedSemester ?? gridData.selectedSemester ?? null;
  const activeSessionYear = selectedSessionYear ?? gridData.selectedSessionYear ?? null;
  const subjectOptions = gridData.subjects || [];

  useEffect(() => {
    loadGrid(false, null, null, null);
  }, []);

  const loadRef = useRef(0);

  // Classes, students and marks change while the page is open. The long list of an administrator is read less often.
  const tick = useBackgroundTick(gridData.teacherScoped ? 60_000 : 300_000);
  useEffect(() => {
    if (tick > 0 && !selectedReport && !gridLoading) loadGrid(true, undefined, undefined, undefined, true);
  }, [tick]);

  const loadGrid = async (
    forceRefresh = false,
    targetSemester = selectedSemester,
    targetSessionYear = selectedSessionYear,
    targetCourseId = selectedCourseId !== 'ALL' ? Number(selectedCourseId) : null,
    quiet = false, // in the background: the table stays, and a fault waits for the next time
  ) => {
    const normalizedCourseId = targetCourseId != null && !Number.isNaN(targetCourseId) ? targetCourseId : null;
    const cacheKey = targetSemester != null || targetSessionYear != null || normalizedCourseId != null
      ? `${targetSemester ?? 'def'}:${targetSessionYear ?? 'def'}:${normalizedCourseId ?? 'all'}`
      : null;
    const load = ++loadRef.current;
    const cached = forceRefresh ? null : evaluationService.gridCache.get(cacheKey);
    if (cached) {
      setGridData(cached);
      if (targetSemester == null && cached.selectedSemester != null) {
        setSelectedSemester(cached.selectedSemester);
      }
      if (targetSessionYear == null && cached.selectedSessionYear != null) {
        setSelectedSessionYear(cached.selectedSessionYear);
      }
    } else if (!quiet) {
      setGridLoading(true);
    }
    try {
      // A remembered table is shown at once, but it is always read again: classes may have been assigned meanwhile.
      const data = await evaluationService.getGrid(true, targetSemester, targetSessionYear, normalizedCourseId);
      if (load !== loadRef.current) return; // another selection was made meanwhile
      setGridData(data);
      if (targetSemester == null && data?.selectedSemester != null) {
        setSelectedSemester(data.selectedSemester);
      }
      if (targetSessionYear == null && data?.selectedSessionYear != null) {
        setSelectedSessionYear(data.selectedSessionYear);
      }
      if (normalizedCourseId == null && data?.teacherScoped && Array.isArray(data?.subjects) && data.subjects.length === 1) {
        setSelectedCourseId(String(data.subjects[0].courseId));
      }
    } catch (err) {
      if (load !== loadRef.current) return;
      if (err.status === 403 && normalizedCourseId != null) {
        // This lab is no longer assigned to the teacher.
        setSelectedCourseId('ALL');
        loadGrid(true, targetSemester, targetSessionYear, null);
        return;
      }
      if (quiet) return;
      console.error('Failed to load evaluation grid:', err);
      // Rows of the previous selection must not stand under the new one.
      if (!cached && !forceRefresh) setGridData((prev) => ({ ...prev, weeks: [], rows: [], totalStudents: 0 }));
      setPageAlert({ type: 'error', message: err.message || 'Failed to load evaluation grid.' });
    } finally {
      if (load === loadRef.current) setGridLoading(false);
    }
  };

  const handleSemesterChange = (nextSem) => {
    setSelectedReport(null);
    setSelectedSemester(nextSem);
    setSelectedCourseId('ALL');
    setFilterBranch('ALL');
    setFilterEngineering('ALL');
    setFilterSection('ALL');
    loadGrid(false, nextSem, activeSessionYear, null);
  };

  const handleSessionYearChange = (nextSessionYear) => {
    setSelectedReport(null);
    setSelectedSessionYear(nextSessionYear);
    setSelectedCourseId('ALL');
    setFilterBranch('ALL');
    setFilterEngineering('ALL');
    setFilterSection('ALL');
    loadGrid(false, activeSemester, nextSessionYear, null);
  };

  const handleCourseChange = (nextCourseVal) => {
    setSelectedReport(null);
    setSelectedCourseId(nextCourseVal);
    setFilterBranch('ALL');
    setFilterEngineering('ALL');
    setFilterSection('ALL');
    const numericId = nextCourseVal && nextCourseVal !== 'ALL' ? Number(nextCourseVal) : null;
    loadGrid(false, activeSemester, activeSessionYear, numericId);
  };

  const handleFeedbackUpdated = (courseId, sId, w, reviewed, text, scoreInfo) => {
    // Extract formatted and numeric score safely
    let formattedScore;
    let numericScore;

    if (scoreInfo && typeof scoreInfo === 'object') {
      formattedScore = scoreInfo.formattedScore;
      numericScore = scoreInfo.numericScore;
    } else if (typeof scoreInfo === 'string') {
      formattedScore = scoreInfo;
      numericScore = parseFloat(scoreInfo);
    } else if (typeof scoreInfo === 'number') {
      numericScore = scoreInfo;
      formattedScore = `${scoreInfo} / 10`;
    }

    // In-place update in gridData to reflect immediate review status and marks change without full refetch
    setGridData((prev) => {
      const updatedRows = (prev.rows || []).map((row) => {
        if (row.studentId === sId && row.evaluations?.[w]) {
          // Only the subject whose report was changed.
          const update = (currentEval) => ((currentEval.courseId ?? null) !== (courseId ?? null) ? currentEval : {
            ...currentEval,
            reviewed: reviewed !== undefined ? reviewed : currentEval.reviewed,
            feedbackText: text !== undefined ? text : currentEval.feedbackText,
            finalScore: formattedScore || currentEval.finalScore,
            numericScore: numericScore !== undefined && !isNaN(numericScore) ? numericScore : currentEval.numericScore,
            totalScore: (scoreInfo && scoreInfo.totalScore) || currentEval.totalScore,
            objectiveScore: (scoreInfo && scoreInfo.objectiveScore) || currentEval.objectiveScore,
            problemUnderstandingScore: (scoreInfo && scoreInfo.problemUnderstandingScore) || currentEval.problemUnderstandingScore,
            logicScore: (scoreInfo && scoreInfo.logicScore) || currentEval.logicScore,
            variablesScore: (scoreInfo && scoreInfo.variablesScore) || currentEval.variablesScore,
            observationScore: (scoreInfo && scoreInfo.observationScore) || currentEval.observationScore,
          });
          const more = row.moreEvaluations?.[w];
          return {
            ...row,
            evaluations: { ...row.evaluations, [w]: update(row.evaluations[w]) },
            ...(more && { moreEvaluations: { ...row.moreEvaluations, [w]: more.map(update) } }),
          };
        }
        return row;
      });
      return { ...prev, rows: updatedRows };
    });
  };

  // The chosen subject, or the subject of the opened record.
  const reportCourseId = (courseId) => (selectedCourseId !== 'ALL' ? Number(selectedCourseId) : courseId ?? null);

  /**
   * Deletes a student's evaluation report for a given week.
   * Prompts for confirmation, calls backend API, shows notification, and refreshes the grid.
   */
  const handleDeleteReport = async ({ studentId, week, courseId }) => {
    const semLabel = activeSemester ? ` (Semester ${activeSemester})` : '';
    const confirmDelete = window.confirm(
      `Are you sure you want to delete the ${week}${semLabel} evaluation report for student ${studentId}?\n\nThis action cannot be undone.`
    );
    if (!confirmDelete) return;

    try {
      setGridLoading(true);
      await evaluationService.deleteStudentReport(studentId, week, null, activeSemester, activeSessionYear, reportCourseId(courseId));
      setPageAlert({
        type: 'success',
        message: `Successfully deleted ${week}${semLabel} evaluation report for ${studentId}.`,
      });
      await loadGrid(true, activeSemester);
    } catch (err) {
      console.error('Failed to delete report:', err);
      setPageAlert({
        type: 'error',
        message: err.message || `Failed to delete ${week} report for ${studentId}.`,
      });
    } finally {
      setGridLoading(false);
    }
  };

  const handleReportDeletedFromView = ({ studentId, week }) => {
    const semLabel = activeSemester ? ` (Semester ${activeSemester})` : '';
    setSelectedReport(null);
    setPageAlert({
      type: 'success',
      message: `Successfully deleted ${week}${semLabel} evaluation report for ${studentId}.`,
    });
    loadGrid(true, activeSemester);
  };

  // Exactly what the portal stores for this student's class.
  const resolveRowCohort = (row) => ({
    branch: (row.branch || '').trim(),
    year: yearCode(row.year),
    section: formatSectionLabel(row.section, row.branch),
  });

  // Dynamic cascading filter options derived strictly from rows with students
  const { branchOptions, yearOptions, sectionOptions } = useMemo(() => {
    const rows = gridData.rows || [];
    const branches = new Set();
    const years = new Set();
    const sections = new Set();
    const yearOrder = ['E1', 'E2', 'E3', 'E4', 'PG1', 'PG2'];

    rows.forEach((row) => {
      const cohort = resolveRowCohort(row);
      if (cohort.branch) branches.add(cohort.branch);
      if (filterBranch === 'ALL' || cohort.branch === filterBranch) {
        if (cohort.year) years.add(cohort.year);
        if (filterEngineering === 'ALL' || cohort.year === filterEngineering) {
          if (cohort.section) sections.add(cohort.section);
        }
      }
    });

    const sortedYears = [...years].sort((a, b) => {
      const ia = yearOrder.indexOf(a);
      const ib = yearOrder.indexOf(b);
      if (ia !== -1 && ib !== -1) return ia - ib;
      if (ia !== -1) return -1;
      if (ib !== -1) return 1;
      return a.localeCompare(b, undefined, { numeric: true });
    });

    const sortedSections = [...sections].sort((a, b) =>
      String(a).localeCompare(String(b), undefined, { numeric: true })
    );

    return {
      branchOptions: [...branches].sort((a, b) => a.localeCompare(b)),
      yearOptions: sortedYears,
      sectionOptions: sortedSections,
    };
  }, [gridData.rows, studentMetaMap, filterBranch, filterEngineering]);

  // ----------------------------------------------------------------------------
  // Multi-Filter Combined Logic
  // ----------------------------------------------------------------------------
  const classRows = useMemo(() => {
    if (!gridData.rows) return [];

    return gridData.rows.filter((row) => {
      const sId = (row.studentId || '').toUpperCase();
      const meta = studentMetaMap[sId] || {};
      const cohort = resolveRowCohort(row);

      if (filterBranch !== 'ALL' && cohort.branch !== filterBranch) {
        return false;
      }

      if (filterEngineering !== 'ALL' && cohort.year !== filterEngineering) {
        return false;
      }

      if (filterSection !== 'ALL' && cohort.section !== filterSection) {
        return false;
      }

      if (filterSearch.trim()) {
        const q = filterSearch.trim().toLowerCase();
        const idMatch = sId.toLowerCase().includes(q);
        const nameMatch = (meta.name || row.studentName || '').toLowerCase().includes(q);
        if (!idMatch && !nameMatch) return false;
      }

      return true;
    });
  }, [gridData.rows, studentMetaMap, filterBranch, filterEngineering, filterSection, filterSearch]);

  // The evaluation filter comes last, so each of its choices can say how many students it would show.
  const evaluationOptions = useMemo(() => EVALUATION_STATES.map(([value, label]) => (
    { value, label, count: classRows.filter((row) => matchesEvaluation(row, value)).length })), [classRows]);
  const filteredRows = useMemo(() => classRows.filter((row) => matchesEvaluation(row, filterEvaluation)), [classRows, filterEvaluation]);

  const handleClearFilters = () => {
    const resetCourse = gridData.teacherScoped && subjectOptions.length === 1
      ? String(subjectOptions[0].courseId)
      : 'ALL';
    setSelectedCourseId(resetCourse);
    setFilterBranch('ALL');
    setFilterEngineering('ALL');
    setFilterSection('ALL');
    setFilterSearch('');
    setFilterEvaluation('EVALUATED');
    loadGrid(false, activeSemester, activeSessionYear, resetCourse === 'ALL' ? null : Number(resetCourse));
  };

  // Paginate the filtered roster, including students without any evaluations.
  const currentPage = pageSize ? Math.min(page, Math.max(1, Math.ceil(filteredRows.length / pageSize))) : 1;
  useEffect(() => {
    setPage(1);
  }, [activeSessionYear, activeSemester, selectedCourseId, filterBranch, filterEngineering, filterSection, filterSearch, filterEvaluation, pageSize]);

  // ----------------------------------------------------------------------------
  // If Single Student Detailed Report is selected, render TeacherReportView
  // ----------------------------------------------------------------------------
  if (selectedReport) {
    return (
      <div className={`portal-layout${selectedReport.lab ? ' viewer-page' : ''}`}>
        <Navbar />
        <main className="portal-container">
          <Suspense fallback={<p role="status">Loading student report…</p>}>
            {selectedReport.lab ? <LabReportView
              {...selectedReport.lab}
              studentId={selectedReport.studentId}
              week={selectedReport.week}
              onBack={() => setSelectedReport(null)}
              onDecided={() => loadGrid(true, undefined, undefined, undefined, true)}
            /> : <TeacherReportView
              studentId={selectedReport.studentId}
              week={selectedReport.week}
              semester={activeSemester}
              sessionYear={activeSessionYear}
              courseId={reportCourseId(selectedReport.courseId)}
              initialProvider={selectedReport.provider}
              unavailable={Boolean(selectedReport.unavailable)}
              onBack={() => setSelectedReport(null)}
              onFeedbackUpdated={(...change) => handleFeedbackUpdated(selectedReport.courseId, ...change)}
              onReportDeleted={handleReportDeletedFromView}
            />}
          </Suspense>
        </main>
      </div>
    );
  }

  return (
    <div className="portal-layout">
      <Navbar />

      <main className="portal-container teacher-eval-page">
        {/* Page Notification / Alert */}
        {pageAlert && (
          <div className={`alert-message ${pageAlert.type}`} style={{ marginBottom: '1.25rem' }}>
            <span>{pageAlert.type === 'success' ? '✅' : '⚠️'}</span>
            <div>{pageAlert.message}</div>
            <button
              type="button"
              onClick={() => setPageAlert(null)}
              style={{ background: 'none', border: 'none', color: 'inherit', marginLeft: 'auto', cursor: 'pointer' }}
            >
              ×
            </button>
          </div>
        )}

        <WaitingDrafts />

        {/* Observation Reports — Filter and Table */}
        <ReportFilters
          sessionYear={activeSessionYear}
          setSessionYear={handleSessionYearChange}
          sessionOptions={gridData.sessionYears || []}
          semester={activeSemester}
          setSemester={handleSemesterChange}
          semesterOptions={gridData.semesters?.length ? gridData.semesters : [1, 2]}
          courseId={selectedCourseId}
          setCourseId={handleCourseChange}
          subjectOptions={subjectOptions}
          teacherScoped={Boolean(gridData.teacherScoped)}
          branch={filterBranch}
          setBranch={(nextBranch) => {
            setFilterBranch(nextBranch);
            setFilterEngineering('ALL');
            setFilterSection('ALL');
          }}
          branchOptions={branchOptions}
          engineering={filterEngineering}
          setEngineering={(nextEng) => {
            setFilterEngineering(nextEng);
            setFilterSection('ALL');
          }}
          yearOptions={yearOptions}
          section={filterSection}
          setSection={setFilterSection}
          sectionOptions={sectionOptions}
          searchQuery={filterSearch}
          setSearchQuery={setFilterSearch}
          onSearchSubmit={(e) => e.preventDefault()}
          evaluation={filterEvaluation}
          setEvaluation={setFilterEvaluation}
          evaluationOptions={evaluationOptions}
          totalCount={gridData.rows ? gridData.rows.length : 0}
          filteredCount={filteredRows.length}
          onClear={handleClearFilters}
          pageSize={pageSize}
          onPageSizeChange={setPageSize}
        />

        {/* Main Content Area: Loading / Empty / Common Score Table */}
        {gridLoading ? (
          <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
            <div className="spinner" style={{ margin: '0 auto 1rem' }} />
            <h3 style={{ color: '#0f172a' }}>Loading Student Evaluations...</h3>
            <p style={{ color: '#64748b' }}>Retrieving student evaluations and teacher feedback.</p>
          </div>
        ) : (!gridData.rows || gridData.rows.length === 0) ? (
          pageAlert?.type === 'error' ? (
            <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
              <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>⚠️</div>
              <h3 style={{ color: '#ef4444', marginBottom: '0.5rem' }}>Unable to Load Student List</h3>
              <p style={{ color: '#64748b', maxWidth: '520px', margin: '0 auto 1.25rem', lineHeight: '1.5' }}>
                {pageAlert.message}
              </p>
              <button type="button" className="btn-primary" onClick={() => loadGrid(true, activeSemester)}>
                Retry
              </button>
            </div>
          ) : gridData.teacherScoped && gridData.assignedClassCount === 0 ? (
            <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
              <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>📋</div>
              <h3 style={{ color: '#0f172a', marginBottom: '0.5rem' }}>
                No Classes Assigned{activeSemester ? ` for Semester ${activeSemester}` : ''}
              </h3>
              <p style={{ color: '#64748b', maxWidth: '520px', margin: '0 auto', lineHeight: '1.5' }}>
                No classes are assigned to your account for Semester {activeSemester}.
              </p>
            </div>
          ) : gridData.teacherScoped && gridData.assignedStudentCount === 0 ? (
            <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
              <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>👥</div>
              <h3 style={{ color: '#0f172a', marginBottom: '0.5rem' }}>
                No Enrolled Students{activeSemester ? ` for Semester ${activeSemester}` : ''}
              </h3>
              <p style={{ color: '#64748b', maxWidth: '520px', margin: '0 auto', lineHeight: '1.5' }}>
                Your assigned classes do not have any enrolled students for Semester {activeSemester} yet.
              </p>
            </div>
          ) : (
            <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
              <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>📋</div>
              <h3 style={{ color: '#0f172a', marginBottom: '0.5rem' }}>
                No Evaluations Uploaded Yet{activeSemester ? ` for Semester ${activeSemester}` : ''}
              </h3>
              <p style={{ color: '#64748b', maxWidth: '520px', margin: '0 auto', lineHeight: '1.5' }}>
                No evaluation reports have been uploaded for {activeSemester ? `Semester ${activeSemester}` : 'this semester'} yet. Evaluation records will appear once an administrator uploads evaluation JSON batches in the Administrator Console.
              </p>
            </div>
          )
        ) : classRows.length > 0 && filteredRows.length === 0 ? (
          <div className="portal-card evaluation-empty" role="status">
            <h3>No student here is “{EVALUATION_STATES.find(([value]) => value === filterEvaluation)[1]}”</h3>
            <p>{classRows.length} {classRows.length === 1 ? 'student matches' : 'students match'} the other filters.</p>
            <button type="button" className="btn-secondary" onClick={() => setFilterEvaluation('ALL')}>Show all students</button>
          </div>
        ) : (
          /* ONE Common Week 1 to Week 12 Table with Inline Expansion */
          <StudentScoreTable
            students={filteredRows}
            pageSize={pageSize}
            currentPage={currentPage}
            onPageChange={setPage}
            studentMetaMap={studentMetaMap}
            onViewReport={setSelectedReport}
            onDeleteReport={handleDeleteReport}
            providerFilter={providerFilter}
          />
        )}
      </main>
    </div>
  );
}
