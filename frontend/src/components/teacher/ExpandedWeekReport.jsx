import React from 'react';
import { Link } from 'react-router-dom';
import { shortMark } from '../../utils/marks';
import { useLabRuns } from './LabWeekCard';

const reviewDate = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeZone: 'Asia/Kolkata' });

const conflictText = 'This week has marks in an evaluation report and in a lab submission. Neither was chosen or changed.'
  + ' Delete the evaluation report if it does not apply.';

/** Marks of a lab submission, always out of 100. They are changed where the submission is reviewed. */
export function LabMarkReport({ mark, onView }) {
  // Marks entered by hand have no report.
  const { runs, error } = useLabRuns(mark.workId, mark.studentId);
  return (
    <div className="expanded-week-card">
      <div className="expanded-week-header">
        <div className="expanded-week-title-col">
          <div className="expanded-week-icon-box">📅</div>
          <div>
            <h4 className="expanded-week-heading">{mark.week} Lab Submission</h4>
            <span className="expanded-week-subtext">{mark.subject}</span>
          </div>
        </div>
        <div className="expanded-week-badges-col">
          <div className="expanded-score-pill"><strong>{mark.score}</strong></div>
          <span className="expanded-review-tag reviewed">✓ Reviewed</span>
        </div>
      </div>
      {mark.conflict && <p className="marks-conflict-note" role="note">{conflictText}</p>}
      <div className="expanded-week-body lab-mark-body">
        <div>
          <p>
            Revision {mark.revision}
            {mark.reviewedBy && ` · Reviewed by ${mark.reviewedBy}`}
            {mark.reviewedMs && ` on ${reviewDate.format(mark.reviewedMs)}`}
          </p>
          {mark.newerRevision && <p><strong>The student has submitted a newer revision that has no marks yet.</strong></p>}
          {mark.feedback && <p className="lab-mark-feedback">{mark.feedback}</p>}
        </div>
        <div className="expanded-actions-col">
          {(runs?.length > 0 || error) && <button type="button" className="btn-view-report-primary" onClick={onView}><span>📄</span> View Report</button>}
          <Link className={runs?.length ? 'btn-secondary' : 'btn-view-report-primary'} to="/submissions">Open Submissions</Link>
        </div>
      </div>
    </div>
  );
}

/**
 * Inline Expanded Week Report Card.
 * Inserts directly beneath the active student row and spans the full table width.
 * Displays multi-provider breakdown (Gemini, Ollama), score chips, review badge,
 * and direct "View Gemini Report" / "View Ollama Report" buttons.
 */
export default function ExpandedWeekReport({
  studentId,
  weekName,
  evaluation,
  onViewReport,
  onDeleteReport,
}) {
  if (!evaluation) return null;

  const formattedScore = shortMark(evaluation.finalScore).label;

  // Multi-provider evaluations check
  const availableProviders = evaluation.availableProviders || (evaluation.provider ? [evaluation.provider] : []);
  const hasGemini = availableProviders.includes('gemini') || !!evaluation.geminiScore;
  const hasOllama = availableProviders.includes('ollama') || !!evaluation.ollamaScore;

  const geminiData = evaluation.providers?.gemini;
  const ollamaData = evaluation.providers?.ollama;

  const geminiScore = evaluation.geminiScore || geminiData?.finalScore;
  const ollamaScore = evaluation.ollamaScore || ollamaData?.finalScore;

  // Compute lab date range subtext
  const weekNumMatch = weekName.match(/\d+/);
  const weekNum = weekNumMatch ? parseInt(weekNumMatch[0], 10) : 1;
  const dateSubtext = evaluation.subject || `Week ${weekNum} Evaluation Cycle`;

  return (
    <div className="expanded-week-card">
      {/* Top Header Row */}
      <div className="expanded-week-header">
        <div className="expanded-week-title-col">
          <div className="expanded-week-icon-box">
            📅
          </div>
          <div>
            <h4 className="expanded-week-heading">{weekName} Report</h4>
            <span className="expanded-week-subtext">{dateSubtext}</span>
          </div>
        </div>

        <div className="expanded-week-badges-col">
          {/* Multi-provider score pills */}
          {hasGemini && (
            <div className="expanded-score-pill gemini-pill" title="Gemini 2.5 Flash Evaluation Score">
              <span>Gemini:</span>
              <strong>{geminiScore || formattedScore}</strong>
            </div>
          )}

          {hasOllama && (
            <div className="expanded-score-pill ollama-pill" title="Ollama (Qwen2.5 Coder) Evaluation Score">
              <span>Ollama:</span>
              <strong>{ollamaScore || formattedScore}</strong>
            </div>
          )}

          {!hasGemini && !hasOllama && (
            <div className="expanded-score-pill">
              <strong>{formattedScore}</strong>
            </div>
          )}

          {evaluation.reviewed ? (
            <span className="expanded-review-tag reviewed">
              ✓ Reviewed
            </span>
          ) : (
            <span className="expanded-review-tag not-reviewed">
              Not Reviewed
            </span>
          )}
        </div>
      </div>

      {evaluation.conflict && <p className="marks-conflict-note" role="note">{conflictText}</p>}

      {/* Metric Breakdown Chips + Action Buttons Row */}
      <div className="expanded-week-body">
        <div className="expanded-metrics-chips">
          <div className="exp-metric-card">
            <span className="exp-metric-label">D1: Syntax</span>
            <span className="exp-metric-value">{evaluation.objectiveScore || '—'}</span>
          </div>

          <div className="exp-metric-card">
            <span className="exp-metric-label">D2: Logic</span>
            <span className="exp-metric-value">{evaluation.problemUnderstandingScore || '—'}</span>
          </div>

          <div className="exp-metric-card">
            <span className="exp-metric-label">D3: Report</span>
            <span className="exp-metric-value">{evaluation.logicScore || '—'}</span>
          </div>

          <div className="exp-metric-card">
            <span className="exp-metric-label">D4: Concept</span>
            <span className="exp-metric-value">{evaluation.variablesScore || '—'}</span>
          </div>

          <div className="exp-metric-card">
            <span className="exp-metric-label">D5: Novelty</span>
            <span className="exp-metric-value">{evaluation.observationScore || '—'}</span>
          </div>

          <div className="exp-metric-card total-metric">
            <span className="exp-metric-label">Total</span>
            <span className="exp-metric-value">{evaluation.totalScore || formattedScore}</span>
          </div>
        </div>

        {/* Action Button: View Report, Delete */}
        <div className="expanded-actions-col">
          <button
            type="button"
            className="btn-view-report-primary"
            onClick={() => onViewReport({
              studentId,
              week: weekName,
              courseId: evaluation.courseId ?? null,
              provider: hasGemini ? 'gemini' : hasOllama ? 'ollama' : undefined
            })}
            title={`Open evaluation report for ${studentId} (${weekName})`}
          >
            <span>📄</span> View Report
          </button>

          {onDeleteReport && (
            <button
              type="button"
              className="btn-delete-report-danger"
              onClick={() => onDeleteReport({ studentId, week: weekName, courseId: evaluation.courseId ?? null })}
              title={`Delete ${weekName} evaluation report for ${studentId}`}
            >
              <span>🗑️</span> Delete
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
