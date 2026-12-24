import React, { useState, useEffect, useRef, useMemo, useCallback } from 'react';
import Editor from '@monaco-editor/react';
import Navbar from '../components/Navbar';
import { authService } from '../services/authService';
import { compilerService } from '../services/compilerService';
import { CodingTracker } from '../services/codingAnalyticsService';
import '../styles/portal.css';
import '../styles/compiler.css';

const STARTER_FILES = [
  {
    path: 'programs/main.c',
    content: `#include <stdio.h>
#include "utils.h"

int main(void) {
    int n;
    printf("Enter a number: ");
    if (scanf("%d", &n) != 1) {
        fprintf(stderr, "Invalid integer input\\n");
        return 1;
    }

    if (is_even(n)) {
        printf("%d is Even\\n", n);
    } else {
        printf("%d is Odd\\n", n);
    }
    return 0;
}
`,
  },
  {
    path: 'programs/utils.h',
    content: `#ifndef UTILS_H
#define UTILS_H

int is_even(int n);

#endif
`,
  },
  {
    path: 'programs/utils.c',
    content: `#include "utils.h"

int is_even(int n) {
    return (n % 2) == 0;
}
`,
  },
  {
    path: 'java/Main.java',
    content: `import java.util.Scanner;

public class Main {
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        System.out.print("Enter a number: ");
        if (!sc.hasNextInt()) {
            System.err.println("Invalid integer input");
            return;
        }
        int n = sc.nextInt();
        System.out.println(n + (n % 2 == 0 ? " is Even" : " is Odd"));
    }
}
`,
  },
  {
    path: 'python/main.py',
    content: `import sys

def main():
    raw = sys.stdin.read().strip()
    if not raw:
        print("Enter a number: ")
        return
    try:
        n = int(raw.split()[0])
    except ValueError:
        print("Invalid integer input", file=sys.stderr)
        return
    print(f"{n} is {'Even' if n % 2 == 0 else 'Odd'}")

if __name__ == "__main__":
    main()
`,
  },
  {
    path: 'tests/input1.txt',
    content: '10\n',
  },
  {
    path: 'tests/input2.txt',
    content: '7\n',
  },
  {
    path: 'README.md',
    content: `# RGUKT Online Compiler Workspace

Supported Languages:
- C (GCC 13.3.0, C11 standard with -Wall -Wextra -lm)
- Java (OpenJDK 21)
- Python 3

Shortcuts:
- Ctrl + Enter     : Compile & Run
- Ctrl + S         : Save current file
- Ctrl + Shift + S : Save all files
- Ctrl + F / H     : Find & Replace
`,
  },
];

function getExt(path) {
  const idx = path.lastIndexOf('.');
  return idx >= 0 ? path.slice(idx + 1).toLowerCase() : 'txt';
}

function getMonacoLang(path) {
  const ext = getExt(path);
  if (ext === 'c' || ext === 'h') return 'c';
  if (ext === 'java') return 'java';
  if (ext === 'py') return 'python';
  if (ext === 'md') return 'markdown';
  return 'plaintext';
}

function detectCompilerLangFromPath(path) {
  const ext = getExt(path);
  if (ext === 'c' || ext === 'h') return 'c';
  if (ext === 'java') return 'java';
  if (ext === 'py') return 'python';
  return null;
}

function matchesEntryExt(path, lang) {
  if (lang === 'c') return path.endsWith('.c');
  if (lang === 'java') return path.endsWith('.java');
  if (lang === 'python') return path.endsWith('.py');
  return false;
}

function buildTree(files, extraFolders) {
  const folders = new Set(extraFolders || []);
  files.forEach((f) => {
    const parts = f.path.split('/');
    for (let i = 1; i < parts.length; i += 1) {
      folders.add(parts.slice(0, i).join('/'));
    }
  });
  return {
    folders: Array.from(folders).sort(),
    files: [...files].sort((a, b) => a.path.localeCompare(b.path)),
  };
}

export default function OnlineCompilerPage() {
  const user = authService.getAuthUser();
  const storageKey = `authportal_ide_ws_v1_${user?.id || 'anon'}`;

  const loadInitialState = () => {
    try {
      const raw = localStorage.getItem(storageKey);
      if (raw) {
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed.files) && parsed.files.length > 0) {
          const active = parsed.activeFile || parsed.files[0].path;
          const inferredLang = detectCompilerLangFromPath(active) || parsed.language || 'c';
          const validEntry =
            parsed.files.find((f) => f.path === parsed.entryFile && matchesEntryExt(f.path, inferredLang))?.path ||
            parsed.files.find((f) => matchesEntryExt(f.path, inferredLang))?.path ||
            parsed.entryFile;
          return { ...parsed, language: inferredLang, entryFile: validEntry };
        }
      }
    } catch {
      // ignore corrupted local storage
    }
    return {
      projectName: 'workspace',
      language: 'c',
      entryFile: 'programs/main.c',
      files: STARTER_FILES,
      savedMap: Object.fromEntries(STARTER_FILES.map((f) => [f.path, f.content])),
      folders: ['programs', 'java', 'python', 'tests'],
      openTabs: ['programs/main.c', 'java/Main.java', 'python/main.py'],
      activeFile: 'programs/main.c',
      stdin: '10\n',
    };
  };

  const initial = useMemo(loadInitialState, [storageKey]);

  const [projectName, setProjectName] = useState(initial.projectName || 'workspace');
  const [language, setLanguage] = useState(initial.language || 'c');
  const [entryFile, setEntryFile] = useState(initial.entryFile || 'programs/main.c');
  const [files, setFiles] = useState(initial.files);
  const [savedMap, setSavedMap] = useState(
    initial.savedMap || Object.fromEntries(initial.files.map((f) => [f.path, f.content]))
  );
  const [folders, setFolders] = useState(initial.folders || ['programs', 'java', 'tests']);
  const [expandedFolders, setExpandedFolders] = useState({ programs: true, java: true, tests: true });
  const [openTabs, setOpenTabs] = useState(initial.openTabs || [initial.files[0].path]);
  const [activeFile, setActiveFile] = useState(initial.activeFile || initial.files[0].path);
  const [stdin, setStdin] = useState(initial.stdin ?? '10\n');

  // Split editor & breadcrumb dropdown
  const [splitEditor, setSplitEditor] = useState(false);
  const [secondaryFile, setSecondaryFile] = useState('java/Main.java');
  const [crumbMenuFolder, setCrumbMenuFolder] = useState(null);

  // Drag & drop state
  const [draggedFile, setDraggedFile] = useState(null);
  const [dragOverFolder, setDragOverFolder] = useState(null);

  // Workbench UI state
  const [activityTab, setActivityTab] = useState('explorer');
  const [sidebarWidth, setSidebarWidth] = useState(224);
  const [sidebarCollapsed, setSidebarCollapsed] = useState(() =>
    typeof window !== 'undefined' ? window.innerWidth <= 900 : false
  );
  const [bottomHeight, setBottomHeight] = useState(() =>
    typeof window !== 'undefined' ? Math.min(280, Math.max(175, Math.round(window.innerHeight * 0.24))) : 210
  );
  const [bottomCollapsed, setBottomCollapsed] = useState(false);
  const [bottomTab, setBottomTab] = useState('terminal');
  const [metricsCollapsed, setMetricsCollapsed] = useState(false);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [cursorPos, setCursorPos] = useState({ line: 1, column: 1 });
  const [contextMenu, setContextMenu] = useState(null);
  const workbenchRef = useRef(null);

  // Multiple terminal tabs & run history
  const [terminals, setTerminals] = useState([{ id: 1, name: 'Terminal 1', result: null, error: '' }]);
  const [activeTermId, setActiveTermId] = useState(1);
  const [runHistory, setRunHistory] = useState([]);
  const [lastRunAt, setLastRunAt] = useState(null);

  // Follow the viewport until the user explicitly sets an editor preference.
  const [narrowScreen, setNarrowScreen] = useState(() => window.innerWidth <= 720);
  const compactEditor = narrowScreen;
  const [editorPreferences, setEditorPreferences] = useState({
    fontSize: 14.5,
    tabSize: 4,
  });
  const editorSettings = {
    fontFamily: '"JetBrains Mono", Consolas, monospace',
    minimap: !compactEditor,
    wordWrap: compactEditor ? 'on' : 'off',
    ...editorPreferences,
  };

  // Compiler execution state
  const [isRunning, setIsRunning] = useState(false);
  const abortRef = useRef(null);

  // Monaco refs
  const editorRef = useRef(null);
  const monacoRef = useRef(null);

  // Coding behaviour tracker refs
  const trackerRef = useRef(null);
  const activeMsRef = useRef(0);
  const lastEditAtRef = useRef(Date.now());
  const dirtySinceSnapRef = useRef(false);
  const filesRef = useRef(files);
  const activeFileRef = useRef(activeFile);

  useEffect(() => {
    filesRef.current = files;
  }, [files]);

  useEffect(() => {
    activeFileRef.current = activeFile;
  }, [activeFile]);

  // Persist workspace in localStorage
  useEffect(() => {
    try {
      localStorage.setItem(
        storageKey,
        JSON.stringify({
          projectName,
          language,
          entryFile,
          files,
          savedMap,
          folders,
          openTabs,
          activeFile,
          stdin,
        })
      );
    } catch {
      // ignore storage quota errors
    }
  }, [storageKey, projectName, language, entryFile, files, savedMap, folders, openTabs, activeFile, stdin]);

  // Initialize CodingTracker & 5s checkpoint / 30s snapshot timers only when tracking is enabled
  useEffect(() => {
    let cancelled = false;
    let fiveSecTimer = null;
    let thirtySecTimer = null;
    let unloadAttached = false;

    const tracker = new CodingTracker();
    trackerRef.current = tracker;

    const handleUnload = () => {
      tracker.end(activeMsRef.current);
    };

    tracker.start({ language, projectName }).then((sessionId) => {
      if (cancelled || !sessionId) return;

      fiveSecTimer = setInterval(() => {
        if (Date.now() - lastEditAtRef.current <= 15000) {
          activeMsRef.current += 5000;
          tracker.enqueue('ACTIVE_CHECKPOINT', activeFileRef.current, language, {
            activeDurationMs: activeMsRef.current,
          });
        }
        tracker.flush();
      }, 5000);

      thirtySecTimer = setInterval(() => {
        if (dirtySinceSnapRef.current) {
          dirtySinceSnapRef.current = false;
          tracker.snapshot({
            snapshotType: 'PERIODIC_30S',
            activeFile: activeFileRef.current,
            files: filesRef.current,
          });
        }
      }, 30000);

      window.addEventListener('beforeunload', handleUnload);
      unloadAttached = true;
    });

    return () => {
      cancelled = true;
      if (fiveSecTimer) clearInterval(fiveSecTimer);
      if (thirtySecTimer) clearInterval(thirtySecTimer);
      if (unloadAttached) window.removeEventListener('beforeunload', handleUnload);
      tracker.end(activeMsRef.current);
    };
  }, []);

  const activeTerminal = useMemo(
    () => terminals.find((t) => t.id === activeTermId) || terminals[0],
    [terminals, activeTermId]
  );
  const runResult = activeTerminal?.result || null;
  const runError = activeTerminal?.error || '';

  // Update Monaco diagnostic markers
  useEffect(() => {
    if (!monacoRef.current || !editorRef.current) return;
    const model = editorRef.current.getModel();
    if (!model) return;
    const problems = runResult?.problems || [];
    const matching = problems.filter((p) => p.file === activeFile || activeFile.endsWith(p.file));
    const markers = matching.map((p) => ({
      startLineNumber: Math.max(1, p.line),
      startColumn: Math.max(1, p.column || 1),
      endLineNumber: Math.max(1, p.line),
      endColumn: Math.max(2, (p.column || 1) + 12),
      message: p.message,
      severity:
        p.severity === 'warning'
          ? monacoRef.current.MarkerSeverity.Warning
          : p.severity === 'info'
          ? monacoRef.current.MarkerSeverity.Info
          : monacoRef.current.MarkerSeverity.Error,
    }));
    monacoRef.current.editor.setModelMarkers(model, 'compiler', markers);
  }, [runResult, activeFile]);

  const currentFileObj = useMemo(
    () => files.find((f) => f.path === activeFile) || files[0],
    [files, activeFile]
  );

  const secondaryFileObj = useMemo(
    () => files.find((f) => f.path === secondaryFile) || files[0],
    [files, secondaryFile]
  );

  const modifiedFiles = useMemo(
    () => files.filter((f) => savedMap[f.path] !== f.content),
    [files, savedMap]
  );

  const entryCandidates = useMemo(
    () => files.filter((f) => matchesEntryExt(f.path, language)),
    [files, language]
  );

  const tree = useMemo(() => buildTree(files, folders), [files, folders]);

  // Sync language & entryFile when opening a C, Java, or Python file so language never mismatches active source
  const openFile = useCallback(
    (path) => {
      setActiveFile(path);
      setOpenTabs((prev) => (prev.includes(path) ? prev : [...prev, path]));
      const detected = detectCompilerLangFromPath(path);
      if (detected) {
        setLanguage(detected);
        if (matchesEntryExt(path, detected)) {
          setEntryFile(path);
        }
      }
      setCrumbMenuFolder(null);
      trackerRef.current?.enqueue('FILE_OPENED', path, getMonacoLang(path));
    },
    []
  );

  const closeTab = (path, e) => {
    e.stopPropagation();
    setOpenTabs((prev) => {
      const next = prev.filter((p) => p !== path);
      if (activeFile === path && next.length > 0) {
        openFile(next[next.length - 1]);
      }
      return next;
    });
  };

  const handleLanguageChange = (newLang) => {
    setLanguage(newLang);
    let matching = files.find((f) => matchesEntryExt(f.path, newLang));
    if (!matching && newLang === 'python') {
      const pyStarter = STARTER_FILES.find((f) => f.path === 'python/main.py');
      if (pyStarter) {
        matching = pyStarter;
        setFiles((prev) => [...prev, pyStarter]);
        setSavedMap((prev) => ({ ...prev, [pyStarter.path]: pyStarter.content }));
        setFolders((prev) => (prev.includes('python') ? prev : [...prev, 'python']));
      }
    }
    if (matching) {
      setEntryFile(matching.path);
      setActiveFile(matching.path);
      setOpenTabs((prev) => (prev.includes(matching.path) ? prev : [...prev, matching.path]));
    }
    trackerRef.current?.enqueue('LANGUAGE_CHANGED', matching?.path || activeFile, newLang);
  };

  const handleCodeChange = (targetPath, value) => {
    const nextVal = value ?? '';
    const prevVal = filesRef.current.find((f) => f.path === targetPath)?.content ?? '';
    lastEditAtRef.current = Date.now();
    dirtySinceSnapRef.current = true;

    setFiles((prev) => prev.map((f) => (f.path === targetPath ? { ...f, content: nextVal } : f)));

    const diffLen = nextVal.length - prevVal.length;
    const evType =
      Math.abs(diffLen) > 40 ? 'CODE_REPLACED' : diffLen >= 0 ? 'CODE_INSERTED' : 'CODE_DELETED';
    trackerRef.current?.enqueue(evType, targetPath, language, {
      deltaChars: diffLen,
      line: cursorPos.line,
      column: cursorPos.column,
    });
  };

  const handleSaveCurrent = useCallback(() => {
    if (!currentFileObj) return;
    setSavedMap((prev) => ({ ...prev, [currentFileObj.path]: currentFileObj.content }));
    trackerRef.current?.snapshot({
      snapshotType: 'MANUAL_SAVE',
      activeFile: currentFileObj.path,
      files: filesRef.current,
    });
  }, [currentFileObj]);

  const handleSaveAll = useCallback(() => {
    setSavedMap(Object.fromEntries(filesRef.current.map((f) => [f.path, f.content])));
    trackerRef.current?.snapshot({
      snapshotType: 'MANUAL_SAVE',
      activeFile: activeFileRef.current,
      files: filesRef.current,
    });
  }, []);

  const updateActiveTerminal = useCallback(
    (patch) => {
      setTerminals((prev) =>
        prev.map((t) => (t.id === activeTermId ? { ...t, ...patch } : t))
      );
    },
    [activeTermId]
  );

  const handleRun = useCallback(async () => {
    if (isRunning) return;

    // Never silently run with mismatched compiler/entry file
    const validEntry = matchesEntryExt(entryFile, language)
      ? entryFile
      : entryCandidates[0]?.path;

    if (!validEntry) {
      const expectedExt = language === 'c' ? '.c' : language === 'java' ? '.java' : '.py';
      updateActiveTerminal({
        result: null,
        error: `No ${expectedExt} entry file found for ${language.toUpperCase()} launch configuration.`,
      });
      setBottomCollapsed(false);
      setBottomTab('terminal');
      return;
    }

    setIsRunning(true);
    updateActiveTerminal({ error: '' });
    setBottomCollapsed(false);
    setBottomTab('terminal');

    const controller = new AbortController();
    abortRef.current = controller;

    trackerRef.current?.enqueue('COMPILE_ATTEMPT', validEntry, language);
    trackerRef.current?.enqueue('EXECUTION_ATTEMPT', validEntry, language);

    try {
      const res = await compilerService.run({
        language,
        entryFile: validEntry,
        files: filesRef.current.map((f) => ({ path: f.path, content: f.content })),
        stdin,
        signal: controller.signal,
      });
      const nowStr = new Date().toLocaleTimeString();
      setLastRunAt(nowStr);
      updateActiveTerminal({ result: res, error: '' });
      setRunHistory((prev) => [
        {
          id: res.executionId,
          time: nowStr,
          language,
          entryFile: validEntry,
          status: res.status,
          executionTimeMs: res.executionTimeMs,
          exitCode: res.exitCode,
        },
        ...prev.slice(0, 9),
      ]);

      if (res.status === 'COMPILATION_ERROR') {
        trackerRef.current?.enqueue('COMPILE_FAILURE', validEntry, language, {
          errorCategory: 'COMPILATION_ERROR',
          problemCount: res.problems?.length || 0,
        });
        if (res.problems?.length > 0) {
          setBottomTab('problems');
        }
      } else {
        trackerRef.current?.enqueue('COMPILE_SUCCESS', validEntry, language, {
          executionTimeMs: res.executionTimeMs,
        });
        if (res.status === 'TIME_LIMIT_EXCEEDED') {
          trackerRef.current?.enqueue('TIMEOUT', validEntry, language, {
            errorCategory: 'TIMEOUT',
            executionTimeMs: res.executionTimeMs,
          });
        } else if (res.status !== 'SUCCESS') {
          trackerRef.current?.enqueue('RUNTIME_ERROR', validEntry, language, {
            errorCategory: res.errorCategory || res.status,
            exitCode: res.exitCode,
          });
        }
      }

      trackerRef.current?.snapshot({
        snapshotType: 'POST_COMPILE',
        activeFile: activeFileRef.current,
        files: filesRef.current,
      });
      trackerRef.current?.flush();
    } catch (err) {
      if (err.name === 'AbortError') {
        updateActiveTerminal({ error: 'Execution stopped by user.' });
      } else {
        updateActiveTerminal({ error: err.message || 'Failed to execute program.' });
      }
    } finally {
      setIsRunning(false);
      abortRef.current = null;
    }
  }, [isRunning, language, entryFile, entryCandidates, stdin, updateActiveTerminal]);

  const handleStop = () => {
    abortRef.current?.abort();
    setIsRunning(false);
  };

  const handleResetWorkspace = () => {
    if (!window.confirm('Reset workspace to starter C, Java & Python files? Unsaved changes will be lost.')) {
      return;
    }
    setFiles(STARTER_FILES);
    setSavedMap(Object.fromEntries(STARTER_FILES.map((f) => [f.path, f.content])));
    setFolders(['programs', 'java', 'python', 'tests']);
    setOpenTabs(['programs/main.c', 'java/Main.java', 'python/main.py']);
    setActiveFile('programs/main.c');
    setLanguage('c');
    setEntryFile('programs/main.c');
    setStdin('10\n');
    updateActiveTerminal({ result: null, error: '' });
  };

  const handleCreateFile = (baseFolder = '') => {
    const name = window.prompt(
      'New file path (e.g. programs/helper.c, java/Helper.java, or python/script.py):',
      baseFolder ? `${baseFolder}/` : ''
    );
    if (!name) return;
    const clean = name.trim().replace(/^\/+/, '').replace(/\\/g, '/');
    if (!clean || clean.includes('..') || files.some((f) => f.path === clean)) {
      window.alert('Invalid or duplicate file path.');
      return;
    }
    setFiles((prev) => [...prev, { path: clean, content: '' }]);
    openFile(clean);
    trackerRef.current?.enqueue('FILE_CREATED', clean, getMonacoLang(clean));
  };

  const handleCreateFolder = () => {
    const name = window.prompt('New folder name (e.g. src or exercises):');
    if (!name) return;
    const clean = name.trim().replace(/^\/+|\/+$/g, '').replace(/\\/g, '/');
    if (!clean || clean.includes('..')) return;
    setFolders((prev) => (prev.includes(clean) ? prev : [...prev, clean]));
    setExpandedFolders((prev) => ({ ...prev, [clean]: true }));
  };

  const handleDuplicateFile = (srcPath) => {
    const src = files.find((f) => f.path === srcPath);
    if (!src) return;
    const dot = srcPath.lastIndexOf('.');
    const defaultCopy = dot > 0 ? `${srcPath.slice(0, dot)}_copy${srcPath.slice(dot)}` : `${srcPath}_copy`;
    const nextPath = window.prompt('Duplicate file as:', defaultCopy);
    if (!nextPath) return;
    const clean = nextPath.trim().replace(/^\/+/, '').replace(/\\/g, '/');
    if (!clean || clean.includes('..') || files.some((f) => f.path === clean)) {
      window.alert('Invalid or duplicate file path.');
      return;
    }
    setFiles((prev) => [...prev, { path: clean, content: src.content }]);
    openFile(clean);
    trackerRef.current?.enqueue('FILE_CREATED', clean, getMonacoLang(clean), { duplicatedFrom: srcPath });
  };

  const handleRenameFile = (oldPath) => {
    const nextPath = window.prompt('Rename file to:', oldPath);
    if (!nextPath || nextPath.trim() === oldPath) return;
    const clean = nextPath.trim().replace(/^\/+/, '').replace(/\\/g, '/');
    if (!clean || clean.includes('..') || files.some((f) => f.path === clean)) {
      window.alert('Invalid or duplicate file path.');
      return;
    }
    setFiles((prev) => prev.map((f) => (f.path === oldPath ? { ...f, path: clean } : f)));
    setSavedMap((prev) => {
      const copy = { ...prev };
      if (oldPath in copy) {
        copy[clean] = copy[oldPath];
        delete copy[oldPath];
      }
      return copy;
    });
    setOpenTabs((prev) => prev.map((p) => (p === oldPath ? clean : p)));
    if (activeFile === oldPath) setActiveFile(clean);
    if (entryFile === oldPath) setEntryFile(clean);
    trackerRef.current?.enqueue('FILE_RENAMED', clean, getMonacoLang(clean), { oldPath });
  };

  const handleDeleteFile = (targetPath) => {
    if (files.length <= 1) {
      window.alert('Workspace must keep at least one file.');
      return;
    }
    if (!window.confirm(`Delete ${targetPath}?`)) return;
    const remaining = files.filter((f) => f.path !== targetPath);
    setFiles(remaining);
    setOpenTabs((prev) => prev.filter((p) => p !== targetPath));
    if (activeFile === targetPath) openFile(remaining[0].path);
    if (entryFile === targetPath) setEntryFile(remaining[0].path);
    trackerRef.current?.enqueue('FILE_DELETED', targetPath, getMonacoLang(targetPath));
  };

  const handleDropFileToFolder = (targetFolder) => {
    if (!draggedFile) return;
    const baseName = draggedFile.split('/').pop();
    const destPath = targetFolder ? `${targetFolder}/${baseName}` : baseName;
    setDragOverFolder(null);
    setDraggedFile(null);
    if (destPath === draggedFile || files.some((f) => f.path === destPath)) return;

    setFiles((prev) => prev.map((f) => (f.path === draggedFile ? { ...f, path: destPath } : f)));
    setSavedMap((prev) => {
      const copy = { ...prev };
      if (draggedFile in copy) {
        copy[destPath] = copy[draggedFile];
        delete copy[draggedFile];
      }
      return copy;
    });
    setOpenTabs((prev) => prev.map((p) => (p === draggedFile ? destPath : p)));
    if (activeFile === draggedFile) setActiveFile(destPath);
    if (entryFile === draggedFile) setEntryFile(destPath);
    trackerRef.current?.enqueue('FILE_RENAMED', destPath, getMonacoLang(destPath), { oldPath: draggedFile });
  };

  const jumpToProblem = (prob) => {
    const target = files.find((f) => f.path === prob.file || f.path.endsWith(prob.file));
    if (target) {
      openFile(target.path);
    }
    setTimeout(() => {
      if (editorRef.current) {
        editorRef.current.revealLineInCenter(prob.line);
        editorRef.current.setPosition({ lineNumber: prob.line, column: prob.column || 1 });
        editorRef.current.focus();
      }
    }, 60);
  };

  const triggerMonacoFind = () => {
    editorRef.current?.getAction('actions.find')?.run();
  };

  const addTerminalTab = () => {
    const nextId = Math.max(...terminals.map((t) => t.id)) + 1;
    setTerminals((prev) => [...prev, { id: nextId, name: `Terminal ${nextId}`, result: null, error: '' }]);
    setActiveTermId(nextId);
  };

  // Global keyboard shortcuts & viewport resize clamping
  useEffect(() => {
    const onKeyDown = (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
        e.preventDefault();
        handleRun();
      } else if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === 's') {
        e.preventDefault();
        handleSaveAll();
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
        e.preventDefault();
        handleSaveCurrent();
      } else if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key.toLowerCase() === 'b') {
        e.preventDefault();
        setSidebarCollapsed((prev) => !prev);
      } else if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key.toLowerCase() === 'j') {
        e.preventDefault();
        setBottomCollapsed((prev) => !prev);
      } else if (e.key === 'Escape' && isFullscreen) {
        setIsFullscreen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [handleRun, handleSaveAll, handleSaveCurrent, isFullscreen]);

  useEffect(() => {
    const clampToViewport = () => {
      setNarrowScreen(window.innerWidth <= 720);
      if (workbenchRef.current) {
        const maxBottom = Math.max(130, workbenchRef.current.clientHeight - 210);
        setBottomHeight((prev) => Math.min(maxBottom, Math.max(130, prev)));
      }
      if (window.innerWidth <= 900) {
        setSidebarCollapsed(true);
      }
    };
    window.addEventListener('resize', clampToViewport);
    return () => window.removeEventListener('resize', clampToViewport);
  }, []);

  // Dismiss context menu & breadcrumb dropdown on click outside
  useEffect(() => {
    if (!contextMenu && !crumbMenuFolder) return;
    const close = () => {
      setContextMenu(null);
      setCrumbMenuFolder(null);
    };
    window.addEventListener('click', close);
    return () => window.removeEventListener('click', close);
  }, [contextMenu, crumbMenuFolder]);

  const searchResults = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return [];
    const matches = [];
    files.forEach((f) => {
      const lines = (f.content || '').split('\n');
      lines.forEach((text, idx) => {
        if (text.toLowerCase().includes(q)) {
          matches.push({ path: f.path, line: idx + 1, text: text.trim() });
        }
      });
    });
    return matches.slice(0, 60);
  }, [files, searchQuery]);

  const startSidebarResize = (e) => {
    e.preventDefault();
    const startX = e.clientX;
    const startW = sidebarWidth;
    const maxW = Math.min(420, Math.round(window.innerWidth * 0.4));
    const onMove = (ev) => setSidebarWidth(Math.min(maxW, Math.max(170, startW + (ev.clientX - startX))));
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const startBottomResize = (e) => {
    e.preventDefault();
    const startY = e.clientY;
    const startH = bottomHeight;
    const workbenchH = workbenchRef.current?.clientHeight || window.innerHeight - 106;
    const maxH = Math.max(140, workbenchH - 210);
    const onMove = (ev) => {
      setBottomCollapsed(false);
      setBottomHeight(Math.min(maxH, Math.max(120, startH - (ev.clientY - startY))));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const handleActivityClick = (tabId) => {
    if (activityTab === tabId && !sidebarCollapsed) {
      setSidebarCollapsed(true);
    } else {
      setActivityTab(tabId);
      setSidebarCollapsed(false);
    }
  };

  const statusPillClass = !runResult
    ? 'idle'
    : runResult.status === 'SUCCESS'
    ? 'ok'
    : runResult.status === 'TIME_LIMIT_EXCEEDED' || runResult.status === 'OUTPUT_LIMIT_EXCEEDED'
    ? 'warn'
    : 'err';

  const statusLabel = !runResult
    ? 'Ready'
    : runResult.status === 'SUCCESS'
    ? 'Execution Successful'
    : runResult.status === 'COMPILATION_ERROR'
    ? 'Compilation Error'
    : runResult.status === 'TIME_LIMIT_EXCEEDED'
    ? 'Time Limit Exceeded'
    : runResult.status === 'OUTPUT_LIMIT_EXCEEDED'
    ? 'Output Truncated'
    : 'Runtime Error';

  const activeParts = activeFile.split('/');
  const formattedTime =
    runResult?.executionTimeMs != null ? `${(runResult.executionTimeMs / 1000).toFixed(3)}s` : '—';
  const formattedMemory =
    runResult?.memoryKb != null ? `${(runResult.memoryKb / 1024).toFixed(2)} MB` : 'N/A';

  return (
    <div className="portal-layout ide-portal-shell">
      {!isFullscreen && <Navbar />}

      <div className={`ide-page-wrap ${isFullscreen ? 'ide-fullscreen' : ''}`}>
        {/* Compact Single-Row IDE Command Toolbar */}
        <header className="ide-toolbar" aria-label="Online Compiler Toolbar">
          <div className="ide-toolbar-left">
            <button
              type="button"
              className={`ide-btn ${!sidebarCollapsed ? 'active' : ''}`}
              onClick={() => setSidebarCollapsed((c) => !c)}
              title="Toggle Explorer Sidebar (Ctrl+B)"
              aria-label="Toggle Explorer Sidebar"
            >
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <rect x="3" y="3" width="18" height="18" rx="2" />
                <line x1="9" y1="3" x2="9" y2="21" />
              </svg>
            </button>

            <div className="ide-toolbar-brand" title={`Workspace: ${projectName} • Entry: ${entryFile}`}>
              <span className="ide-toolbar-badge">&lt;/&gt;</span>
              <span>Online Compiler</span>
            </div>

            <span className={`ide-autosave-pill ${modifiedFiles.length === 0 ? 'saved' : 'dirty'}`}>
              {modifiedFiles.length === 0 ? 'Saved' : `${modifiedFiles.length} unsaved`}
            </span>
          </div>

          <div className="ide-toolbar-actions">
            <select
              className="ide-lang-select"
              aria-label="Programming Language"
              value={language}
              onChange={(e) => handleLanguageChange(e.target.value)}
            >
              <option value="c">C (GCC 13.3.0)</option>
              <option value="java">Java (OpenJDK 21)</option>
              <option value="python">Python 3</option>
            </select>

            <select
              className="ide-lang-select"
              aria-label="Entry File"
              value={entryFile}
              onChange={(e) => setEntryFile(e.target.value)}
              title="Entry file for compilation & execution"
            >
              {entryCandidates.map((f) => (
                <option key={f.path} value={f.path}>
                  Entry: {f.path}
                </option>
              ))}
            </select>

            <span className="ide-toolbar-divider" aria-hidden="true" />

            <button type="button" className="ide-btn" onClick={handleSaveCurrent} title="Save current file (Ctrl+S)">
              <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z" />
                <polyline points="17 21 17 13 7 13 7 21" />
                <polyline points="7 3 7 8 15 8" />
              </svg>
              <span>Save</span>
            </button>
            <button type="button" className="ide-btn" onClick={handleSaveAll} title="Save all files (Ctrl+Shift+S)">
              <span>Save All</span>
            </button>
            <button type="button" className="ide-btn" onClick={handleResetWorkspace} title="Reset starter workspace">
              <span>Reset</span>
            </button>

            <span className="ide-toolbar-divider" aria-hidden="true" />

            {isRunning ? (
              <button type="button" className="ide-btn ide-btn-stop" onClick={handleStop}>
                <svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <rect x="6" y="6" width="12" height="12" rx="1" />
                </svg>
                <span>Stop</span>
              </button>
            ) : (
              <button type="button" className="ide-btn ide-btn-run" onClick={handleRun} title="Compile & Run (Ctrl+Enter)">
                <svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <polygon points="5 3 19 12 5 21 5 3" />
                </svg>
                <span>Run</span>
                <span className="ide-kbd">Ctrl+↵</span>
              </button>
            )}

            <span className="ide-toolbar-divider" aria-hidden="true" />

            <button
              type="button"
              className={`ide-btn ${splitEditor ? 'active' : ''}`}
              onClick={() => setSplitEditor((v) => !v)}
              title="Toggle Split Editor"
            >
              <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <rect x="3" y="3" width="18" height="18" rx="2" />
                <line x1="12" y1="3" x2="12" y2="21" />
              </svg>
              <span>Split</span>
            </button>
            <button
              type="button"
              className="ide-btn"
              onClick={triggerMonacoFind}
              title="Find & Replace (Ctrl+F / Ctrl+H)"
            >
              <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <circle cx="11" cy="11" r="8" />
                <line x1="21" y1="21" x2="16.65" y2="16.65" />
              </svg>
              <span>Find</span>
            </button>
            <button
              type="button"
              className={`ide-btn ${isFullscreen ? 'active' : ''}`}
              onClick={() => setIsFullscreen((v) => !v)}
              title="Toggle Fullscreen (Esc to exit)"
            >
              <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                {isFullscreen ? (
                  <>
                    <polyline points="4 14 10 14 10 20" />
                    <polyline points="20 10 14 10 14 4" />
                    <line x1="14" y1="10" x2="21" y2="3" />
                    <line x1="3" y1="21" x2="10" y2="14" />
                  </>
                ) : (
                  <>
                    <polyline points="15 3 21 3 21 9" />
                    <polyline points="9 21 3 21 3 15" />
                    <line x1="21" y1="3" x2="14" y2="10" />
                    <line x1="3" y1="21" x2="10" y2="14" />
                  </>
                )}
              </svg>
              <span>{isFullscreen ? 'Exit Full' : 'Fullscreen'}</span>
            </button>
          </div>
        </header>

        {/* Full-Viewport IDE Workbench */}
        <div className="ide-workbench" ref={workbenchRef}>
          <div className="ide-main-row">
            {/* Left Activity Bar */}
            <nav className="ide-activity-bar" aria-label="IDE Activity Bar">
              <div className="ide-activity-group">
                <button
                  type="button"
                  className={`ide-act-btn ${!sidebarCollapsed && activityTab === 'explorer' ? 'active' : ''}`}
                  onClick={() => handleActivityClick('explorer')}
                  title="Explorer (Ctrl+B)"
                  aria-label="Explorer"
                >
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M13 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9z" />
                    <polyline points="13 2 13 9 20 9" />
                  </svg>
                </button>
                <button
                  type="button"
                  className={`ide-act-btn ${!sidebarCollapsed && activityTab === 'search' ? 'active' : ''}`}
                  onClick={() => handleActivityClick('search')}
                  title="Search across workspace"
                  aria-label="Search"
                >
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <circle cx="11" cy="11" r="8" />
                    <line x1="21" y1="21" x2="16.65" y2="16.65" />
                  </svg>
                </button>
                <button
                  type="button"
                  className={`ide-act-btn ${!sidebarCollapsed && activityTab === 'scm' ? 'active' : ''}`}
                  onClick={() => handleActivityClick('scm')}
                  title={`Modified Files (${modifiedFiles.length})`}
                  aria-label="Source Control"
                >
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <line x1="6" y1="3" x2="6" y2="15" />
                    <circle cx="18" cy="6" r="3" />
                    <circle cx="6" cy="18" r="3" />
                    <path d="M18 9a9 9 0 0 1-9 9" />
                  </svg>
                  {modifiedFiles.length > 0 && (
                    <span className="ide-act-badge">{modifiedFiles.length}</span>
                  )}
                </button>
                <button
                  type="button"
                  className={`ide-act-btn ${!sidebarCollapsed && activityTab === 'run' ? 'active' : ''}`}
                  onClick={() => handleActivityClick('run')}
                  title="Run & Launch Config"
                  aria-label="Run & Launch Config"
                >
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <polygon points="5 3 19 12 5 21 5 3" />
                  </svg>
                </button>
                <button
                  type="button"
                  className={`ide-act-btn ${!sidebarCollapsed && activityTab === 'settings' ? 'active' : ''}`}
                  onClick={() => handleActivityClick('settings')}
                  title="Editor Settings"
                  aria-label="Editor Settings"
                >
                  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <circle cx="12" cy="12" r="3" />
                    <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
                  </svg>
                </button>
              </div>

              <div className="ide-activity-group">
                <button
                  type="button"
                  className={`ide-act-btn ${!bottomCollapsed ? 'active' : ''}`}
                  onClick={() => setBottomCollapsed((c) => !c)}
                  title="Toggle Bottom Panel (Ctrl+J)"
                  aria-label="Toggle Bottom Panel"
                >
                  <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <rect x="3" y="3" width="18" height="18" rx="2" />
                    <line x1="3" y1="15" x2="21" y2="15" />
                  </svg>
                </button>
              </div>
            </nav>

            {/* Collapsible Left Sidebar Pane */}
            {!sidebarCollapsed && (
              <>
                <aside className="ide-sidebar-pane" style={{ width: sidebarWidth }} aria-label="Workspace Sidebar">
                  {activityTab === 'explorer' && (
                    <>
                      <div className="ide-pane-header">
                        <span>Explorer</span>
                        <div className="ide-pane-actions">
                          <button type="button" className="ide-icon-sm" onClick={() => handleCreateFile('')} title="New File" aria-label="New File">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                              <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" />
                              <polyline points="14 2 14 8 20 8" />
                              <line x1="12" y1="18" x2="12" y2="12" />
                              <line x1="9" y1="15" x2="15" y2="15" />
                            </svg>
                          </button>
                          <button type="button" className="ide-icon-sm" onClick={handleCreateFolder} title="New Folder" aria-label="New Folder">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                              <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z" />
                              <line x1="12" y1="11" x2="12" y2="17" />
                              <line x1="9" y1="14" x2="15" y2="14" />
                            </svg>
                          </button>
                          <button type="button" className="ide-icon-sm" onClick={() => setSidebarCollapsed(true)} title="Collapse Sidebar (Ctrl+B)" aria-label="Collapse Sidebar">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                              <polyline points="15 18 9 12 15 6" />
                            </svg>
                          </button>
                        </div>
                      </div>
                      <div className="ide-tree">
                        <div
                          className={`ide-tree-row folder-row ${dragOverFolder === '' ? 'drag-over' : ''}`}
                          style={{ fontSize: '0.73rem', color: '#475569' }}
                          onDragOver={(e) => {
                            e.preventDefault();
                            setDragOverFolder('');
                          }}
                          onDragLeave={() => setDragOverFolder(null)}
                          onDrop={(e) => {
                            e.preventDefault();
                            handleDropFileToFolder('');
                          }}
                          onClick={() => {
                            const next = window.prompt('Rename project:', projectName);
                            if (next && next.trim()) setProjectName(next.trim());
                          }}
                          title="Click to rename project or drop file here for root"
                        >
                          <span className="ide-tree-name">▾ {projectName.toUpperCase()}</span>
                        </div>

                        {tree.folders.map((folder) => {
                          const isExp = expandedFolders[folder] !== false;
                          const folderFiles = tree.files.filter(
                            (f) => f.path.startsWith(`${folder}/`) && !f.path.slice(folder.length + 1).includes('/')
                          );
                          return (
                            <div key={folder}>
                              <div
                                className={`ide-tree-row folder-row ${dragOverFolder === folder ? 'drag-over' : ''}`}
                                style={{ paddingLeft: 12 }}
                                onDragOver={(e) => {
                                  e.preventDefault();
                                  setDragOverFolder(folder);
                                }}
                                onDragLeave={() => setDragOverFolder(null)}
                                onDrop={(e) => {
                                  e.preventDefault();
                                  handleDropFileToFolder(folder);
                                }}
                                onClick={() => setExpandedFolders((prev) => ({ ...prev, [folder]: !isExp }))}
                              >
                                <span aria-hidden="true" style={{ fontSize: '0.72rem', width: 10 }}>
                                  {isExp ? '▾' : '▸'}
                                </span>
                                <svg width="14" height="14" viewBox="0 0 24 24" fill="#F59E0B" stroke="#D97706" strokeWidth="1.4" aria-hidden="true">
                                  <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z" />
                                </svg>
                                <span className="ide-tree-name">{folder}</span>
                                <span className="ide-tree-row-actions">
                                  <button
                                    type="button"
                                    className="ide-tree-mini-btn"
                                    title={`New file in ${folder}`}
                                    aria-label={`New file in ${folder}`}
                                    onClick={(e) => {
                                      e.stopPropagation();
                                      handleCreateFile(folder);
                                    }}
                                  >
                                    +
                                  </button>
                                </span>
                              </div>
                              {isExp &&
                                folderFiles.map((f) => {
                                  const ext = getExt(f.path);
                                  const isDirty = savedMap[f.path] !== f.content;
                                  return (
                                    <div
                                      key={f.path}
                                      draggable
                                      onDragStart={() => setDraggedFile(f.path)}
                                      className={`ide-tree-row ${activeFile === f.path ? 'active' : ''}`}
                                      style={{ paddingLeft: 26 }}
                                      onClick={() => openFile(f.path)}
                                      onContextMenu={(e) => {
                                        e.preventDefault();
                                        setContextMenu({ x: e.clientX, y: e.clientY, path: f.path });
                                      }}
                                    >
                                      <span className={`ide-file-badge ${ext}`}>{ext.toUpperCase()}</span>
                                      <span className="ide-tree-name">{f.path.slice(folder.length + 1)}</span>
                                      {isDirty && <span className="ide-dirty-dot" title="Unsaved changes" />}
                                      <span className="ide-tree-row-actions">
                                        <button
                                          type="button"
                                          className="ide-tree-mini-btn"
                                          title={`Rename ${f.path}`}
                                          aria-label={`Rename ${f.path}`}
                                          onClick={(e) => {
                                            e.stopPropagation();
                                            handleRenameFile(f.path);
                                          }}
                                        >
                                          ✎
                                        </button>
                                        <button
                                          type="button"
                                          className="ide-tree-mini-btn danger"
                                          title={`Delete ${f.path}`}
                                          aria-label={`Delete ${f.path}`}
                                          onClick={(e) => {
                                            e.stopPropagation();
                                            handleDeleteFile(f.path);
                                          }}
                                        >
                                          ×
                                        </button>
                                      </span>
                                    </div>
                                  );
                                })}
                            </div>
                          );
                        })}

                        {tree.files
                          .filter((f) => !f.path.includes('/'))
                          .map((f) => {
                            const ext = getExt(f.path);
                            const isDirty = savedMap[f.path] !== f.content;
                            return (
                              <div
                                key={f.path}
                                draggable
                                onDragStart={() => setDraggedFile(f.path)}
                                className={`ide-tree-row ${activeFile === f.path ? 'active' : ''}`}
                                style={{ paddingLeft: 12 }}
                                onClick={() => openFile(f.path)}
                                onContextMenu={(e) => {
                                  e.preventDefault();
                                  setContextMenu({ x: e.clientX, y: e.clientY, path: f.path });
                                }}
                              >
                                <span className={`ide-file-badge ${ext}`}>{ext.toUpperCase()}</span>
                                <span className="ide-tree-name">{f.path}</span>
                                {isDirty && <span className="ide-dirty-dot" title="Unsaved changes" />}
                                <span className="ide-tree-row-actions">
                                  <button
                                    type="button"
                                    className="ide-tree-mini-btn"
                                    title={`Rename ${f.path}`}
                                    aria-label={`Rename ${f.path}`}
                                    onClick={(e) => {
                                      e.stopPropagation();
                                      handleRenameFile(f.path);
                                    }}
                                  >
                                    ✎
                                  </button>
                                  <button
                                    type="button"
                                    className="ide-tree-mini-btn danger"
                                    title={`Delete ${f.path}`}
                                    aria-label={`Delete ${f.path}`}
                                    onClick={(e) => {
                                      e.stopPropagation();
                                      handleDeleteFile(f.path);
                                    }}
                                  >
                                    ×
                                  </button>
                                </span>
                              </div>
                            );
                          })}
                      </div>
                    </>
                  )}

                  {activityTab === 'search' && (
                    <>
                      <div className="ide-pane-header">
                        <span>Search</span>
                      </div>
                      <div style={{ padding: 10, display: 'flex', flexDirection: 'column', gap: 8, overflowY: 'auto', flex: 1, minHeight: 0 }}>
                        <input
                          type="search"
                          value={searchQuery}
                          onChange={(e) => setSearchQuery(e.target.value)}
                          placeholder="Search across workspace..."
                          style={{
                            padding: '6px 8px',
                            borderRadius: 5,
                            border: '1px solid #CBD5E1',
                            fontSize: '0.8rem',
                          }}
                        />
                        {searchResults.map((m, idx) => (
                          <button
                            key={`${m.path}-${m.line}-${idx}`}
                            type="button"
                            className="ide-problem-item"
                            onClick={() => jumpToProblem({ file: m.path, line: m.line, column: 1 })}
                          >
                            <div style={{ overflow: 'hidden' }}>
                              <div className="ide-search-location" style={{ fontWeight: 600, fontSize: '0.75rem' }}>
                                {m.path}:{m.line}
                              </div>
                              <div style={{ color: '#475569', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                                {m.text}
                              </div>
                            </div>
                          </button>
                        ))}
                        {searchQuery && searchResults.length === 0 && (
                          <span style={{ fontSize: '0.78rem', color: '#64748B' }}>No matches found.</span>
                        )}
                      </div>
                    </>
                  )}

                  {activityTab === 'scm' && (
                    <>
                      <div className="ide-pane-header">
                        <span>Modified ({modifiedFiles.length})</span>
                        {modifiedFiles.length > 0 && (
                          <button type="button" className="ide-icon-sm" onClick={handleSaveAll} title="Save All">
                            ✓
                          </button>
                        )}
                      </div>
                      <div className="ide-tree" style={{ padding: 8 }}>
                        {modifiedFiles.length === 0 ? (
                          <p style={{ fontSize: '0.78rem', color: '#64748B', margin: 4 }}>All files saved.</p>
                        ) : (
                          modifiedFiles.map((f) => (
                            <div key={f.path} className="ide-tree-row" onClick={() => openFile(f.path)}>
                              <span style={{ color: '#D97706', fontWeight: 700 }}>M</span>
                              <span className="ide-tree-name">{f.path}</span>
                            </div>
                          ))
                        )}
                      </div>
                    </>
                  )}

                  {activityTab === 'run' && (
                    <>
                      <div className="ide-pane-header">
                        <span>Launch Config</span>
                      </div>
                      <div style={{ padding: 12, display: 'flex', flexDirection: 'column', gap: 10, fontSize: '0.8rem', overflowY: 'auto' }}>
                        <label style={{ fontWeight: 600, color: '#334155' }}>
                          Compiler
                          <select
                            value={language}
                            onChange={(e) => handleLanguageChange(e.target.value)}
                            style={{ width: '100%', marginTop: 4, padding: '6px 8px', borderRadius: 5, border: '1px solid #CBD5E1' }}
                          >
                            <option value="c">C (GCC 13.3.0)</option>
                            <option value="java">Java (OpenJDK 21)</option>
                          </select>
                        </label>
                        <label style={{ fontWeight: 600, color: '#334155' }}>
                          Entry File
                          <select
                            value={entryFile}
                            onChange={(e) => setEntryFile(e.target.value)}
                            style={{ width: '100%', marginTop: 4, padding: '6px 8px', borderRadius: 5, border: '1px solid #CBD5E1' }}
                          >
                            {entryCandidates.map((f) => (
                              <option key={f.path} value={f.path}>
                                {f.path}
                              </option>
                            ))}
                          </select>
                        </label>
                        <button type="button" className="ide-btn ide-btn-run" onClick={handleRun} disabled={isRunning}>
                          {isRunning ? 'Running...' : 'Compile & Run'}
                        </button>
                      </div>
                    </>
                  )}

                  {activityTab === 'settings' && (
                    <>
                      <div className="ide-pane-header">
                        <span>Settings</span>
                      </div>
                      <div style={{ padding: 12, display: 'flex', flexDirection: 'column', gap: 10, fontSize: '0.8rem', overflowY: 'auto' }}>
                        <label>
                          Font Size: {editorSettings.fontSize}px
                          <input
                            type="range"
                            min="13"
                            max="18"
                            step="0.5"
                            value={editorSettings.fontSize}
                            onChange={(e) =>
                              setEditorPreferences((s) => ({ ...s, fontSize: Number(e.target.value) }))
                            }
                            style={{ width: '100%' }}
                          />
                        </label>
                        <label style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                          <input
                            type="checkbox"
                            checked={editorSettings.minimap}
                            onChange={(e) => setEditorPreferences((s) => ({ ...s, minimap: e.target.checked }))}
                          />
                          Show Minimap
                        </label>
                        <label style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                          <input
                            type="checkbox"
                            checked={editorSettings.wordWrap === 'on'}
                            onChange={(e) =>
                              setEditorPreferences((s) => ({ ...s, wordWrap: e.target.checked ? 'on' : 'off' }))
                            }
                          />
                          Word Wrap
                        </label>
                      </div>
                    </>
                  )}
                </aside>

                <div className="ide-resizer-v" onMouseDown={startSidebarResize} title="Drag to resize sidebar" />
              </>
            )}

            {/* Center Column: Tabs + Breadcrumb + Monaco Editor + Resizer + Bottom Panel */}
            <div className="ide-center-col">
              {/* Editor Tabs */}
              <div className="ide-tabs-row">
                <div className="ide-tabs-bar" role="tablist">
                  {openTabs.map((path) => {
                    const f = files.find((item) => item.path === path);
                    if (!f) return null;
                    const ext = getExt(path);
                    const isDirty = savedMap[path] !== f.content;
                    return (
                      <div
                        key={path}
                        role="tab"
                        aria-selected={activeFile === path}
                        className={`ide-tab ${activeFile === path ? 'active' : ''}`}
                        onClick={() => openFile(path)}
                      >
                        <span className={`ide-file-badge ${ext}`}>{ext.toUpperCase()}</span>
                        <span>{path.split('/').pop()}</span>
                        {isDirty && <span className="ide-dirty-dot" />}
                        <button
                          type="button"
                          className="ide-tab-close"
                          onClick={(e) => closeTab(path, e)}
                          aria-label={`Close ${path}`}
                        >
                          ×
                        </button>
                      </div>
                    );
                  })}
                </div>
              </div>

              {/* Clickable Breadcrumbs */}
              <div className="ide-breadcrumbs">
                <div className="ide-crumb-list">
                  <button
                    type="button"
                    className="ide-crumb-btn"
                    onClick={(e) => {
                      e.stopPropagation();
                      setCrumbMenuFolder((prev) => (prev === '__root__' ? null : '__root__'));
                    }}
                  >
                    {projectName}
                  </button>
                  {activeParts.map((part, idx) => {
                    const isLast = idx === activeParts.length - 1;
                    const folderKey = activeParts.slice(0, idx + 1).join('/');
                    return (
                      <React.Fragment key={folderKey}>
                        <span>›</span>
                        <button
                          type="button"
                          className="ide-crumb-btn"
                          style={isLast ? { fontWeight: 600, color: '#0F172A' } : undefined}
                          onClick={(e) => {
                            e.stopPropagation();
                            const targetFolder = isLast ? activeParts.slice(0, -1).join('/') : folderKey;
                            setCrumbMenuFolder((prev) => (prev === targetFolder ? null : targetFolder));
                          }}
                        >
                          {part}
                        </button>
                      </React.Fragment>
                    );
                  })}
                </div>

                <span className="ide-crumb-right">
                  {getMonacoLang(activeFile).toUpperCase()}
                </span>

                {crumbMenuFolder !== null && (
                  <div className="ide-crumb-dropdown" onClick={(e) => e.stopPropagation()}>
                    {files
                      .filter((f) =>
                        crumbMenuFolder === '__root__' || crumbMenuFolder === ''
                          ? !f.path.includes('/')
                          : f.path.startsWith(`${crumbMenuFolder}/`)
                      )
                      .map((f) => (
                        <button key={f.path} type="button" onClick={() => openFile(f.path)}>
                          {f.path}
                        </button>
                      ))}
                  </div>
                )}
              </div>

              {/* Primary + Optional Split Monaco Editor */}
              <div className="ide-editors-split">
                <div className="ide-editor-host">
                  <div className="ide-editor-mount">
                    <Editor
                      height="100%"
                      theme="vs"
                      path={activeFile}
                      language={getMonacoLang(activeFile)}
                      value={currentFileObj?.content ?? ''}
                      onChange={(val) => handleCodeChange(activeFile, val)}
                      onMount={(editor, monaco) => {
                        editorRef.current = editor;
                        monacoRef.current = monaco;
                        editor.onDidChangeCursorPosition((ev) => {
                          setCursorPos({ line: ev.position.lineNumber, column: ev.position.column });
                        });
                        editor.onDidPaste(() => {
                          trackerRef.current?.enqueue('PASTE_METADATA', activeFileRef.current, language);
                        });
                      }}
                      options={{
                        fontFamily: editorSettings.fontFamily,
                        fontSize: editorSettings.fontSize,
                        lineHeight: 22,
                        tabSize: editorSettings.tabSize,
                        insertSpaces: true,
                        minimap: {
                          enabled: editorSettings.minimap,
                          scale: 1,
                          maxColumn: 80,
                          renderCharacters: false,
                        },
                        renderLineHighlight: 'all',
                        wordWrap: editorSettings.wordWrap,
                        lineNumbersMinChars: compactEditor ? 2 : 5,
                        glyphMargin: !compactEditor,
                        automaticLayout: true,
                        scrollBeyondLastLine: false,
                        lineNumbers: 'on',
                        folding: true,
                        matchBrackets: 'always',
                        autoIndent: 'full',
                        smoothScrolling: true,
                      }}
                    />
                  </div>
                </div>

                {splitEditor && (
                  <div className="ide-editor-host split-secondary">
                    <div className="ide-split-bar">
                      <select
                        value={secondaryFile}
                        onChange={(e) => setSecondaryFile(e.target.value)}
                        style={{ border: '1px solid #CBD5E1', borderRadius: 4, padding: '1px 6px', fontSize: '0.74rem' }}
                      >
                        {files.map((f) => (
                          <option key={f.path} value={f.path}>
                            {f.path}
                          </option>
                        ))}
                      </select>
                      <button
                        type="button"
                        className="ide-icon-sm"
                        onClick={() => setSplitEditor(false)}
                        title="Close Split Editor"
                      >
                        ×
                      </button>
                    </div>
                    <div className="ide-editor-mount">
                      <Editor
                        height="100%"
                        theme="vs"
                        path={`split://${secondaryFile}`}
                        language={getMonacoLang(secondaryFile)}
                        value={secondaryFileObj?.content ?? ''}
                        onChange={(val) => handleCodeChange(secondaryFile, val)}
                        options={{
                          fontFamily: editorSettings.fontFamily,
                          fontSize: editorSettings.fontSize,
                          lineHeight: 22,
                          tabSize: editorSettings.tabSize,
                          minimap: { enabled: false },
                          wordWrap: compactEditor ? editorSettings.wordWrap : 'off',
                          lineNumbersMinChars: compactEditor ? 2 : 5,
                          glyphMargin: !compactEditor,
                          renderLineHighlight: 'all',
                          automaticLayout: true,
                          scrollBeyondLastLine: false,
                        }}
                      />
                    </div>
                  </div>
                )}
              </div>

              <div className="ide-resizer-h" onMouseDown={startBottomResize} title="Drag to resize bottom panel" />

              {/* Resizable Bottom Panel with Integrated Compact Execution Telemetry */}
              <section
                className="ide-bottom-panel"
                style={{ height: bottomCollapsed ? 32 : bottomHeight }}
                aria-label="Compiler Output Panel"
              >
                <div className="ide-panel-tabs">
                  {compactEditor && (
                    <select
                      className="ide-panel-select"
                      aria-label="Output panel"
                      value={bottomTab}
                      onChange={(event) => {
                        setBottomTab(event.target.value);
                        setBottomCollapsed(false);
                      }}
                    >
                      <option value="terminal">Terminal</option>
                      <option value="problems">Problems ({runResult?.problems?.length || 0})</option>
                      <option value="output">Output</option>
                      <option value="status">Run status</option>
                    </select>
                  )}
                  <div className="ide-panel-tab-list">
                    <button
                      type="button"
                      className={`ide-panel-tab ${bottomTab === 'terminal' ? 'active' : ''}`}
                      onClick={() => {
                        setBottomTab('terminal');
                        setBottomCollapsed(false);
                      }}
                    >
                      TERMINAL
                    </button>
                    <button
                      type="button"
                      className={`ide-panel-tab ${bottomTab === 'problems' ? 'active' : ''}`}
                      onClick={() => {
                        setBottomTab('problems');
                        setBottomCollapsed(false);
                      }}
                    >
                      PROBLEMS
                      <span className={`ide-badge-count ${runResult?.problems?.length ? 'err' : ''}`}>
                        {runResult?.problems?.length || 0}
                      </span>
                    </button>
                    <button
                      type="button"
                      className={`ide-panel-tab ${bottomTab === 'output' ? 'active' : ''}`}
                      onClick={() => {
                        setBottomTab('output');
                        setBottomCollapsed(false);
                      }}
                    >
                      OUTPUT
                    </button>
                    <button
                      type="button"
                      className={`ide-panel-tab ${bottomTab === 'status' ? 'active' : ''}`}
                      onClick={() => {
                        setBottomTab('status');
                        setBottomCollapsed(false);
                      }}
                    >
                      RUN STATUS
                    </button>
                  </div>

                  <div className="ide-panel-right-tools">
                    {!metricsCollapsed && (
                      <div className="ide-telemetry-inline" aria-label="Execution Metrics">
                        <span className={`ide-telemetry-status ${statusPillClass}`}>
                          {statusLabel}
                        </span>
                        <span className="ide-telemetry-item">
                          Time <strong>{formattedTime}</strong>
                        </span>
                        <span className="ide-telemetry-item hide-md">
                          Mem <strong>{formattedMemory}</strong>
                        </span>
                        <span className="ide-telemetry-item">
                          Exit <strong>{runResult?.exitCode != null ? runResult.exitCode : '—'}</strong>
                        </span>
                        <span className="ide-telemetry-item hide-md">
                          Last <strong>{lastRunAt || '—'}</strong>
                        </span>
                      </div>
                    )}

                    {bottomTab === 'terminal' && !bottomCollapsed && (
                      <button
                        type="button"
                        className="ide-icon-sm"
                        onClick={() => updateActiveTerminal({ result: null, error: '' })}
                        title="Clear Terminal Output"
                        aria-label="Clear Terminal Output"
                      >
                        <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                          <polyline points="3 6 5 6 21 6" />
                          <path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" />
                          <path d="M10 11v6" />
                          <path d="M14 11v6" />
                        </svg>
                      </button>
                    )}
                    <button
                      type="button"
                      className={`ide-icon-sm ide-metrics-toggle ${!metricsCollapsed ? 'active' : ''}`}
                      onClick={() => setMetricsCollapsed((c) => !c)}
                      title={metricsCollapsed ? 'Show Execution Info' : 'Hide Execution Info'}
                      aria-label={metricsCollapsed ? 'Show Execution Info' : 'Hide Execution Info'}
                    >
                      <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                        <line x1="18" y1="20" x2="18" y2="10" />
                        <line x1="12" y1="20" x2="12" y2="4" />
                        <line x1="6" y1="20" x2="6" y2="14" />
                      </svg>
                    </button>
                    <button
                      type="button"
                      className="ide-icon-sm"
                      onClick={() => setBottomCollapsed((c) => !c)}
                      title={bottomCollapsed ? 'Expand Panel (Ctrl+J)' : 'Collapse Panel (Ctrl+J)'}
                      aria-label={bottomCollapsed ? 'Expand Panel' : 'Collapse Panel'}
                    >
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                        {bottomCollapsed ? <polyline points="18 15 12 9 6 15" /> : <polyline points="6 9 12 15 18 9" />}
                      </svg>
                    </button>
                  </div>
                </div>

                {!bottomCollapsed && (
                  <div className="ide-panel-body">
                    <div className="ide-panel-content">
                      {bottomTab === 'terminal' && (
                        <div className="ide-terminal-split">
                          <div className="ide-terminal-pane-left">
                            <div className="ide-term-subtabs">
                              {terminals.map((t) => (
                                <button
                                  key={t.id}
                                  type="button"
                                  className={`ide-term-pill ${t.id === activeTermId ? 'active' : ''}`}
                                  onClick={() => setActiveTermId(t.id)}
                                >
                                  {t.name}
                                </button>
                              ))}
                              <button type="button" className="ide-term-pill" onClick={addTerminalTab} title="New Terminal Tab">
                                +
                              </button>
                            </div>

                            <div className="ide-stdin-row">
                              <label htmlFor="ide-stdin-box">Standard Input (stdin)</label>
                              <textarea
                                id="ide-stdin-box"
                                className="ide-stdin-input"
                                value={stdin}
                                onChange={(e) => setStdin(e.target.value)}
                                placeholder="Enter input passed to scanf / Scanner(System.in)..."
                              />
                            </div>
                          </div>

                          <div className="ide-terminal-pane-right">
                            {isRunning && (
                              <div className="ide-terminal-empty">
                                Compiling and running <strong>{entryFile}</strong> ({language.toUpperCase()})...
                              </div>
                            )}
                            {runError && (
                              <div className="ide-stream-block err">
                                <div className="ide-stream-label">System / Error</div>
                                <pre className="ide-terminal-pre ide-terminal-err">{runError}</pre>
                              </div>
                            )}
                            {runResult && (
                              <>
                                {runResult.status === 'SUCCESS' && (
                                  <div className="ide-terminal-ok">
                                    ✓ Compilation &amp; Execution Succeeded ({entryFile})
                                  </div>
                                )}
                                {runResult.stdout && (
                                  <div className="ide-stream-block">
                                    <div className="ide-stream-label">stdout</div>
                                    <pre className="ide-terminal-pre">{runResult.stdout}</pre>
                                  </div>
                                )}
                                {runResult.stderr && (
                                  <div className="ide-stream-block err">
                                    <div className="ide-stream-label">stderr</div>
                                    <pre className="ide-terminal-pre ide-terminal-err">{runResult.stderr}</pre>
                                  </div>
                                )}
                                {runResult.status === 'COMPILATION_ERROR' && runResult.compilerOutput && (
                                  <div className="ide-stream-block err">
                                    <div className="ide-stream-label">Compiler Diagnostics</div>
                                    <pre className="ide-terminal-pre ide-terminal-err">{runResult.compilerOutput}</pre>
                                  </div>
                                )}
                              </>
                            )}
                            {!isRunning && !runError && !runResult && (
                              <div className="ide-terminal-empty">
                                Ready — press <strong>Run</strong> (<code>Ctrl+Enter</code>) to compile and execute <code>{entryFile}</code>.
                              </div>
                            )}
                          </div>
                        </div>
                      )}

                      {bottomTab === 'problems' && (
                        <div className="ide-problems-list">
                          {(!runResult?.problems || runResult.problems.length === 0) ? (
                            <span style={{ color: '#64748B' }}>No compiler problems detected.</span>
                          ) : (
                            runResult.problems.map((p, i) => (
                              <button
                                key={`${p.file}-${p.line}-${i}`}
                                type="button"
                                className="ide-problem-item"
                                onClick={() => jumpToProblem(p)}
                              >
                                <span className={`ide-sev-badge ${p.severity}`}>{p.severity}</span>
                                <span>
                                  <strong>{p.file}</strong> ({p.line}:{p.column}) — {p.message}
                                </span>
                              </button>
                            ))
                          )}
                        </div>
                      )}

                      {bottomTab === 'output' && (
                        <pre className="ide-terminal-pre">
                          {runResult?.compilerOutput || 'No compiler logs yet. Click Run (Ctrl+Enter).'}
                        </pre>
                      )}

                      {bottomTab === 'status' && (
                        <div style={{ fontFamily: 'var(--font-family)', fontSize: '0.8rem', display: 'flex', flexDirection: 'column', gap: 10 }}>
                          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12, padding: '6px 10px', background: '#F8FAFC', border: '1px solid #E2E8F0', borderRadius: 5 }}>
                            <span>Status: <strong>{statusLabel}</strong></span>
                            <span>Time: <strong>{formattedTime}</strong></span>
                            <span>Memory: <strong>{formattedMemory}</strong></span>
                            <span>Exit Code: <strong>{runResult?.exitCode != null ? runResult.exitCode : '—'}</strong></span>
                            <span>Last Run: <strong>{lastRunAt || '—'}</strong></span>
                            {runResult && (
                              <span>
                                Timed Out: <strong>{runResult.timedOut ? 'Yes' : 'No'}</strong> · Output Truncated:{' '}
                                <strong>{runResult.outputTruncated ? 'Yes' : 'No'}</strong>
                              </span>
                            )}
                          </div>
                          <div>
                            <strong>Run History ({runHistory.length})</strong>
                            {runHistory.length === 0 ? (
                              <p style={{ color: '#64748B', margin: '4px 0 0' }}>No runs recorded yet.</p>
                            ) : (
                              <div style={{ marginTop: 6, display: 'flex', flexDirection: 'column', gap: 4 }}>
                                {runHistory.map((h) => (
                                  <div
                                    key={h.id}
                                    style={{
                                      display: 'flex',
                                      justifyContent: 'space-between',
                                      padding: '4px 8px',
                                      background: '#F8FAFC',
                                      border: '1px solid #E2E8F0',
                                      borderRadius: 4,
                                    }}
                                  >
                                    <span>
                                      {h.time} — <strong>{h.entryFile}</strong> ({h.language.toUpperCase()})
                                    </span>
                                    <span>
                                      {h.status} • {h.executionTimeMs != null ? `${(h.executionTimeMs / 1000).toFixed(3)}s` : '—'} • exit {h.exitCode}
                                    </span>
                                  </div>
                                ))}
                              </div>
                            )}
                          </div>
                        </div>
                      )}
                    </div>
                  </div>
                )}
              </section>
            </div>
          </div>

          {/* Bottom Status Bar */}
          <footer className="ide-status-bar">
            <div className="ide-status-group">
              <span>{projectName}</span>
              <span>{language === 'c' ? 'C (GCC 13.3.0)' : 'Java (OpenJDK 21)'}</span>
              <span className="hide-sm">Entry: {entryFile}</span>
              <button
                type="button"
                className="ide-status-btn"
                onClick={() => {
                  setBottomTab('problems');
                  setBottomCollapsed(false);
                }}
              >
                {runResult?.problems?.length ? `${runResult.problems.length} problem(s)` : 'No issues'}
              </button>
              {runResult && (
                <button
                  type="button"
                  className="ide-status-btn"
                  onClick={() => {
                    setBottomTab('status');
                    setBottomCollapsed(false);
                  }}
                >
                  {formattedTime} · Exit {runResult.exitCode ?? '—'}
                </button>
              )}
            </div>
            <div className="ide-status-group hide-sm">
              <span>Ln {cursorPos.line}, Col {cursorPos.column}</span>
              <span>Spaces: {editorSettings.tabSize}</span>
              <span>UTF-8</span>
              <span>LF</span>
            </div>
          </footer>
        </div>
      </div>

      {/* File Explorer Context Menu */}
      {contextMenu && (
        <div className="ide-context-menu" style={{ top: contextMenu.y, left: contextMenu.x }}>
          <button type="button" onClick={() => openFile(contextMenu.path)}>Open</button>
          <button type="button" onClick={() => handleDuplicateFile(contextMenu.path)}>Duplicate</button>
          <button type="button" onClick={() => handleRenameFile(contextMenu.path)}>Rename</button>
          <button type="button" className="danger" onClick={() => handleDeleteFile(contextMenu.path)}>
            Delete
          </button>
        </div>
      )}
    </div>
  );
}
