import React from 'react';
import { COURSES } from '../../data/selfLearningCourses';

export default function CourseOutlineSidebar({
  courseId,
  currentTopicNumber,
  progressTopics = [],
  collapsed,
  mobileOpen,
  onToggleCollapse,
  onCloseMobile,
  onSelectTopic,
}) {
  const course = COURSES.find((c) => c.id === courseId);
  if (!course) return null;

  const completedSet = new Set(
    progressTopics
      .filter((row) => row.courseId === courseId && row.completed)
      .map((row) => Number(row.topicNumber)),
  );

  const total = course.t.length;
  const completedCount = course.t.filter((_, idx) => completedSet.has(idx + 1)).length;
  const pct = total > 0 ? Math.round((completedCount / total) * 100) : 0;

  return (
    <>
      {mobileOpen && (
        <div
          className="sl-outline-backdrop"
          onClick={onCloseMobile}
          aria-hidden="true"
        />
      )}
      <aside
        className={`sl-outline-sidebar ${collapsed ? 'collapsed' : ''} ${mobileOpen ? 'mobile-open' : ''}`}
        aria-label={course.name}
      >
        <div className="sl-outline-header">
          {!collapsed && <h3 className="sl-outline-course-heading">{course.name}</h3>}
          <button
            type="button"
            className="sl-outline-collapse-btn"
            onClick={mobileOpen ? onCloseMobile : onToggleCollapse}
            title={collapsed ? 'Expand course outline' : 'Collapse course outline'}
            aria-label={collapsed ? 'Expand course outline' : 'Collapse course outline'}
          >
            {collapsed ? '›' : '×'}
          </button>
        </div>

        {!collapsed && (
          <>
            <nav className="sl-outline-list">
              {course.t.map((title, idx) => {
                const num = idx + 1;
                const isCurrent = num === Number(currentTopicNumber);
                const isDone = completedSet.has(num);

                return (
                  <button
                    key={num}
                    type="button"
                    className={`sl-outline-item ${isCurrent ? 'current' : ''} ${isDone ? 'done' : ''}`}
                    onClick={() => {
                      onSelectTopic(courseId, num);
                      onCloseMobile?.();
                    }}
                    aria-current={isCurrent ? 'page' : undefined}
                  >
                    <i className="sl-outline-num">{num}</i>
                    <span className="sl-outline-item-title">{title}</span>
                    {isDone && <span className="sl-outline-check" aria-label="Completed">✓</span>}
                  </button>
                );
              })}
            </nav>

            <div className="sl-outline-footer">
              <div className="sl-outline-progress-text">
                {completedCount} of {total} topics completed ({pct}%)
              </div>
              <div className="sl-progress-track" aria-hidden="true">
                <div className="sl-progress-fill" style={{ width: `${pct}%` }} />
              </div>
            </div>
          </>
        )}
      </aside>
    </>
  );
}
