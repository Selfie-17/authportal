import React, { lazy, Suspense, useState, useEffect, useRef } from 'react';
import { evaluationService } from '../services/evaluationService';
import ExtractedTextViewer from './teacher/ExtractedTextViewer';
import MarkdownReportRenderer from './teacher/MarkdownReportRenderer';
import MathText from '../utils/mathRenderer';
import EmailReportModal from './teacher/EmailReportModal';
import { unsaved } from '../utils/unsaved';
import { calculateTotals, isComplete, markProblem, parseFinalMark, parseSectionMark, spreadFinalMark } from '../utils/marks';

const UploadedPdfViewer = lazy(() => import('./teacher/UploadedPdfViewer'));

const SECTION_FIELDS = {
  objective: ['D1', 'objectiveScore', 'Objective of the Lab', 'D1: Syntax & Validity', 2],
  problem: ['D2', 'problemUnderstandingScore', 'Problem Understanding', 'D2: Algorithmic Logic', 8],
  logic: ['D3', 'logicScore', 'Logic / Approach Used', 'D3: Report Quality', 8],
  variables: ['D4', 'variablesScore', 'Important Variables', 'D4: Concept Consistency', 8],
  observation: ['D5', 'observationScore', 'What I Observed', 'D5: Novelty & Innovation', 8],
};

/** The five section marks of a report with the maximum each of them was given. */
function readSections(data) {
  const criteria = data.criteriaScores && Object.keys(data.criteriaScores).length > 0 ? data.criteriaScores : null;
  return Object.fromEntries(Object.entries(SECTION_FIELDS).map(([key, [dimension, field, label, criteriaLabel, usualMax]]) => [key, {
    label: criteria ? criteria[dimension]?.name || criteriaLabel : label,
    ...parseSectionMark(data[field], criteria ? 2 : usualMax, criteria?.[dimension]?.max_score),
  }]));
}

const inputsOf = (sections) => Object.fromEntries(Object.entries(sections)
  .map(([key, { score }]) => [key, score == null ? '' : String(score)]));
const sectionText = ({ score, max }) => (score == null || max == null ? undefined : `${score} / ${max}`);
const withoutEmpty = (values) => Object.fromEntries(Object.entries(values).filter(([, value]) => value !== undefined));
const pick = (values, keys) => Object.fromEntries(keys.filter((key) => key in values).map((key) => [key, values[key]]));

/**
 * Single Student Teacher Report Component.
 *
 * Supports:
 * - Multi-provider AI reports: Gemini Report & Ollama Report with instant switcher
 * - Schema 2.0 dimensions (D1..D5), model name, grade, status, strengths, recommendations
 * - Rich markdown and table report rendering
 * - Interactive Final Score Stepper (- marks +) & Assessment
 * - Section-by-Section Score Breakdown
 * - Side-by-side comparison with original student PDF
 * - Teacher Feedback Section:
 *     - Reviewed? [ Yes ] [ No ]
 *     - Multiline feedback text box
 *     - [Save Feedback] button
 */
export default function TeacherReportView({
  studentId,
  week,
  semester = null,
  sessionYear = null,
  courseId = null,
  initialProvider = null,
  unavailable = false,
  onBack,
  onFeedbackUpdated,
  onReportDeleted,
}) {
  const [report, setReport] = useState(null);
  const reportRef = useRef(null);
  reportRef.current = report;
  const [loading, setLoading] = useState(true);
  const [switchingProvider, setSwitchingProvider] = useState(false);
  const [error, setError] = useState(null);
  const [selectedProvider, setSelectedProvider] = useState(initialProvider);
  const [isEmailModalOpen, setIsEmailModalOpen] = useState(false);

  // Active view tab: 'evaluation' | 'side-by-side'
  const [activeTab, setActiveTab] = useState('evaluation');

  // Side-by-Side comparison mode: 'ocr' | 'gemini' | 'ollama'
  const [sideBySideMode, setSideBySideMode] = useState('ocr');

  const hasProviderReport = (prov) => {
    if (!report) return false;
    const p = prov.toLowerCase();
    if (report.availableProviders && report.availableProviders.some((x) => x.toLowerCase() === p)) {
      return true;
    }
    if (report.reports && report.reports[p]) {
      return true;
    }
    if (report.provider && report.provider.toLowerCase() === p) {
      return true;
    }
    return false;
  };

  const handleSideBySideSelect = async (mode) => {
    const current = (selectedProvider || report?.provider || '').toLowerCase();
    if (mode !== 'ocr' && mode !== current && !(await handleSwitchProvider(mode))) return;
    setSideBySideMode(mode);
  };

  // Teacher feedback form state
  const [reviewed, setReviewed] = useState(false);
  const [feedbackText, setFeedbackText] = useState('');
  const [savingFeedback, setSavingFeedback] = useState(false);
  const [saveSuccess, setSaveSuccess] = useState(false);
  const [saveError, setSaveError] = useState(null);
  const [savedFeedback, setSavedFeedback] = useState({ reviewed: false, feedbackText: '' });
  const savingFeedbackRef = useRef(false);
  // Someone else saved other marks or other feedback since this report was opened.
  const [conflict, setConflict] = useState(null); // null | 'marks' | 'feedback'
  const recordKey = [studentId, week, semester, sessionYear, courseId].join('|');
  const marksKey = `marks:${recordKey}`;
  const feedbackKey = `feedback:${recordKey}`;
  const feedbackDirty = reviewed !== savedFeedback.reviewed || feedbackText !== savedFeedback.feedbackText;
  const [deleting, setDeleting] = useState(false);

  // Marks Stepper & Section Breakdown State
  const [currentScore, setCurrentScore] = useState(null); // null: no mark is recorded
  const [finalMax, setFinalMax] = useState(10);
  const finalMaxRef = useRef(10);
  // Whether the final mark follows from the sections. With missing section marks both are entered on their own.
  const [linked, setLinked] = useState(true);
  const linkedRef = useRef(true);
  // Fields that hold something which is not an allowed mark.
  const invalidRef = useRef({});
  const [scoreInput, setScoreInput] = useState('');
  const [totalRaw, setTotalRaw] = useState('');
  const [scoreStatus, setScoreStatus] = useState('idle'); // 'idle' | 'unsaved' | 'saving' | 'saved' | 'error'
  const [scoreError, setScoreError] = useState(null);
  const debounceTimerRef = useRef(null);
  const latestScoreRef = useRef(null);
  // What still waits for its timer.
  const pendingRef = useRef(null);
  // The newest change of marks until the server has confirmed it. It holds all sections, so it replaces older ones.
  const unsavedRef = useRef(null);
  const saveQueueRef = useRef(Promise.resolve(true));
  const viewRef = useRef(null);

  const cancelPending = () => {
    clearTimeout(debounceTimerRef.current);
    debounceTimerRef.current = null;
    pendingRef.current = null;
  };

  const runPending = () => {
    const save = pendingRef.current;
    cancelPending();
    if (save) save();
    const unsaved = unsavedRef.current;
    const result = unsaved && !unsaved.sending ? persistScoreData(unsaved) : saveQueueRef.current;
    const problem = Object.values(invalidRef.current)[0];
    if (!problem) return result;
    setScoreStatus('error');
    setScoreError(problem);
    return result.then(() => false);
  };

  const schedule = (save, delay) => {
    cancelPending();
    pendingRef.current = save;
    debounceTimerRef.current = setTimeout(runPending, delay);
  };

  // Section-by-Section state
  const [sections, setSections] = useState(() => readSections({}));
  const [sectionInputs, setSectionInputs] = useState({ objective: '', problem: '', logic: '', variables: '', observation: '' });
  const sectionsRef = useRef(sections);
  sectionsRef.current = sections;

  useEffect(() => {
    if (unavailable) {
      setLoading(false);
      setError(null);
      setReport(null);
      return undefined;
    }
    viewRef.current = {};
    unsavedRef.current = null;
    saveQueueRef.current = Promise.resolve(true);
    loadReport(selectedProvider);
    const stopSending = unsaved.onLeave(() => { runPending(); });
    return () => {
      stopSending();
      runPending(); // going back must not lose the last change
      viewRef.current = null;
    };
  }, [studentId, week, semester, sessionYear, courseId, unavailable]);

  const applyReportScores = (data, targetProv = null, keepFeedback = false) => {
    if (targetProv) {
      setSelectedProvider(targetProv);
    } else if (data.provider) {
      setSelectedProvider(data.provider);
    }
    if (!keepFeedback) {
      const stored = { reviewed: data.reviewed || false, feedbackText: data.feedbackText || '' };
      const kept = unsaved.get(feedbackKey); // typed earlier and never saved
      setSavedFeedback(stored);
      setReviewed((kept || stored).reviewed);
      setFeedbackText((kept || stored).feedbackText);
      if (kept) viewRef.current.feedbackVersion = kept.version;
    }

    const parsedSections = readSections(data);
    setSections(parsedSections);
    sectionsRef.current = parsedSections;
    setSectionInputs(inputsOf(parsedSections));

    const final = parseFinalMark(data.finalScore);
    finalMaxRef.current = final.max;
    setFinalMax(final.max);
    linkedRef.current = final.max != null && isComplete(parsedSections);
    setLinked(linkedRef.current);
    setTotalRaw(data.totalScore || (linkedRef.current ? calculateTotals(parsedSections, final.max).totalRawStr : ''));
    setCurrentScore(final.score);
    latestScoreRef.current = final.score;
    setScoreInput(final.score == null ? '' : String(final.score));
    invalidRef.current = {};
    setScoreStatus('idle');
    setScoreError(null);
  };

  const loadReport = async (targetProvider = null, refresh = false) => {
    const view = viewRef.current;
    try {
      if (!report) {
        setLoading(true);
      }
      setError(null);
      const data = await evaluationService.getStudentReport(studentId, week, targetProvider, refresh, semester, sessionYear, courseId);
      if (viewRef.current !== view) return;
      setReport(data);
      view.marksVersion = data.marksVersion;
      view.feedbackVersion = data.feedbackVersion;
      setConflict(null);

      const activeProv = targetProvider || data.provider || 'gemini';
      const subReport = data.reports && data.reports[activeProv.toLowerCase()];
      if (subReport) {
        applyReportScores(subReport, activeProv);
      } else {
        applyReportScores(data, data.provider || activeProv);
      }
      restoreMarks(view);
    } catch (err) {
      if (viewRef.current === view) setError(err.message || 'Failed to load student evaluation report.');
    } finally {
      if (viewRef.current === view) setLoading(false);
    }
  };

  /** Marks whose saving failed before the report was left are shown again and can be sent once more. */
  const restoreMarks = (view) => {
    const change = unsaved.get(marksKey);
    if (!change) return;
    view.marksVersion = change.version;
    unsavedRef.current = change;
    setSections(change.sections);
    sectionsRef.current = change.sections;
    setSectionInputs(inputsOf(change.sections));
    if (change.totalScore) setTotalRaw(change.totalScore);
    setCurrentScore(change.numericScore);
    latestScoreRef.current = change.numericScore;
    setScoreInput(String(change.numericScore));
    setScoreStatus('error');
    setScoreError('These marks are not saved yet.');
  };

  /** Drops what could not be saved and shows what is stored. */
  const showSaved = () => {
    cancelPending();
    if (conflict === 'marks') {
      unsaved.drop(marksKey);
      unsavedRef.current = null;
    } else {
      unsaved.drop(feedbackKey);
    }
    setSaveError(null);
    loadReport(selectedProvider, true);
  };

  const changeFeedback = (update) => {
    const next = { reviewed, feedbackText, ...update };
    setReviewed(next.reviewed);
    setFeedbackText(next.feedbackText);
    setSaveSuccess(false);
    if (next.reviewed === savedFeedback.reviewed && next.feedbackText === savedFeedback.feedbackText) unsaved.drop(feedbackKey);
    else unsaved.keep(feedbackKey, { ...next, version: viewRef.current?.feedbackVersion });
  };

  /** The text itself stays in memory and comes back with the report. */
  const handleBack = () => {
    if (feedbackDirty && !window.confirm('Your feedback is not saved. It stays here until you close or reload the portal. Leave without saving?')) return;
    onBack();
  };

  const handleSwitchProvider = async (prov) => {
    if (prov === selectedProvider || switchingProvider) return false;
    const targetKey = prov.toLowerCase();
    const view = viewRef.current;
    // The marks belong to every model's report, so they are saved first, also those entered while waiting.
    do {
      if (!(await runPending()) || viewRef.current !== view) return false;
    } while (pendingRef.current || unsavedRef.current);

    if (sideBySideMode !== 'ocr') {
      setSideBySideMode(targetKey);
    }

    // 1. Instant 0ms switch from bundled reports in memory (0 network requests, 0 unmounting)
    const bundledSub = reportRef.current?.reports?.[targetKey];
    if (bundledSub) {
      setSelectedProvider(prov);
      setReport((prev) => ({
        ...prev,
        ...bundledSub,
        provider: prov,
        studentEmail: prev.studentEmail,
        reports: prev.reports,
        availableProviders: prev.availableProviders || Object.keys(prev.reports || {}),
      }));
      applyReportScores(bundledSub, prov, true);
      return true;
    }

    // 2. Non-destructive background switch if not already present in memory
    try {
      setSwitchingProvider(true);
      const data = await evaluationService.getStudentReport(studentId, week, prov, false, semester, sessionYear, courseId);
      if (viewRef.current !== view) return false;
      if (data) {
        setReport(data);
        view.marksVersion = data.marksVersion;
        const sub = data.reports?.[targetKey] || data;
        applyReportScores(sub, prov, true);
      }
      return Boolean(data);
    } catch (err) {
      console.error('Failed to switch provider report:', err);
      return false;
    } finally {
      setSwitchingProvider(false);
    }
  };

  /**
   * Persists all updated scores (final score, total raw, and 5 sections) to backend.
   */
  const persistScoreData = (change) => {
    cancelPending();
    change.sending = true;
    const view = viewRef.current;
    // One after the other, so an older change can never overwrite a newer one.
    saveQueueRef.current = saveQueueRef.current.then(() => sendScoreData(change, view));
    evaluationService.trackSave(saveQueueRef.current);
    return saveQueueRef.current;
  };

  const sendScoreData = async (change, view) => {
    const { sections: secs, totalScore: rawTotal, finalScore: fScore, numericScore: numVal } = change;
    const payload = {
      studentId,
      week,
      ...(semester != null ? { semester } : {}),
      ...(sessionYear != null ? { sessionYear } : {}),
      ...(courseId != null ? { courseId } : {}),
      objectiveScore: sectionText(secs.objective),
      problemUnderstandingScore: sectionText(secs.problem),
      logicScore: sectionText(secs.logic),
      variablesScore: sectionText(secs.variables),
      observationScore: sectionText(secs.observation),
      totalScore: rawTotal,
      finalScore: fScore,
      numericScore: numVal,
      version: view?.marksVersion,
    };

    const marks = withoutEmpty({
      finalScore: fScore,
      totalScore: rawTotal,
      objectiveScore: payload.objectiveScore,
      problemUnderstandingScore: payload.problemUnderstandingScore,
      logicScore: payload.logicScore,
      variablesScore: payload.variablesScore,
      observationScore: payload.observationScore,
    });

    try {
      if (viewRef.current === view) {
        setScoreStatus('saving');
        setScoreError(null);
      }

      const saved = await evaluationService.updateScore(payload);
      if (view) view.marksVersion = saved.marksVersion;
      unsaved.drop(marksKey, change);

      if (viewRef.current === view) {
        if (unsavedRef.current === change) {
          unsavedRef.current = null;
          // Something typed in the meantime is not covered by this answer.
          if (!Object.keys(invalidRef.current).length) setScoreStatus(pendingRef.current ? 'unsaved' : 'saved');
        }
        const withMarks = (prev) => (prev ? {
          ...prev,
          ...marks,
          reports: Object.fromEntries(Object.entries(prev.reports || {}).map(([key, item]) => [key, { ...item, ...marks }])),
        } : prev);
        reportRef.current = withMarks(reportRef.current); // needed at once by a waiting change of the model
        setReport(withMarks);
      }

      if (onFeedbackUpdated) {
        onFeedbackUpdated(studentId, week, undefined, undefined, {
          numericScore: numVal,
          formattedScore: fScore,
          totalScore: rawTotal,
          objectiveScore: payload.objectiveScore,
          problemUnderstandingScore: payload.problemUnderstandingScore,
          logicScore: payload.logicScore,
          variablesScore: payload.variablesScore,
          observationScore: payload.observationScore,
        });
      }

      setTimeout(() => {
        setScoreStatus((s) => (s === 'saved' ? 'idle' : s));
      }, 3000);
      return true;
    } catch (err) {
      console.error('Failed to update scores:', err);
      change.version = payload.version;
      change.sending = false; // tried again before anything else happens, unless a newer change replaced it
      if (viewRef.current === view) {
        if (unsavedRef.current === change) {
          setScoreStatus('error');
          setScoreError(err.message || 'Failed to update marks.');
          if (err.status === 409) setConflict('marks');
        }
      } else {
        window.alert(`The last change of marks for ${studentId} (${week}) was not saved: ${err.message} Open the report again to repeat it.`);
      }
      return false;
    }
  };

  /** Shows new marks and saves them. A final mark the teacher entered is kept exactly; otherwise it follows from the sections. */
  const applySectionsUpdate = (nextSections, debounceMs = 600, enteredFinal = null) => {
    setSections(nextSections);
    sectionsRef.current = nextSections;
    setSectionInputs((prev) => ({ ...inputsOf(nextSections), ...pick(prev, Object.keys(invalidRef.current)) }));

    const max = finalMaxRef.current;
    const totals = linkedRef.current ? calculateTotals(nextSections, max) : null;
    const final = enteredFinal ?? totals?.computedFinal ?? latestScoreRef.current;
    const finalText = `${final} / ${max}`;
    // A record that repeats the final mark as its total keeps doing so.
    const total = totals ? totals.totalRawStr : parseFinalMark(totalRaw).score === latestScoreRef.current ? finalText : undefined;
    if (total) setTotalRaw(total);
    setCurrentScore(final);
    latestScoreRef.current = final;
    if (!invalidRef.current.final) setScoreInput(final == null ? '' : String(final));
    if (final == null || max == null) {
      invalidRef.current.final = 'Enter the final mark as well. None is recorded yet.';
      setScoreStatus('error');
      setScoreError(invalidRef.current.final);
      return undefined;
    }

    const payloadParams = {
      sections: nextSections,
      totalScore: total,
      finalScore: finalText,
      numericScore: final,
    };
    unsavedRef.current = payloadParams;
    unsaved.keep(marksKey, payloadParams);

    if (debounceMs > 0) {
      setScoreStatus('unsaved');
      schedule(() => persistScoreData(payloadParams), debounceMs);
      return undefined;
    }
    return persistScoreData(payloadParams);
  };

  /** Keeps what was typed and says why it is not saved. Returns whether the field holds an allowed mark. */
  const checkField = (field, val, max) => {
    const problem = val.trim() === '' ? '' : markProblem(val, max);
    if (problem) invalidRef.current[field] = problem;
    else delete invalidRef.current[field];
    const first = Object.values(invalidRef.current)[0];
    setScoreStatus(first ? 'error' : problem === '' && val.trim() !== '' ? 'unsaved' : unsavedRef.current ? 'unsaved' : 'idle');
    setScoreError(first || null);
    return !problem && val.trim() !== '';
  };

  const handleSectionStep = (secKey, delta) => {
    const sec = sectionsRef.current[secKey];
    if (!sec || sec.max == null) return;
    delete invalidRef.current[secKey];
    const nextVal = Math.min(sec.max, Math.max(0, Math.round(((sec.score ?? 0) + delta) * 100) / 100));
    if (nextVal === sec.score) return;

    const nextSections = {
      ...sectionsRef.current,
      [secKey]: { ...sec, score: nextVal },
    };
    applySectionsUpdate(nextSections, 600);
  };

  const handleSectionInputChange = (secKey, val) => {
    setSectionInputs((prev) => ({ ...prev, [secKey]: val }));
    cancelPending();
    if (!checkField(secKey, val, sectionsRef.current[secKey].max)) return;

    schedule(() => commitSectionInput(secKey, val, 0), 600);
  };

  const commitSectionInput = (secKey, val, debounceMs = 0) => {
    const sec = sectionsRef.current[secKey];
    if (!sec) return undefined;
    const parsed = Math.round(Number(val) * 100) / 100;
    const nextSections = {
      ...sectionsRef.current,
      [secKey]: { ...sec, score: parsed },
    };
    return applySectionsUpdate(nextSections, debounceMs);
  };

  const handleSectionInputBlur = (secKey) => {
    const val = sectionInputs[secKey];
    if (!val || val.trim() === '') {
      setSectionInputs((prev) => ({ ...prev, [secKey]: inputsOf(sectionsRef.current)[secKey] }));
    }
    // Sends only a change. Passing through a field must never save a mark.
    runPending();
  };

  const handleFinalScoreStep = (delta) => {
    const current = latestScoreRef.current;
    if (current == null || finalMaxRef.current == null) return;
    delete invalidRef.current.final;
    const next = Math.min(finalMaxRef.current, Math.max(0, Math.round((current + delta) * 100) / 100));
    if (next === current) {
      setScoreInput(String(current));
      return;
    }
    syncFinalScoreToSections(next, 600);
  };

  const syncFinalScoreToSections = (targetFinal, debounceMs = 600) => {
    const next = linkedRef.current ? spreadFinalMark(sectionsRef.current, targetFinal, finalMaxRef.current) : sectionsRef.current;
    return applySectionsUpdate(next, debounceMs, targetFinal);
  };

  const handleScoreInputChange = (e) => {
    const val = e.target.value;
    setScoreInput(val);
    cancelPending();
    if (!checkField('final', val, finalMaxRef.current)) return;

    schedule(() => syncFinalScoreToSections(Math.round(Number(val) * 100) / 100, 0), 600);
  };

  const handleScoreInputBlur = () => {
    if (scoreInput.trim() === '') {
      setScoreInput(latestScoreRef.current == null ? '' : String(latestScoreRef.current));
    }
    // Sends only a change. Passing through the field must never save a mark.
    runPending();
  };

  const handleScoreInputKeyDown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      handleScoreInputBlur();
    }
  };

  const handleSaveFeedback = async (e) => {
    e.preventDefault();
    if (savingFeedbackRef.current) return;
    savingFeedbackRef.current = true;
    const view = viewRef.current;
    const sent = { reviewed, feedbackText };
    try {
      setSavingFeedback(true);
      setSaveError(null);
      setSaveSuccess(false);

      // Marks are saved by their own request, and only when the teacher changed them.
      if (!(await runPending())) {
        throw new Error('The marks could not be saved, so the feedback was not saved either. Please try again.');
      }

      const saving = evaluationService.saveFeedback({
        studentId,
        week,
        ...(semester != null ? { semester } : {}),
        ...(sessionYear != null ? { sessionYear } : {}),
        ...(courseId != null ? { courseId } : {}),
        ...sent,
        version: view?.feedbackVersion,
      });
      evaluationService.trackSave(saving);
      const saved = await saving;
      if (view) view.feedbackVersion = saved.version;
      setSavedFeedback(sent);
      // What was typed in the meantime is still unsaved, now on top of the new version.
      const kept = unsaved.get(feedbackKey);
      if (kept && (kept.reviewed !== sent.reviewed || kept.feedbackText !== sent.feedbackText)) {
        unsaved.keep(feedbackKey, { ...kept, version: saved.version });
      } else {
        unsaved.drop(feedbackKey);
      }

      setSaveSuccess(true);
      if (onFeedbackUpdated) {
        onFeedbackUpdated(studentId, week, sent.reviewed, sent.feedbackText);
      }

      setTimeout(() => setSaveSuccess(false), 4000);
    } catch (err) {
      setSaveError(err.message || 'Failed to save feedback.');
      if (err.status === 409) setConflict('feedback');
    } finally {
      savingFeedbackRef.current = false;
      setSavingFeedback(false);
    }
  };

  const handleDeleteReport = async () => {
    const confirmDelete = window.confirm(
      `Are you sure you want to delete the ${week} (${selectedProvider ? selectedProvider.toUpperCase() : 'AI'}) report for student ${studentId}?\n\nThis action cannot be undone.`
    );
    if (!confirmDelete) return;

    try {
      setDeleting(true);
      await evaluationService.deleteStudentReport(
        studentId, week, selectedProvider, semester, sessionYear ?? report?.sessionYear, courseId ?? report?.courseId,
      );
      cancelPending(); // nothing is left to save
      unsaved.drop(marksKey);
      unsaved.drop(feedbackKey);
      unsavedRef.current = null;
      if (onReportDeleted) {
        onReportDeleted({ studentId, week, provider: selectedProvider });
      } else if (onBack) {
        onBack();
      }
    } catch (err) {
      alert(`Failed to delete report: ${err.message}`);
    } finally {
      setDeleting(false);
    }
  };

  if (unavailable) {
    return (
      <div className="portal-card" style={{ padding: '3rem', textAlign: 'center' }}>
        <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>📋</div>
        <h3 style={{ color: '#0f172a', marginBottom: '0.5rem' }}>Report Not Available Yet</h3>
        <p style={{ color: '#64748b', marginBottom: '1.5rem' }}>
          No report has been uploaded for this student yet. Please check again later.
        </p>
        <button type="button" className="btn-secondary" onClick={onBack}>
          ← Back to Table
        </button>
      </div>
    );
  }

  if (loading) {
    return (
      <div className="portal-card" style={{ padding: '3.5rem', textAlign: 'center' }}>
        <div className="spinner" style={{ margin: '0 auto 1rem' }} />
        <h3 style={{ color: '#0f172a' }}>Loading Evaluation Report...</h3>
        <p style={{ color: '#64748b' }}>
          Loading evaluation for <strong>{studentId}</strong> ({week}).
        </p>
      </div>
    );
  }

  if (error || !report) {
    const isNotFound = /not found|no evaluation/i.test(error || '');
    return (
      <div className="portal-card" style={{ padding: '3rem', textAlign: 'center' }}>
        <div style={{ fontSize: '2.5rem', marginBottom: '0.75rem' }}>{isNotFound ? '📋' : '⚠️'}</div>
        <h3 style={{ color: isNotFound ? '#0f172a' : '#ef4444', marginBottom: '0.5rem' }}>
          {isNotFound ? 'Report Not Available Yet' : 'Failed to Load Report'}
        </h3>
        <p style={{ color: '#64748b', marginBottom: '1.5rem' }}>
          {isNotFound
            ? 'No report has been uploaded for this student yet. Please check again later.'
            : (error || 'Report data not found.')}
        </p>
        <button type="button" className="btn-secondary" onClick={onBack}>
          ← Back to Table
        </button>
      </div>
    );
  }

  const programs = report.extraction?.programs || {};
  const programKeys = Object.keys(programs);

  const renderEmptyProviderCard = (prov) => {
    const isOllama = prov.toLowerCase() === 'ollama';
    const isGemini = prov.toLowerCase() === 'gemini';
    const label = isOllama ? 'Ollama' : isGemini ? 'Gemini' : prov;
    const altProv = isOllama ? 'gemini' : 'ollama';
    const altLabel = isOllama ? 'Gemini' : 'Ollama';
    const icon = isOllama ? '🦙' : isGemini ? '🤖' : '📊';

    return (
      <div className="portal-card side-by-side-empty-report">
        <div className="empty-state-icon">{icon}</div>
        <h3>No {label} Evaluation Report</h3>
        <p>
          A {label} evaluation report has not been uploaded or generated for{' '}
          <strong>{report.studentId} ({report.week})</strong>.
        </p>
        <p className="empty-state-hint">
          Currently available: <strong>{report.availableProviders && report.availableProviders.length > 0 ? report.availableProviders.join(', ') : (report.provider || 'Gemini')}</strong>
        </p>
        <div style={{ marginTop: '1.25rem', display: 'flex', gap: '0.75rem', justifyContent: 'center', flexWrap: 'wrap' }}>
          {hasProviderReport(altProv) && (
            <button
              type="button"
              className="btn-primary"
              onClick={() => handleSideBySideSelect(altProv)}
            >
              <span>{isOllama ? '🤖' : '🦙'} View {altLabel} Report</span>
            </button>
          )}
          <button
            type="button"
            className="btn-secondary"
            onClick={() => setSideBySideMode('ocr')}
          >
            <span>📄 View OCR Text</span>
          </button>
        </div>
      </div>
    );
  };

  const renderEvaluationContent = (isSideBySide = false) => {
    return (
      <>
        {/* If in side-by-side mode, render a clean sub-header with provider & grade badge */}
        {isSideBySide && (
          <div className="side-by-side-report-meta-bar" style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: '0.5rem', paddingBottom: '0.75rem', borderBottom: '1px solid #e2e8f0' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', flexWrap: 'wrap' }}>
              <span className={`provider-model-badge ${report.provider || 'gemini'}`} style={{ margin: 0 }}>
                {(report.provider || 'gemini').toLowerCase() === 'ollama' ? '🦙 Ollama' : '🤖 Gemini'}
                {report.modelName ? ` • ${report.modelName}` : ''}
              </span>
              {report.grade && (
                <span className={`academic-grade-badge ${report.grade.startsWith('A') || report.grade.startsWith('B') ? 'grade-good' : 'grade-fail'}`}>
                  Grade: <strong>{report.grade}</strong>
                </span>
              )}
              {report.status && (
                <span className={`approval-status-badge ${report.status === 'Approved' ? 'approved' : 'revision'}`}>
                  {report.status}
                </span>
              )}
            </div>
            <span className={`review-badge-header ${reviewed ? 'reviewed' : 'not-reviewed'}`} style={{ fontSize: '0.78rem', padding: '0.2rem 0.5rem' }}>
              {reviewed ? 'Reviewed ✓' : 'Not Reviewed'}
            </span>
          </div>
        )}

        {/* Score & Assessment Banner with Marks Stepper */}
        <div className="report-summary-banner">
          <div className="report-score-box">
            <span className="score-label">FINAL SCORE</span>

            <div className="marks-stepper-widget">
              <button
                type="button"
                className="marks-stepper-btn decrement"
                onClick={() => handleFinalScoreStep(-1)}
                disabled={currentScore == null || finalMax == null || currentScore <= 0}
                title="Decrease mark by 1"
                aria-label="Decrease mark by 1"
              >
                −
              </button>

              <div className="marks-input-wrapper">
                <input
                  type="number"
                  step="0.5"
                  min="0"
                  max={finalMax ?? undefined}
                  placeholder="—"
                  onWheel={(e) => e.currentTarget.blur()}
                  className="marks-stepper-input"
                  value={scoreInput}
                  onChange={handleScoreInputChange}
                  onBlur={handleScoreInputBlur}
                  onKeyDown={handleScoreInputKeyDown}
                  disabled={finalMax == null}
                  title={finalMax == null ? 'The maximum of this mark is not recorded, so it cannot be changed here' : `Directly enter marks (0 - ${finalMax})`}
                  aria-label={finalMax == null ? 'Awarded marks' : `Awarded marks out of ${finalMax}`}
                />
                {finalMax != null && <span className="marks-stepper-scale">/ {finalMax}</span>}
              </div>

              <button
                type="button"
                className="marks-stepper-btn increment"
                onClick={() => handleFinalScoreStep(1)}
                disabled={currentScore == null || finalMax == null || currentScore >= finalMax}
                title="Increase mark by 1"
                aria-label="Increase mark by 1"
              >
                +
              </button>
            </div>

            <div className="marks-total-raw-text">
              Total Raw: {totalRaw || '—'}
            </div>

            {/* Real-time status indicator */}
            {scoreStatus !== 'idle' && (
              <div className="marks-status-area">
                {scoreStatus === 'unsaved' && (
                  <span className="marks-status-pill saving">Not saved yet</span>
                )}
                {scoreStatus === 'saving' && (
                  <span className="marks-status-pill saving">Saving...</span>
                )}
                {scoreStatus === 'saved' && (
                  <span className="marks-status-pill saved">Saved ✓</span>
                )}
                {scoreStatus === 'error' && (
                  <span className="marks-status-pill error" role="alert">{scoreError || 'Save failed'}</span>
                )}
                {scoreStatus === 'error' && unsavedRef.current && (conflict === 'marks'
                  ? <button type="button" className="btn-secondary btn-sm" onClick={showSaved}>Show saved marks</button>
                  : <button type="button" className="btn-secondary btn-sm" onClick={() => runPending()}>Try again</button>)}
              </div>
            )}
          </div>

          <div className="report-assessment-box">
            <span className="assessment-label">Overall Assessment</span>
            <p className="assessment-text">
              <MathText text={report.assessment || 'Unified evaluation completed.'} />
            </p>
          </div>
        </div>

        {/* Section Breakdown Steppers */}
        <div className="score-breakdown-section">
          <div className="score-breakdown-header">
            <span className="score-breakdown-title">
              <span className="breakdown-icon">📊</span> Section-by-Section Score Breakdown
            </span>
            {!linked && <p className="academic-muted" style={{ margin: '0.25rem 0 0', fontSize: '0.82rem', color: '#64748b' }}>
              Not every section mark is recorded, so the final mark is entered on its own.
            </p>}
          </div>

          <div className="score-cards-grid">
            {/* Section 1: D1 */}
            <div className="score-card">
              <div className="score-card-header">
                <span className="score-card-number">1</span>
                <span className="score-card-label" title={sections.objective.label}>
                  {sections.objective.label}
                </span>
              </div>
              <div className="section-stepper-widget">
                <button
                  type="button"
                  className="sec-step-btn decrement"
                  onClick={() => handleSectionStep('objective', -0.5)}
                  disabled={!sections.objective.score || sections.objective.max == null}
                  title="Decrease mark by 0.5"
                  aria-label="Decrease mark"
                >
                  −
                </button>
                <div className="sec-step-pill">
                  <input
                    type="number"
                    step="0.1"
                    min="0"
                    max={sections.objective.max ?? undefined}
                    placeholder="—"
                    onWheel={(e) => e.currentTarget.blur()}
                    className="sec-step-input"
                    value={sectionInputs.objective}
                    onChange={(e) => handleSectionInputChange('objective', e.target.value)}
                    onBlur={() => handleSectionInputBlur('objective')}
                    onKeyDown={(e) => e.key === 'Enter' && handleSectionInputBlur('objective')}
                    disabled={sections.objective.max == null}
                    aria-label="Section 1 mark"
                  />
                  <span className="sec-step-denom">/ {sections.objective.max ?? '—'}</span>
                </div>
                <button
                  type="button"
                  className="sec-step-btn increment"
                  onClick={() => handleSectionStep('objective', 0.5)}
                  disabled={sections.objective.max == null || sections.objective.score >= sections.objective.max}
                  title="Increase mark by 0.5"
                  aria-label="Increase mark"
                >
                  +
                </button>
              </div>
            </div>

            {/* Section 2: D2 */}
            <div className="score-card">
              <div className="score-card-header">
                <span className="score-card-number">2</span>
                <span className="score-card-label" title={sections.problem.label}>
                  {sections.problem.label}
                </span>
              </div>
              <div className="section-stepper-widget">
                <button
                  type="button"
                  className="sec-step-btn decrement"
                  onClick={() => handleSectionStep('problem', -0.5)}
                  disabled={!sections.problem.score || sections.problem.max == null}
                  title="Decrease mark by 0.5"
                  aria-label="Decrease mark"
                >
                  −
                </button>
                <div className="sec-step-pill">
                  <input
                    type="number"
                    step="0.1"
                    min="0"
                    max={sections.problem.max ?? undefined}
                    placeholder="—"
                    onWheel={(e) => e.currentTarget.blur()}
                    className="sec-step-input"
                    value={sectionInputs.problem}
                    onChange={(e) => handleSectionInputChange('problem', e.target.value)}
                    onBlur={() => handleSectionInputBlur('problem')}
                    onKeyDown={(e) => e.key === 'Enter' && handleSectionInputBlur('problem')}
                    disabled={sections.problem.max == null}
                    aria-label="Section 2 mark"
                  />
                  <span className="sec-step-denom">/ {sections.problem.max ?? '—'}</span>
                </div>
                <button
                  type="button"
                  className="sec-step-btn increment"
                  onClick={() => handleSectionStep('problem', 0.5)}
                  disabled={sections.problem.max == null || sections.problem.score >= sections.problem.max}
                  title="Increase mark by 0.5"
                  aria-label="Increase mark"
                >
                  +
                </button>
              </div>
            </div>

            {/* Section 3: D3 */}
            <div className="score-card">
              <div className="score-card-header">
                <span className="score-card-number">3</span>
                <span className="score-card-label" title={sections.logic.label}>
                  {sections.logic.label}
                </span>
              </div>
              <div className="section-stepper-widget">
                <button
                  type="button"
                  className="sec-step-btn decrement"
                  onClick={() => handleSectionStep('logic', -0.5)}
                  disabled={!sections.logic.score || sections.logic.max == null}
                  title="Decrease mark by 0.5"
                  aria-label="Decrease mark"
                >
                  −
                </button>
                <div className="sec-step-pill">
                  <input
                    type="number"
                    step="0.1"
                    min="0"
                    max={sections.logic.max ?? undefined}
                    placeholder="—"
                    onWheel={(e) => e.currentTarget.blur()}
                    className="sec-step-input"
                    value={sectionInputs.logic}
                    onChange={(e) => handleSectionInputChange('logic', e.target.value)}
                    onBlur={() => handleSectionInputBlur('logic')}
                    onKeyDown={(e) => e.key === 'Enter' && handleSectionInputBlur('logic')}
                    disabled={sections.logic.max == null}
                    aria-label="Section 3 mark"
                  />
                  <span className="sec-step-denom">/ {sections.logic.max ?? '—'}</span>
                </div>
                <button
                  type="button"
                  className="sec-step-btn increment"
                  onClick={() => handleSectionStep('logic', 0.5)}
                  disabled={sections.logic.max == null || sections.logic.score >= sections.logic.max}
                  title="Increase mark by 0.5"
                  aria-label="Increase mark"
                >
                  +
                </button>
              </div>
            </div>

            {/* Section 4: D4 */}
            <div className="score-card">
              <div className="score-card-header">
                <span className="score-card-number">4</span>
                <span className="score-card-label" title={sections.variables.label}>
                  {sections.variables.label}
                </span>
              </div>
              <div className="section-stepper-widget">
                <button
                  type="button"
                  className="sec-step-btn decrement"
                  onClick={() => handleSectionStep('variables', -0.5)}
                  disabled={!sections.variables.score || sections.variables.max == null}
                  title="Decrease mark by 0.5"
                  aria-label="Decrease mark"
                >
                  −
                </button>
                <div className="sec-step-pill">
                  <input
                    type="number"
                    step="0.1"
                    min="0"
                    max={sections.variables.max ?? undefined}
                    placeholder="—"
                    onWheel={(e) => e.currentTarget.blur()}
                    className="sec-step-input"
                    value={sectionInputs.variables}
                    onChange={(e) => handleSectionInputChange('variables', e.target.value)}
                    onBlur={() => handleSectionInputBlur('variables')}
                    onKeyDown={(e) => e.key === 'Enter' && handleSectionInputBlur('variables')}
                    disabled={sections.variables.max == null}
                    aria-label="Section 4 mark"
                  />
                  <span className="sec-step-denom">/ {sections.variables.max ?? '—'}</span>
                </div>
                <button
                  type="button"
                  className="sec-step-btn increment"
                  onClick={() => handleSectionStep('variables', 0.5)}
                  disabled={sections.variables.max == null || sections.variables.score >= sections.variables.max}
                  title="Increase mark by 0.5"
                  aria-label="Increase mark"
                >
                  +
                </button>
              </div>
            </div>

            {/* Section 5: D5 */}
            <div className="score-card">
              <div className="score-card-header">
                <span className="score-card-number">5</span>
                <span className="score-card-label" title={sections.observation.label}>
                  {sections.observation.label}
                </span>
              </div>
              <div className="section-stepper-widget">
                <button
                  type="button"
                  className="sec-step-btn decrement"
                  onClick={() => handleSectionStep('observation', -0.5)}
                  disabled={!sections.observation.score || sections.observation.max == null}
                  title="Decrease mark by 0.5"
                  aria-label="Decrease mark"
                >
                  −
                </button>
                <div className="sec-step-pill">
                  <input
                    type="number"
                    step="0.1"
                    min="0"
                    max={sections.observation.max ?? undefined}
                    placeholder="—"
                    onWheel={(e) => e.currentTarget.blur()}
                    className="sec-step-input"
                    value={sectionInputs.observation}
                    onChange={(e) => handleSectionInputChange('observation', e.target.value)}
                    onBlur={() => handleSectionInputBlur('observation')}
                    onKeyDown={(e) => e.key === 'Enter' && handleSectionInputBlur('observation')}
                    disabled={sections.observation.max == null}
                    aria-label="Section 5 mark"
                  />
                  <span className="sec-step-denom">/ {sections.observation.max ?? '—'}</span>
                </div>
                <button
                  type="button"
                  className="sec-step-btn increment"
                  onClick={() => handleSectionStep('observation', 0.5)}
                  disabled={sections.observation.max == null || sections.observation.score >= sections.observation.max}
                  title="Increase mark by 0.5"
                  aria-label="Increase mark"
                >
                  +
                </button>
              </div>
            </div>
          </div>
        </div>

        {/* Schema 2.0 Strengths & Recommendations Card */}
        {((report.strengths && report.strengths.length > 0) || (report.recommendations && report.recommendations.length > 0)) && (
          <div className="report-insights-grid">
            {report.strengths && report.strengths.length > 0 && (
              <div className="insight-card strengths-card">
                <h4>💪 Key Strengths</h4>
                <ul>
                  {report.strengths.map((str, idx) => (
                    <li key={idx}><MathText text={str} /></li>
                  ))}
                </ul>
              </div>
            )}

            {report.recommendations && report.recommendations.length > 0 && (
              <div className="insight-card recommendations-card">
                <h4>🎯 Recommendations & Improvements</h4>
                <ul>
                  {report.recommendations.map((rec, idx) => (
                    <li key={idx}><MathText text={rec} /></li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        )}

        {/* Schema 2.0 Criteria Scores Justification Section */}
        {report.criteriaScores && Object.keys(report.criteriaScores).length > 0 && (
          <div className="report-criteria-block">
            <h3 className="section-title">📐 Criteria Assessment & Justifications</h3>
            <div className="criteria-cards-grid">
              {Object.entries(report.criteriaScores).map(([dKey, dVal]) => (
                <div key={dKey} className="criterion-detail-card">
                  <div className="criterion-card-header">
                    <span className="criterion-key">{dKey}</span>
                    <span className="criterion-name">{dVal.name || dKey}</span>
                    <span className="criterion-score-badge">
                      {dVal.score ?? '—'}{dVal.max_score ? ` / ${dVal.max_score}` : ''}
                    </span>
                  </div>
                  {dVal.justification && (
                    <p className="criterion-justification"><MathText text={dVal.justification} /></p>
                  )}
                </div>
              ))}
            </div>
          </div>
        )}

        {/* Detailed Program / Markdown Analysis */}
        <div className="report-section-block">
          <h3 className="section-title">
            🔬 Detailed Program Analysis ({programKeys.length > 0 ? `${programKeys.length} Assigned Programs` : 'Evaluation Markdown'})
          </h3>

          {programKeys.length > 0 ? (
            <div className="program-list">
              {programKeys.map((pKey) => {
                const prog = programs[pKey];
                return (
                  <div key={pKey} className="program-item-card">
                    <div className="program-header">
                      <span className="program-tag">{pKey}</span>
                      <span className={`program-status-pill ${prog.status || 'detected'}`}>
                        {prog.status || 'detected'}
                      </span>
                      {prog.source_pages && (
                        <span className="program-pages">
                          Pages: {prog.source_pages.join(', ')}
                        </span>
                      )}
                    </div>

                    <div className="program-details-grid">
                      {prog.problem_understanding && (
                        <div className="program-field">
                          <strong>Problem Understanding:</strong>
                          <p><MathText text={prog.problem_understanding} /></p>
                        </div>
                      )}

                      {prog.logic_approach && (
                        <div className="program-field">
                          <strong>Logic / Approach Used:</strong>
                          <p><MathText text={prog.logic_approach} /></p>
                        </div>
                      )}

                      {prog.important_variables && prog.important_variables.length > 0 && (
                        <div className="program-field">
                          <strong>Important Variables:</strong>
                          <div className="variables-table-wrap">
                            <table className="mini-table">
                              <thead>
                                <tr>
                                  <th>Variable</th>
                                  <th>Purpose</th>
                                </tr>
                              </thead>
                              <tbody>
                                {prog.important_variables.map((v, idx) => (
                                  <tr key={idx}>
                                    <td><code>{v.variable}</code></td>
                                    <td><MathText text={v.purpose} /></td>
                                  </tr>
                                ))}
                              </tbody>
                            </table>
                          </div>
                        </div>
                      )}

                      {prog.what_i_observed && (
                        <div className="program-field">
                          <strong>What I Observed:</strong>
                          <p><MathText text={prog.what_i_observed} /></p>
                        </div>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          ) : report.rawEvaluationMarkdown ? (
            <MarkdownReportRenderer content={report.rawEvaluationMarkdown} />
          ) : (
            <p style={{ color: '#64748b' }}>No program-specific analysis details available.</p>
          )}
        </div>

        {/* Teacher Feedback Section */}
        <div className="report-feedback-section">
          <div className="feedback-section-header">
            <h3>📝 Teacher Feedback</h3>
            <p className="feedback-hint">
              Review status and feedback are stored strictly for <strong>{report.studentId} + {report.week}</strong> and do NOT alter the AI evaluation scores.
            </p>
          </div>

          {saveSuccess && !feedbackDirty && (
            <div className="alert-message success">
              <span>✅</span>
              <div>Teacher feedback saved successfully for {report.studentId} ({report.week})!</div>
            </div>
          )}

          {saveError && (
            <div className="alert-message error">
              <span>⚠️</span>
              <div role="alert">{saveError}</div>
              {conflict === 'feedback' && <button type="button" className="btn-secondary btn-sm" onClick={showSaved}>Show saved feedback</button>}
            </div>
          )}

          <form onSubmit={handleSaveFeedback} className="feedback-form">
            <div className="form-group" style={{ marginBottom: '1.25rem' }}>
              <label className="form-label" style={{ marginBottom: '0.5rem' }}>
                Reviewed?
              </label>
              <div className="review-toggle-buttons">
                <button
                  type="button"
                  className={`btn-review-toggle ${reviewed ? 'selected-yes' : ''}`}
                  onClick={() => changeFeedback({ reviewed: true })}
                >
                  ✓ Yes
                </button>
                <button
                  type="button"
                  className={`btn-review-toggle ${!reviewed ? 'selected-no' : ''}`}
                  onClick={() => changeFeedback({ reviewed: false })}
                >
                  ✕ No
                </button>
              </div>
            </div>

            <div className="form-group" style={{ marginBottom: '1.5rem' }}>
              <label className="form-label" htmlFor={isSideBySide ? "feedbackTextInput-sbs" : "feedbackTextInput"}>
                Feedback:
              </label>
              <textarea
                id={isSideBySide ? "feedbackTextInput-sbs" : "feedbackTextInput"}
                className="form-input feedback-textarea"
                rows="4"
                placeholder="Enter feedback for this student..."
                value={feedbackText}
                onChange={(e) => changeFeedback({ feedbackText: e.target.value })}
              />
            </div>

            <div style={{ display: 'flex', gap: '0.75rem', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', gap: '0.75rem', alignItems: 'center' }}>
                <button
                  type="submit"
                  className="btn-primary"
                  disabled={savingFeedback}
                >
                  {savingFeedback ? '💾 Saving...' : 'Save Feedback'}
                </button>
                <button
                  type="button"
                  className="btn-secondary"
                  onClick={handleBack}
                >
                  Back to Table
                </button>
                {feedbackDirty && !savingFeedback && <span className="marks-status-pill saving" role="status">Feedback not saved yet</span>}
              </div>
              <button
                type="button"
                className="btn-delete-report-danger"
                onClick={handleDeleteReport}
                disabled={deleting}
              >
                <span>🗑️</span> {deleting ? 'Deleting...' : 'Delete Report'}
              </button>
            </div>
          </form>
        </div>
      </>
    );
  };

  return (
    <div className="teacher-report-container">
      {/* Top Navigation Bar */}
      <div className="report-header-bar">
        <button type="button" className="btn-secondary" onClick={handleBack}>
          ← Back to Evaluation Table
        </button>

        <div className="report-badge-group">
          <span className="student-badge">Student ID: <strong>{report.studentId}</strong></span>
          <span className="week-badge">{report.week}</span>
          {report.sectionId && <span className="section-badge">{report.sectionId}</span>}

          {/* Model Tag Badge */}
          {report.provider && (
            <span className={`provider-model-badge ${report.provider}`}>
              {report.provider === 'gemini' ? 'Gemini' : 'Ollama'}
              {report.modelName ? ` • ${report.modelName}` : ''}
            </span>
          )}

          {/* Academic Grade Badge */}
          {report.grade && (
            <span className={`academic-grade-badge ${report.grade.startsWith('A') || report.grade.startsWith('B') ? 'grade-good' : 'grade-fail'}`}>
              Grade: <strong>{report.grade}</strong>
            </span>
          )}

          {/* Status Badge */}
          {report.status && (
            <span className={`approval-status-badge ${report.status === 'Approved' ? 'approved' : 'revision'}`}>
              {report.status}
            </span>
          )}

          <span className={`review-badge-header ${reviewed ? 'reviewed' : 'not-reviewed'}`}>
            {reviewed ? 'Reviewed ✓' : 'Not Reviewed'}
          </span>

          <button
            type="button"
            className="btn-email-report-action"
            onClick={() => setIsEmailModalOpen(true)}
            title={`Email ${report.week} report for ${report.studentId} via Gmail SMTP`}
          >
            <span>📧</span> Email Report
          </button>

          <button
            type="button"
            className="btn-delete-report-danger"
            onClick={handleDeleteReport}
            disabled={deleting}
            title={`Delete ${report.week} evaluation report for ${report.studentId}`}
          >
            <span>🗑️</span> {deleting ? 'Deleting...' : 'Delete'}
          </button>
        </div>
      </div>

      {/* Top Bar with Navigation Tabs and Select Report switcher */}
      <div className="report-tabs-and-switcher-bar">
        <div className="report-nav-tabs" role="tablist">
          <button
            type="button"
            className={`report-nav-tab ${activeTab === 'evaluation' ? 'active' : ''}`}
            onClick={() => setActiveTab('evaluation')}
          >
            <span>📊 Evaluation Report</span>
          </button>
          <button
            type="button"
            className={`report-nav-tab ${activeTab === 'side-by-side' ? 'active' : ''}`}
            onClick={() => {
              setActiveTab('side-by-side');
              if (report.pdfAvailable !== false) {
                // Let the file download run while the dynamically imported viewer loads.
                void evaluationService.getStudentPdfData(report.studentId, report.week, false, {
                  semester: semester ?? report.semester,
                  sessionYear: report.sessionYear,
                  courseId: report.courseId,
                }).catch(() => {});
              }
            }}
            title="Compare OCR extracted text and original PDF side by side"
          >
            <span>◫ Side-by-Side</span>
          </button>
        </div>

        {/* Report Selector: Select report to view when multiple exist (only on Evaluation tab) */}
        {activeTab === 'evaluation' && report.availableProviders && report.availableProviders.length > 1 && (
          <div className="report-select-model-group">
            <span className="report-select-model-label">Select Report:</span>
            <div className="report-select-model-pills">
              {report.availableProviders.map((prov) => {
                const isGemini = prov.toLowerCase() === 'gemini';
                const isOllama = prov.toLowerCase() === 'ollama';
                const isCurrent = (selectedProvider || report.provider || 'gemini').toLowerCase() === prov.toLowerCase();
                return (
                  <button
                    key={prov}
                    type="button"
                    className={`model-select-pill-btn ${isCurrent ? 'active' : ''}`}
                    onClick={() => handleSwitchProvider(prov)}
                    disabled={loading || switchingProvider}
                    title={`View ${isGemini ? 'Gemini' : isOllama ? 'Ollama' : prov} evaluation report`}
                  >
                    <span>{isGemini ? '🤖 Gemini' : isOllama ? '🦙 Ollama' : prov}</span>
                  </button>
                );
              })}
            </div>
          </div>
        )}
      </div>

      {/* Side-by-Side View (OCR Extracted Text OR Ollama Report OR Gemini Report + Student Uploaded PDF) */}
      {activeTab === 'side-by-side' && (
        <div className="report-side-by-side-layout">
          <div className="side-by-side-column ocr-column">
            {/* Left Column Header with 3-way toggle */}
            <div className="side-by-side-pane-header">
              <div className="side-by-side-pane-title">
                {sideBySideMode === 'ocr' && <><span>📄</span> OCR Extracted Text</>}
                {sideBySideMode === 'gemini' && <><span>🤖</span> Gemini Evaluation Report</>}
                {sideBySideMode === 'ollama' && <><span>🦙</span> Ollama Evaluation Report</>}
                {sideBySideMode !== 'ocr' && sideBySideMode !== 'gemini' && sideBySideMode !== 'ollama' && (
                  <><span>📊</span> {sideBySideMode.toUpperCase()} Report</>
                )}
              </div>
              <div className="side-by-side-pane-toggle-pills" role="tablist">
                <button
                  type="button"
                  className={`pane-toggle-pill ${sideBySideMode === 'ocr' ? 'active' : ''}`}
                  onClick={() => setSideBySideMode('ocr')}
                  title="View OCR extracted text alongside PDF"
                >
                  <span>📄 OCR Text</span>
                </button>
                <button
                  type="button"
                  className={`pane-toggle-pill ${sideBySideMode === 'gemini' ? 'active' : ''}`}
                  onClick={() => handleSideBySideSelect('gemini')}
                  disabled={loading || switchingProvider}
                  title="View Gemini evaluation report alongside PDF"
                >
                  <span>🤖 Gemini Report</span>
                </button>
                <button
                  type="button"
                  className={`pane-toggle-pill ${sideBySideMode === 'ollama' ? 'active' : ''}`}
                  onClick={() => handleSideBySideSelect('ollama')}
                  disabled={loading || switchingProvider}
                  title="View Ollama evaluation report alongside PDF"
                >
                  <span>🦙 Ollama Report</span>
                </button>
              </div>
            </div>

            {/* Pane Content based on selection */}
            {sideBySideMode === 'ocr' ? (
              <ExtractedTextViewer
                studentId={report.studentId}
                week={report.week}
                report={report}
              />
            ) : sideBySideMode === 'ollama' && !hasProviderReport('ollama') ? (
              renderEmptyProviderCard('ollama')
            ) : sideBySideMode === 'gemini' && !hasProviderReport('gemini') ? (
              renderEmptyProviderCard('gemini')
            ) : (
              <div className="side-by-side-report-scroll-view">
                {renderEvaluationContent(true)}
              </div>
            )}
          </div>

          <div className="side-by-side-column pdf-column">
            <Suspense fallback={<p role="status">Loading PDF viewer…</p>}>
              <UploadedPdfViewer studentId={report.studentId} week={report.week} semester={semester ?? report.semester} report={report} />
            </Suspense>
          </div>
        </div>
      )}

      {/* Evaluation Report Card */}
      {activeTab === 'evaluation' && (
        <div className="report-main-card">
          {renderEvaluationContent(false)}
        </div>
      )}

      {/* Email Report Modal */}
      <EmailReportModal
        isOpen={isEmailModalOpen}
        onClose={() => setIsEmailModalOpen(false)}
        studentId={report.studentId}
        week={report.week}
        provider={selectedProvider || report.provider}
        availableProviders={report.availableProviders}
        studentEmail={report.studentEmail}
        semester={report.semester}
        sessionYear={report.sessionYear}
        courseId={report.courseId}
      />
    </div>
  );
}
