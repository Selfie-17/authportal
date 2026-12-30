import React from 'react';
import { ACADEMIC_API } from '../../services/academicsService';
import { labMarks, labRuns, shortSection } from '../../utils/labReport';
import { useAcademicResource } from '../academics/AcademicUI';

/** The evaluations of one student's lab submission, newest first. They are read when a row is opened. */
export function useLabRuns(workId, studentId, revision = 0) {
  const { data, error } = useAcademicResource(workId ? `${ACADEMIC_API}/weeks/${workId}/ai-drafts?studentId=${encodeURIComponent(studentId)}` : null, revision);
  return { runs: data ? labRuns(data) : null, error };
}

/** The evaluation of a lab submission in an opened row, with the way to the full report. */
export default function LabWeekCard({ workId, studentId, week, subject, revision, onView }) {
  const { runs, error } = useLabRuns(workId, studentId, revision);
  if (runs && !runs.length) return null;
  const run = runs?.[0];
  const { total, max, experiments } = run ? labMarks(run) : { experiments: [] };
  const sections = experiments.length === 1 ? experiments[0].sections : [];
  return (
    <div className="expanded-week-card">
      <div className="expanded-week-header">
        <div className="expanded-week-title-col">
          <div className="expanded-week-icon-box">📅</div>
          <div>
            <h4 className="expanded-week-heading">{week} Report</h4>
            <span className="expanded-week-subtext">{subject}</span>
          </div>
        </div>
        {run && <div className="expanded-week-badges-col">
          <div className="expanded-score-pill ollama-pill"><span>{run.evaluator ? `Evaluator ${run.evaluator}: ` : ''}</span><strong>{total == null ? run.label : `${total} / ${max}`}</strong></div>
          <span className={`expanded-review-tag ${run.review ? 'reviewed' : 'not-reviewed'}`}>{run.review ? `✓ ${run.label}` : 'Not Reviewed'}</span>
        </div>}
      </div>
      <div className="expanded-week-body">
        {error ? <p role="alert">The report could not be loaded. {error.message}</p>
          : !run ? <p role="status">Loading…</p>
            : !experiments.length ? <p className="lab-week-message">{run.message}</p>
              : <div className="expanded-metrics-chips">
                {sections.map((section) => <div key={section.id} className="exp-metric-card" title={section.name}>
                  <span className="exp-metric-label">{shortSection(section)}</span>
                  <span className="exp-metric-value">{section.score ?? '—'} / {section.max}</span>
                </div>)}
                {experiments.length > 1 && experiments.map((item) => <div key={item.id} className="exp-metric-card" title={item.title}>
                  <span className="exp-metric-label">{item.id}</span>
                  <span className="exp-metric-value">{item.total} / {max}</span>
                </div>)}
                {total != null && <div className="exp-metric-card total-metric">
                  <span className="exp-metric-label">Total</span>
                  <span className="exp-metric-value">{total} / {max}</span>
                </div>}
              </div>}
        <div className="expanded-actions-col">
          <button type="button" className="btn-view-report-primary" onClick={onView} title={`Open evaluation report for ${studentId} (${week})`}>
            <span>📄</span> View Report
          </button>
        </div>
      </div>
    </div>
  );
}
