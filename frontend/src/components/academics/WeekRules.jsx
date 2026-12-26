import React, { useEffect, useState } from 'react';
import { ACADEMIC_API } from '../../services/academicsService';
import { parseIst, timeLeft } from '../../utils/weekRules';
import { Field, Status, istTime, portalNow, useAcademicResource } from './AcademicUI';

/** The present time of the portal, refreshed while the page is open and right after the given moment. */
export function usePortalTime(moment) {
  const [now, setNow] = useState(portalNow);
  useEffect(() => {
    const left = moment == null ? Infinity : moment - portalNow();
    const timer = setTimeout(() => setNow(portalNow()), left >= 0 && left < 20000 ? left + 1 : 20000);
    return () => clearTimeout(timer);
  }, [moment, now]);
  return portalNow();
}

/** Everything a student has to know before handing in work. */
export function WeekRuleList({ week, limits }) {
  const now = usePortalTime(week.deadline);
  const left = week.deadline == null ? null : timeLeft(week.deadline, now);
  return (
    <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.5rem' }}>
      {week.deadline == null ? <Status>No deadline</Status> : <>
        <Status tone={left ? 'info' : 'bad'}>{left ? 'Due' : 'Was due'} {istTime(week.deadline)} IST</Status>
        <Status tone={left ? 'info' : 'bad'}>{left || 'Deadline passed'}</Status>
        <Status tone={week.allowLate ? 'warn' : 'neutral'}>{week.allowLate ? 'Late submission allowed' : 'No late submissions'}</Status>
      </>}
      <Status tone={week.requireCode ? 'info' : 'neutral'}>Code Files: {week.requireCode ? 'Required' : 'Optional'}</Status>
      <Status tone={week.requirePdf ? 'info' : 'neutral'}>PDF Report: {week.requirePdf ? 'Required' : 'Optional'}</Status>
      {limits.map((limit) => <Status key={limit} tone="info">{limit}</Status>)}
    </div>
  );
}

export function WeekRulesEditor({ rules, onChange, disabled }) {
  const config = useAcademicResource(`${ACADEMIC_API}/upload-config`).data;
  const known = config?.allExtensions || [];
  const types = [...new Set([...known, ...rules.types])];
  const megabytes = config ? Math.floor(config.maxFileSizeBytes / 1024 / 1024) : 20;
  const change = (part) => onChange({ ...rules, ...part });
  const passed = rules.deadline && parseIst(rules.deadline) < portalNow();
  const toggle = (type) => change({
    types: rules.types.includes(type) ? rules.types.filter((item) => item !== type) : [...rules.types, type],
  });
  return (
    <fieldset className="teacher-editor-section teacher-week-rules" disabled={disabled}>
      <legend className="teacher-editor-label">Submission Rules</legend>
      <div className="teacher-rules-row">
        <Field label="Deadline, India time (optional)">
          <input type="datetime-local" value={rules.deadline} onChange={(e) => change({ deadline: e.target.value })} />
        </Field>
        <button type="button" className="teacher-pill-btn" disabled={!rules.deadline} onClick={() => change({ deadline: '' })}>
          Clear deadline
        </button>
      </div>
      {passed && <p className="academic-muted" role="status">
        This deadline has already passed. {rules.allowLate ? 'New submissions will be marked late.' : 'Students cannot hand in any more.'}
      </p>}
      <label className="teacher-rule-check">
        <input type="checkbox" checked={rules.allowLate} onChange={(e) => change({ allowLate: e.target.checked })} />
        Accept late submissions after the deadline
      </label>
      <label className="teacher-rule-check">
        <input type="checkbox" checked={rules.requireCode} onChange={(e) => change({ requireCode: e.target.checked })} />
        Code file required
      </label>
      <label className="teacher-rule-check">
        <input type="checkbox" checked={rules.requirePdf} onChange={(e) => change({ requirePdf: e.target.checked })} />
        PDF report required
      </label>
      <div className="teacher-rules-row">
        <Field label={`Most files (up to ${config?.maxFilesPerSubmission ?? 20})`}>
          <input type="number" min="1" max={config?.maxFilesPerSubmission ?? 20} step="1" placeholder="No own limit" value={rules.maxFiles}
            onChange={(e) => change({ maxFiles: e.target.value })} />
        </Field>
        <Field label={`Largest file in MB (up to ${megabytes})`}>
          <input type="number" min="1" max={megabytes} step="1" placeholder="No own limit" value={rules.maxFileMb}
            onChange={(e) => change({ maxFileMb: e.target.value })} />
        </Field>
      </div>
      <details>
        <summary>Accepted file types: {rules.types.length ? rules.types.join(', ') : 'all supported types'}</summary>
        <div className="teacher-rule-types">
          {types.map((type) => (
            <label key={type} className="teacher-rule-check">
              <input type="checkbox" checked={rules.types.includes(type)} onChange={() => toggle(type)} />{type}
            </label>
          ))}
        </div>
        {rules.types.length > 0 && <button type="button" className="teacher-pill-btn" onClick={() => change({ types: [] })}>Accept all types</button>}
      </details>
    </fieldset>
  );
}
