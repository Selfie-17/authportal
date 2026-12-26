import React from 'react';
import { shortMark } from '../../utils/marks';

/** On a narrow phone "60.0/100" may continue below the slash. */
const breakable = (mark) => {
  const at = mark.indexOf('/') + 1;
  return at ? <>{mark.slice(0, at)}<wbr />{mark.slice(at)}</> : mark;
};

const scoreClassOf = (share) => (share == null ? 'score-chip-mid' : share >= 0.7 ? 'score-chip-high' : share < 0.5 ? 'score-chip-low' : 'score-chip-mid');

/**
 * Single Week Score Badge/Chip for the common table.
 * Displays color-coded numeric score (e.g. 8.5) or '-' for unevaluated weeks.
 * Supports multi-provider view (Gemini, Ollama) and interactive expansion toggle.
 */
function WeekScoreCell({ weekName, evaluation, more = [], labs = [], isActive, onToggleWeek, providerFilter = 'all' }) {
  // Each subject and each system keeps its own mark in the cell.
  if (more.length || labs.length) {
    const marks = [
      ...[evaluation, ...more].filter(Boolean).map((item) => ({ score: item.finalScore, subject: item.subject, conflict: item.conflict })),
      ...labs.map((item) => ({ score: item.score, subject: item.subject, conflict: item.conflict })),
    ];
    return (
      <td className="score-cell" data-week={weekName}>
        <div className="score-chip-stack">
          {marks.map((mark, index) => {
            const { text, label, share } = shortMark(mark.score);
            const note = `${mark.subject ? `${mark.subject}: ` : ''}${label}${mark.conflict ? ', marks in both systems' : ''}`;
            return (
              <button key={index} type="button" onClick={() => onToggleWeek(weekName)} aria-expanded={isActive}
                className={`score-chip-btn ${scoreClassOf(share)} ${mark.conflict ? 'score-chip-conflict' : ''} ${isActive ? 'active-selected' : ''}`}
                aria-label={isActive ? `Collapse ${weekName} report` : `Expand ${weekName} report (${note})`}
                title={`${weekName}: ${note} — Click to ${isActive ? 'collapse' : 'expand'} report`}>
                <span>{breakable(text)}</span>
              </button>
            );
          })}
        </div>
      </td>
    );
  }
  if (!evaluation) {
    return (
      <td className="score-cell empty-cell" data-week={weekName}>
        <span className="score-chip-dash" aria-hidden="true">
          -
        </span>
      </td>
    );
  }

  // Resolve score based on selected provider view
  let rawScore = evaluation.finalScore;
  if (providerFilter === 'gemini') {
    rawScore = evaluation.geminiScore || (evaluation.provider === 'gemini' ? evaluation.finalScore : null);
  } else if (providerFilter === 'ollama') {
    rawScore = evaluation.ollamaScore || (evaluation.provider === 'ollama' ? evaluation.finalScore : null);
  }

  if (rawScore === null || rawScore === undefined) {
    return (
      <td className="score-cell empty-cell" data-week={weekName}>
        <span className="score-chip-dash" title={`No ${providerFilter.toUpperCase()} evaluation for ${weekName}`} aria-hidden="true">
          -
        </span>
      </td>
    );
  }

  // The colour follows the share of the maximum, whatever the maximum is.
  const { text: formattedScore, label, share } = shortMark(rawScore);
  const scoreClass = scoreClassOf(share);

  const hasMultiple = evaluation.availableProviders && evaluation.availableProviders.length > 1;

  return (
    <td className="score-cell" data-week={weekName}>
      <button
        type="button"
        className={`score-chip-btn ${scoreClass} ${isActive ? 'active-selected' : ''}`}
        onClick={() => onToggleWeek(weekName)}
        aria-expanded={isActive}
        aria-label={isActive ? `Collapse ${weekName} report` : `Expand ${weekName} report (Score: ${label})`}
        title={`${weekName}: ${label} ${hasMultiple ? '(Both Gemini & Ollama available)' : ''} — Click to ${isActive ? 'collapse' : 'expand'} report`}
      >
        <span>{breakable(formattedScore)}</span>
        {hasMultiple && providerFilter === 'all' && (
          <span className="score-chip-multi-dot" title="Multiple AI evaluations available (Gemini & Ollama)">•</span>
        )}
      </button>
    </td>
  );
}

export default React.memo(WeekScoreCell);
