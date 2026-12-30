import React from 'react';
import WeekScoreCell from './WeekScoreCell';
import ExpandedWeekReport, { LabMarkReport } from './ExpandedWeekReport';
import LabWeekCard from './LabWeekCard';
import ProfileAvatar from '../ProfileAvatar';
import { yearCode } from '../../utils/studentDataHelper';
import { formatSectionLabel } from '../academics/AcademicUI';

// Palette of clean modern avatar background colors
const AVATAR_COLORS = [
  '#3b82f6', // blue
  '#8b5cf6', // purple
  '#10b981', // emerald
  '#f97316', // orange
  '#a855f7', // violet
  '#06b6d4', // cyan
  '#ec4899', // pink
  '#6366f1', // indigo
];

/**
 * Renders an individual student row within the common Week 1–12 table,
 * plus an inline detail row when a week score is clicked or expanded.
 */
function StudentScoreRow({
  rowIndex,
  row,
  studentMeta = {},
  expandedWeek,
  onToggleWeek,
  onViewReport,
  onDeleteReport,
  providerFilter = 'all',
}) {
  const studentId = (row.studentId || '').toUpperCase();
  const evaluations = row.evaluations || {};
  const moreEvaluations = row.moreEvaluations || {};
  const labMarks = row.labMarks || {};
  const aiReports = row.aiReports || {};

  // 1. Primary: Student ID
  // 2. Secondary: Clean Student Name (strip duplicated studentId prefix if present)
  const rawName = studentMeta.name || row.studentName || '';
  let cleanName = rawName;
  if (studentId && cleanName) {
    cleanName = cleanName.replace(new RegExp('^' + studentId + '[-_\\s:]*', 'i'), '').trim();
  }
  const studentName = cleanName || rawName || (studentMeta.email ? studentMeta.email.split('@')[0] : studentId);

  // 3. Tertiary: Branch, Academic Year and Section exactly as stored. What is not stored is not shown.
  const academicTag = [row.branch, yearCode(row.year), formatSectionLabel(row.section, row.branch)].filter(Boolean).join(' • ');

  const colorIndex = Math.abs(studentId.split('').reduce((acc, char) => acc + char.charCodeAt(0), 0)) % AVATAR_COLORS.length;
  const avatarBg = AVATAR_COLORS[colorIndex];

  // List of all evaluated week keys for this student
  const evaluatedWeeks = Array.from({ length: 12 }, (_, i) => `Week ${i + 1}`).filter(
    (w) => !!evaluations[w] || !!labMarks[w] || !!aiReports[w]
  );

  const isAnyExpanded = !!expandedWeek;

  // Week-aware Action Chevron handler:
  // 1. If a week is currently expanded: collapse it.
  // 2. If evaluated weeks exist: expand the first available evaluated week.
  // 3. If no evaluations exist yet: open the friendly unavailable-report view.
  const handleActionClick = () => {
    if (isAnyExpanded) {
      onToggleWeek(studentId, expandedWeek); // collapse
    } else if (evaluatedWeeks.length > 0) {
      onToggleWeek(studentId, evaluatedWeeks[0]); // expand first evaluated week
    } else if (onViewReport) {
      onViewReport({ studentId, unavailable: true });
    }
  };

  const handleToggleCell = React.useCallback((targetWeek) => {
    onToggleWeek(studentId, targetWeek);
  }, [onToggleWeek, studentId]);

  const activeEvaluations = expandedWeek ? [evaluations[expandedWeek], ...(moreEvaluations[expandedWeek] || [])].filter(Boolean) : [];
  const activeLabs = (expandedWeek && labMarks[expandedWeek]) || [];
  const activeAi = (expandedWeek && aiReports[expandedWeek]) || [];
  const viewLab = ({ workId, week, subject }) => onViewReport({ studentId, week, lab: { workId, subject, section: formatSectionLabel(row.section, row.branch) } });

  return (
    <>
      <tr className={`student-score-tr ${isAnyExpanded ? 'has-expanded-week' : ''}`}>
        {/* 1. Row Index */}
        <td className="row-index-td">{rowIndex}</td>

        {/* 2. Student Identity: Compact Avatar + [ID, Name, Academic Tag] */}
        <td className="student-info-td">
          <div className="student-profile-cell">
            <ProfileAvatar source={studentMeta.profilePicture || row.profilePicture} name={studentName}
              className="student-avatar-wrapper student-avatar-badge" style={{ backgroundColor: avatarBg }} />
            <div className="student-profile-details">
              <div className="student-id-text">{studentId}</div>
              <div className="student-name-text" title={studentName}>
                {studentName}
              </div>
              <div className="student-academic-text">{academicTag}</div>
            </div>
          </div>
        </td>

        {/* 3. Weeks 1 to 12 Columns */}
        {Array.from({ length: 12 }, (_, i) => {
          const weekName = `Week ${i + 1}`;
          const ev = evaluations[weekName];
          const isActive = expandedWeek === weekName;

          return (
            <WeekScoreCell
              key={weekName}
              weekName={weekName}
              evaluation={ev}
              more={moreEvaluations[weekName]}
              labs={labMarks[weekName]}
              ai={aiReports[weekName]}
              isActive={isActive}
              onToggleWeek={handleToggleCell}
              providerFilter={providerFilter}
            />
          );
        })}

        {/* 4. Action Chevron Column */}
        <td className="action-col-td">
          <button
            type="button"
            className={`btn-row-chevron ${isAnyExpanded ? 'open' : ''}`}
            onClick={handleActionClick}
            title={
              evaluatedWeeks.length === 0
                ? 'View report status'
                : isAnyExpanded
                ? 'Collapse student week report'
                : 'Expand student week report'
            }
            aria-expanded={isAnyExpanded}
            aria-label={isAnyExpanded ? 'Collapse student week report' : 'Expand student week report'}
          >
            {isAnyExpanded ? (
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <polyline points="18 15 12 9 6 15" />
              </svg>
            ) : (
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <polyline points="6 9 12 15 18 9" />
              </svg>
            )}
          </button>
        </td>
      </tr>

      {/* Inline Expanded Detail Row */}
      {isAnyExpanded && activeEvaluations.length + activeLabs.length + activeAi.length > 0 && (
        <tr className="expanded-detail-tr">
          <td colSpan={15} className="expanded-detail-td">
            {activeEvaluations.map((evaluation) => (
              <ExpandedWeekReport
                key={evaluation.courseId ?? 'none'}
                studentId={studentId}
                weekName={expandedWeek}
                evaluation={evaluation}
                onViewReport={onViewReport}
                onDeleteReport={onDeleteReport}
              />
            ))}
            {activeLabs.map((mark) => <LabMarkReport key={mark.handinId} mark={{ ...mark, studentId }} onView={() => viewLab(mark)} />)}
            {activeAi.map((item) => (
              <LabWeekCard key={item.workId} workId={item.workId} studentId={studentId} week={item.week} subject={item.subject} onView={() => viewLab(item)} />
            ))}
          </td>
        </tr>
      )}
    </>
  );
}

export default React.memo(StudentScoreRow);
