import React from 'react';
import MathText from '../../utils/mathRenderer';

/*
 * The frame of the report viewer. The reports of both evaluation systems are shown inside it, so they look and work the
 * same: TeacherReportView fills it with the older reports, LabReportView with the reports of lab submissions.
 */

/** The way back and one line of badges. */
export function ReportHeader({ onBack, studentId, week, section, children }) {
  return (
    <div className="report-header-bar">
      <button type="button" className="btn-secondary" onClick={onBack}>
        ← Back to Evaluation Table
      </button>

      <div className="report-badge-group">
        <span className="student-badge">Student ID: <strong>{studentId}</strong></span>
        <span className="week-badge">{week}</span>
        {section && <span className="section-badge">{section}</span>}
        {children}
      </div>
    </div>
  );
}

/** Evaluation Report or Side-by-Side. The children stand at the right end of the bar. */
export function ReportTabs({ active, onSelect, sideBySideTitle, children }) {
  return (
    <div className="report-tabs-and-switcher-bar">
      <div className="report-nav-tabs" role="tablist">
        <button
          type="button"
          className={`report-nav-tab ${active === 'evaluation' ? 'active' : ''}`}
          onClick={() => onSelect('evaluation')}
        >
          <span>📊 Evaluation Report</span>
        </button>
        <button
          type="button"
          className={`report-nav-tab ${active === 'side-by-side' ? 'active' : ''}`}
          onClick={() => onSelect('side-by-side')}
          title={sideBySideTitle}
        >
          <span>◫ Side-by-Side</span>
        </button>
      </div>
      {children}
    </div>
  );
}

/** Which report is shown: items = [{ key, label, title }]. */
export function ReportSelector({ items, current, onSelect, disabled = false }) {
  return (
    <div className="report-select-model-group">
      <span className="report-select-model-label">Select Report:</span>
      <div className="report-select-model-pills">
        {items.map(({ key, label, title }) => (
          <button
            key={key}
            type="button"
            className={`model-select-pill-btn ${current === key ? 'active' : ''}`}
            onClick={() => onSelect(key)}
            disabled={disabled}
            title={title}
          >
            <span>{label}</span>
          </button>
        ))}
      </div>
    </div>
  );
}

/** The head of one half of the side-by-side view: items = [{ key, label, title, disabled }]. */
export function PaneHeader({ icon, title, items, current, onSelect, children }) {
  return (
    <div className="side-by-side-pane-header">
      <div className="side-by-side-pane-title"><span>{icon}</span> {title}</div>
      <div className="side-by-side-pane-toggle-pills" role="tablist">
        {items.map((item) => (
          <button
            key={item.key}
            type="button"
            className={`pane-toggle-pill ${current === item.key ? 'active' : ''}`}
            onClick={() => onSelect(item.key)}
            disabled={item.disabled}
            title={item.title}
          >
            <span>{item.label}</span>
          </button>
        ))}
        {children}
      </div>
    </div>
  );
}

/** Key strengths beside recommendations. */
export function ReportInsights({ strengths, recommendations }) {
  if (!strengths?.length && !recommendations?.length) return null;
  return (
    <div className="report-insights-grid">
      {strengths?.length > 0 && (
        <div className="insight-card strengths-card">
          <h4>💪 Key Strengths</h4>
          <ul>
            {strengths.map((str, idx) => (
              <li key={idx}><MathText text={str} /></li>
            ))}
          </ul>
        </div>
      )}

      {recommendations?.length > 0 && (
        <div className="insight-card recommendations-card">
          <h4>🎯 Recommendations & Improvements</h4>
          <ul>
            {recommendations.map((rec, idx) => (
              <li key={idx}><MathText text={rec} /></li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
