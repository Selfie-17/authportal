import React, { useCallback, useEffect, useRef, useState } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import Navbar from '../components/Navbar';
import { selfLearningService } from '../services/selfLearningService';
import CourseOutlineSidebar from '../components/self-learning/CourseOutlineSidebar';
import LessonCodeRunner from '../components/self-learning/LessonCodeRunner';
import LessonAiTutor from '../components/self-learning/LessonAiTutor';
import { COURSES } from '../data/selfLearningCourses';
import '../styles/portal.css';
import '../styles/self-learning.css';

function hasCompilerSupport(courseId) {
  return courseId === 'c' || courseId === 'oop' || courseId === 'dsa';
}

const LESSONS_PATH = '/student/self-learning';

/** The lesson page's own address for a link such as /student/self-learning/c/5, or '' for the course list. */
function lessonHash(courseId, topicNumber) {
  const course = COURSES.find((item) => item.id === courseId);
  const topic = topicNumber === undefined ? 1 : Number(topicNumber);
  if (!course || !Number.isInteger(topic) || topic < 1 || topic > course.t.length) return '';
  return `#${courseId}-${String(topic).padStart(2, '0')}`;
}

export default function SelfLearningPage() {
  const params = useParams();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const [frameSrc] = useState(() => `/self-learning/index.html?view=student&theme=student${lessonHash(params.courseId, params.topicNumber)}`);
  const framePathRef = useRef(null);
  const unsavedTicksRef = useRef(new Map());
  const lastTicksRef = useRef(new Map());
  const savedPartRef = useRef('');
  const [progressError, setProgressError] = useState('');
  const [saveError, setSaveError] = useState('');
  const iframeRef = useRef(null);
  const splitRef = useRef(null);

  const [viewState, setViewState] = useState({
    view: 'home',
    courseId: null,
    courseName: 'Self Learning',
    courseLang: 'C / Java / Python',
    topicNumber: null,
    topicTitle: '',
    lang: 'en',
    currentPart: '',
  });
  const [progressTopics, setProgressTopics] = useState([]);
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  const [mobileOutlineOpen, setMobileOutlineOpen] = useState(false);
  const [runnerCode, setRunnerCode] = useState('');
  const [runnerVersion, setRunnerVersion] = useState(0);
  const [tutorPrompt, setTutorPrompt] = useState('');
  const [tutorPromptVersion, setTutorPromptVersion] = useState(0);
  const [mobileTab, setMobileTab] = useState('lesson');
  const [compilerWidthPct, setCompilerWidthPct] = useState(39);
  const dbProgressRef = useRef(null);

  const sendProgress = useCallback(() => {
    const data = dbProgressRef.current;
    if (!data) return;
    iframeRef.current?.contentWindow?.postMessage(
      { type: 'sl:hydrate', lang: data.preferredLanguage || 'en', topics: data.topics || [] },
      window.location.origin,
    );
  }, []);

  const loadProgress = useCallback(() => {
    setProgressError('');
    return selfLearningService.getProgress()
      .then((data) => {
        dbProgressRef.current = data;
        setProgressTopics(Array.isArray(data.topics) ? data.topics : []);
        sendProgress();
      })
      .catch(() => setProgressError('Your saved progress could not be loaded. You can keep reading, but new progress is not saved until it loads.'));
  }, [sendProgress]);

  useEffect(() => { loadProgress(); }, [loadProgress]);

  // A link or the address bar asked for another lesson than the one that is open.
  useEffect(() => {
    if (framePathRef.current === null || framePathRef.current === pathname) return;
    const hash = lessonHash(params.courseId, params.topicNumber);
    if (hash) {
      iframeRef.current?.contentWindow?.postMessage(
        { type: 'sl:navigate-topic', courseId: params.courseId, topicNumber: Number(params.topicNumber || 1) },
        window.location.origin,
      );
    }
  }, [pathname, params.courseId, params.topicNumber]);

  useEffect(() => {
    const send = (progress) => selfLearningService.saveProgress(progress)
      .then((updated) => {
        if (updated?.topics) setProgressTopics(updated.topics);
        setSaveError('');
      });
    // A finished lesson is reported only once, so it waits here until it is really saved.
    const resend = () => {
      const [first] = unsavedTicksRef.current.values();
      if (!first) return undefined;
      return send(first).then(() => {
        const key = `${first.courseId}/${first.topicNumber}`;
        if (unsavedTicksRef.current.get(key) === first) unsavedTicksRef.current.delete(key);
        return resend();
      });
    };
    const save = (progress) => {
      const key = `${progress.courseId}/${progress.topicNumber}`;
      const tick = progress.completed || progress.undo;
      // Only the student's last choice for a lesson counts, whatever order the answers arrive in.
      if (tick) lastTicksRef.current.set(key, progress);
      const isLast = () => tick && lastTicksRef.current.get(key) === progress;
      return send(progress)
        .then(() => {
          if (isLast()) unsavedTicksRef.current.delete(key);
          return resend();
        })
        .catch(() => {
          if (isLast()) unsavedTicksRef.current.set(key, progress);
          savedPartRef.current = '';
          setSaveError('Your latest progress could not be saved. Check your connection; it is saved again when you continue.');
        });
    };

    const handleMessage = (ev) => {
      // Only the lesson page inside our own frame may send messages.
      if (ev.origin !== window.location.origin || ev.source !== iframeRef.current?.contentWindow) return;
      const data = ev.data;
      if (!data || typeof data !== 'object') return;

      if (data.type === 'sl:state') {
        setViewState((prev) => ({
          ...prev,
          view: data.view || 'home',
          courseId: data.courseId || null,
          courseName: data.courseName || 'Self Learning',
          courseLang: data.courseLang || 'C / Java / Python',
          topicNumber: data.topicNumber || null,
          topicTitle: data.topicTitle || '',
          lang: data.lang || 'en',
          currentPart: data.currentPart || '',
        }));

        const inLesson = data.view === 'study' && data.courseId && data.topicNumber;
        const path = inLesson ? `${LESSONS_PATH}/${data.courseId}/${data.topicNumber}` : LESSONS_PATH;
        if (framePathRef.current !== path) {
          framePathRef.current = path;
          navigate(path, { replace: true });
        }
        const part = `${path}:${data.unlockedPart || 0}`;
        // Saved only once the student's own progress is loaded, and only when something changed.
        if (data.ready && inLesson && savedPartRef.current !== part) {
          savedPartRef.current = part;
          save({ courseId: data.courseId, topicNumber: data.topicNumber, completed: false, unlockedPart: data.unlockedPart || 0 });
        }
      } else if (data.type === 'sl:lang') {
        selfLearningService.savePreferences(data.lang)
          .then(() => setSaveError(''))
          .catch(() => setSaveError('Your language choice could not be saved.'));
      } else if (data.type === 'sl:done') {
        save({ courseId: data.courseId, topicNumber: data.topicNumber, completed: Boolean(data.completed), undo: !data.completed });
      } else if (data.type === 'sl:try-in-compiler') {
        setRunnerCode(data.code || '');
        setRunnerVersion((v) => v + 1);
        setMobileTab('compiler');
      } else if (data.type === 'sl:tutor-ask' && data.question) {
        setTutorPrompt(data.question);
        setTutorPromptVersion((v) => v + 1);
      }
    };

    const handleOnline = () => resend()?.catch(() => {});

    window.addEventListener('message', handleMessage);
    window.addEventListener('online', handleOnline);
    return () => {
      window.removeEventListener('message', handleMessage);
      window.removeEventListener('online', handleOnline);
    };
  }, [navigate]);

  const handleSelectTopic = (cId, tNum) => {
    iframeRef.current?.contentWindow?.postMessage(
      { type: 'sl:navigate-topic', courseId: cId, topicNumber: tNum },
      window.location.origin,
    );
    setMobileTab('lesson');
  };

  const startResize = (e) => {
    e.preventDefault();
    const container = splitRef.current;
    if (!container) return;
    const onMove = (moveEvent) => {
      const rect = container.getBoundingClientRect();
      const rightPct = ((rect.right - moveEvent.clientX) / rect.width) * 100;
      setCompilerWidthPct(Math.max(28, Math.min(50, rightPct)));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const inStudyRoom = viewState.view === 'study' && Boolean(viewState.courseId);
  const showCompiler = inStudyRoom && hasCompilerSupport(viewState.courseId);

  return (
    <div className="portal-layout sl-full-shell">
      <Navbar />
      <main className="sl-full-main">
        {(progressError || saveError) && (
          <div className="alert-message error" role="alert">
            <div>{progressError || saveError}</div>
            {progressError && <button type="button" className="btn-secondary" onClick={loadProgress}>Try again</button>}
          </div>
        )}
        {inStudyRoom && (
          <div className="sl-mobile-controls">
            <button
              type="button"
              className="sl-mobile-tab"
              onClick={() => {
                setSidebarCollapsed(false);
                setMobileOutlineOpen(true);
              }}
            >
              ☰ Course outline
            </button>

            {showCompiler && (
              <div className="sl-mobile-tabs" role="tablist" aria-label="Study room view">
                <button
                  type="button"
                  role="tab"
                  aria-selected={mobileTab === 'lesson'}
                  className={`sl-mobile-tab ${mobileTab === 'lesson' ? 'active' : ''}`}
                  onClick={() => setMobileTab('lesson')}
                >
                  Lesson
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={mobileTab === 'compiler'}
                  className={`sl-mobile-tab ${mobileTab === 'compiler' ? 'active' : ''}`}
                  onClick={() => setMobileTab('compiler')}
                >
                  Compiler
                </button>
              </div>
            )}
          </div>
        )}

        <div
          ref={splitRef}
          className={`sl-three-panel ${inStudyRoom ? 'in-study' : ''} ${showCompiler ? 'has-compiler' : ''} ${sidebarCollapsed ? 'sidebar-collapsed' : ''}`}
          style={showCompiler ? { '--sl-compiler-width': `${compilerWidthPct}%` } : undefined}
        >
          {inStudyRoom && (
            <CourseOutlineSidebar
              courseId={viewState.courseId}
              currentTopicNumber={viewState.topicNumber}
              progressTopics={progressTopics}
              collapsed={sidebarCollapsed}
              mobileOpen={mobileOutlineOpen}
              onToggleCollapse={() => setSidebarCollapsed((c) => !c)}
              onCloseMobile={() => setMobileOutlineOpen(false)}
              onSelectTopic={handleSelectTopic}
            />
          )}

          <div className={`sl-iframe-pane ${showCompiler && mobileTab === 'compiler' ? 'sl-mobile-hidden' : ''}`}>
            <iframe
              ref={iframeRef}
              src={frameSrc}
              title="Self-learning programming courses"
              className="sl-iframe"
              onLoad={sendProgress}
            />
          </div>

          {showCompiler && (
            <>
              <div
                className="sl-split-resizer"
                role="separator"
                aria-orientation="vertical"
                aria-label="Resize lesson and compiler panels"
                onMouseDown={startResize}
              />
              <aside className={`sl-full-compiler-pane ${mobileTab === 'lesson' ? 'sl-mobile-hidden' : ''}`}>
                <LessonCodeRunner
                  courseId={viewState.courseId}
                  externalCode={runnerCode}
                  externalVersion={runnerVersion}
                />
              </aside>
            </>
          )}
        </div>
      </main>

      <LessonAiTutor
        courseName={viewState.courseName}
        courseLang={viewState.courseLang}
        topicTitle={viewState.topicTitle}
        language={viewState.lang}
        currentPart={viewState.currentPart}
        externalPrompt={tutorPrompt}
        externalPromptVersion={tutorPromptVersion}
      />
    </div>
  );
}
