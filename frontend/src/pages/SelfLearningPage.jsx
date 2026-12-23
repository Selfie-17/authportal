import React, { useEffect, useRef, useState } from 'react';
import Navbar from '../components/Navbar';
import { authService } from '../services/authService';
import { selfLearningService } from '../services/selfLearningService';
import CourseOutlineSidebar from '../components/self-learning/CourseOutlineSidebar';
import LessonCodeRunner from '../components/self-learning/LessonCodeRunner';
import LessonAiTutor from '../components/self-learning/LessonAiTutor';
import '../styles/portal.css';
import '../styles/self-learning.css';

function hasCompilerSupport(courseId) {
  return courseId === 'c' || courseId === 'oop' || courseId === 'dsa';
}

export default function SelfLearningPage() {
  const isStudent = authService.getAuthUser()?.role === 'STUDENT';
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

  useEffect(() => {
    let active = true;
    selfLearningService
      .getProgress()
      .then((data) => {
        if (!active || !data) return;
        dbProgressRef.current = data;
        setProgressTopics(Array.isArray(data.topics) ? data.topics : []);
        iframeRef.current?.contentWindow?.postMessage(
          {
            type: 'sl:hydrate',
            lang: data.preferredLanguage || 'en',
            topics: data.topics || [],
          },
          '*',
        );
      })
      .catch(() => {});
    return () => { active = false; };
  }, []);

  useEffect(() => {
    const handleMessage = (ev) => {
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

        if (data.lang) {
          selfLearningService.savePreferences(data.lang).catch(() => {});
        }
        if (data.view === 'study' && data.courseId && data.topicNumber) {
          selfLearningService
            .saveProgress({
              courseId: data.courseId,
              topicNumber: data.topicNumber,
              completed: Boolean(data.completed),
              unlockedPart: data.unlockedPart || 0,
              completedActivities: '',
            })
            .then((updated) => {
              if (updated?.topics) setProgressTopics(updated.topics);
            })
            .catch(() => {});
        }
      } else if (data.type === 'sl:done-map' && data.done) {
        const doneEntries = Object.entries(data.done);
        setProgressTopics((prev) => {
          const map = new Map(prev.map((t) => [`${t.courseId}:${t.topicNumber}`, { ...t }]));
          doneEntries.forEach(([key, val]) => {
            const [cId, idxStr] = key.split(':');
            const tNum = Number(idxStr) + 1;
            if (cId && tNum >= 1 && val) {
              const existing = map.get(`${cId}:${tNum}`) || { courseId: cId, topicNumber: tNum };
              map.set(`${cId}:${tNum}`, { ...existing, completed: true });
            }
          });
          return Array.from(map.values());
        });

        doneEntries.forEach(([key, val]) => {
          const [cId, idxStr] = key.split(':');
          const tNum = Number(idxStr) + 1;
          if (cId && tNum >= 1 && val) {
            selfLearningService
              .saveProgress({
                courseId: cId,
                topicNumber: tNum,
                completed: true,
                unlockedPart: 0,
                completedActivities: '',
              })
              .catch(() => {});
          }
        });
      } else if (data.type === 'sl:try-in-compiler') {
        setRunnerCode(data.code || '');
        setRunnerVersion((v) => v + 1);
        setMobileTab('compiler');
      } else if (data.type === 'sl:tutor-ask' && data.question) {
        setTutorPrompt(data.question);
        setTutorPromptVersion((v) => v + 1);
      }
    };

    window.addEventListener('message', handleMessage);
    return () => window.removeEventListener('message', handleMessage);
  }, []);

  const handleIframeLoad = () => {
    const data = dbProgressRef.current;
    if (data) {
      iframeRef.current?.contentWindow?.postMessage(
        {
          type: 'sl:hydrate',
          lang: data.preferredLanguage || 'en',
          topics: data.topics || [],
        },
        '*',
      );
    }
  };

  const handleSelectTopic = (cId, tNum) => {
    iframeRef.current?.contentWindow?.postMessage(
      { type: 'sl:navigate-topic', courseId: cId, topicNumber: tNum },
      '*',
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
        {inStudyRoom && (
          <div className="sl-mobile-controls">
            <button
              type="button"
              className="sl-mobile-tab"
              onClick={() => {
                if (isStudent) setSidebarCollapsed(false);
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
              src={isStudent ? '/self-learning/index.html?view=student' : '/self-learning/index.html'}
              title="Self-learning programming courses"
              className="sl-iframe"
              onLoad={handleIframeLoad}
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
