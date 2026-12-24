import React, { useEffect, useState } from 'react';
import Editor from '@monaco-editor/react';
import { compilerService } from '../../services/compilerService';

const DEFAULT_STARTER = {
  c: {
    entryFile: 'main.c',
    monacoLang: 'c',
    label: 'C (GCC 13.3.0)',
    code: `#include <stdio.h>\n\nint main(void) {\n    printf("Hello, World!\\n");\n    return 0;\n}\n`,
  },
  java: {
    entryFile: 'Main.java',
    monacoLang: 'java',
    label: 'Java (OpenJDK 21)',
    code: `public class Main {\n    public static void main(String[] args) {\n        System.out.println("Hello, World!");\n    }\n}\n`,
  },
  python: {
    entryFile: 'main.py',
    monacoLang: 'python',
    label: 'Python 3',
    code: `print("Hello, World!")\n`,
  },
};

function resolveJavaEntryFile(code) {
  const match = String(code || '').match(/\bpublic\s+class\s+([A-Za-z_][A-Za-z0-9_]*)/);
  return match ? `${match[1]}.java` : 'Main.java';
}

export default function LessonCodeRunner({ courseId, externalCode, externalVersion }) {
  const defaultLang = courseId === 'oop' ? 'java' : courseId === 'dsa' ? 'python' : 'c';
  const [language, setLanguage] = useState(defaultLang);
  const [code, setCode] = useState(externalCode || DEFAULT_STARTER[defaultLang].code);
  const [stdin, setStdin] = useState('');
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [editorHeight, setEditorHeight] = useState(() =>
    typeof window !== 'undefined'
      ? Math.max(420, Math.min(540, Math.round(window.innerHeight * 0.54)))
      : 480,
  );

  const startVerticalResize = (e) => {
    e.preventDefault();
    const startY = e.clientY;
    const startHeight = editorHeight;
    const maxHeight = Math.max(420, window.innerHeight - 240);

    const onMove = (moveEvent) => {
      const delta = moveEvent.clientY - startY;
      const next = Math.max(180, Math.min(maxHeight, startHeight + delta));
      setEditorHeight(next);
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  useEffect(() => {
    const nextLang = courseId === 'oop' ? 'java' : courseId === 'dsa' ? 'python' : 'c';
    setLanguage(nextLang);
    setCode(externalCode || DEFAULT_STARTER[nextLang].code);
    setResult(null);
    setError('');
  }, [courseId, externalCode, externalVersion]);

  const handleLanguageChange = (nextLang) => {
    setLanguage(nextLang);
    setCode(DEFAULT_STARTER[nextLang].code);
    setResult(null);
    setError('');
  };

  const handleRun = async () => {
    setRunning(true);
    setError('');
    try {
      const entryFile =
        language === 'java'
          ? resolveJavaEntryFile(code)
          : DEFAULT_STARTER[language].entryFile;
      const response = await compilerService.run({
        language,
        entryFile,
        files: [{ path: entryFile, content: code }],
        stdin,
      });
      setResult(response);
    } catch (err) {
      setError(err.message || 'Compiler execution failed.');
    } finally {
      setRunning(false);
    }
  };

  const handleReset = () => {
    setCode(externalCode || DEFAULT_STARTER[language].code);
    setResult(null);
    setError('');
  };

  const cfg = DEFAULT_STARTER[language];

  return (
    <div className="sl-runner">
      <div className="sl-runner-header">
        <div className="sl-runner-title">
          <strong>Code Practice</strong>
          <select
            className="sl-runner-lang"
            value={language}
            onChange={(e) => handleLanguageChange(e.target.value)}
            aria-label="Compiler language"
          >
            <option value="c">C (GCC 13.3.0)</option>
            <option value="java">Java (OpenJDK 21)</option>
            <option value="python">Python 3</option>
          </select>
        </div>
        <div className="sl-runner-actions">
          <button type="button" className="sl-runner-btn-sec" onClick={handleReset} disabled={running}>
            Reset
          </button>
          <button type="button" className="sl-runner-btn-run" onClick={handleRun} disabled={running}>
            {running ? 'Running…' : '▶ Run'}
          </button>
        </div>
      </div>

      <div className="sl-runner-editor">
        <Editor
          height={`${editorHeight}px`}
          language={cfg.monacoLang}
          theme="light"
          value={code}
          onChange={(val) => setCode(val ?? '')}
          options={{
            minimap: { enabled: false },
            fontFamily: '"JetBrains Mono", Consolas, monospace',
            fontSize: 14,
            lineNumbers: 'on',
            scrollBeyondLastLine: false,
            automaticLayout: true,
            tabSize: 4,
          }}
        />
      </div>

      <div
        className="sl-runner-vresizer"
        role="separator"
        aria-orientation="horizontal"
        aria-label="Resize code editor height"
        title="Drag to resize editor height"
        onMouseDown={startVerticalResize}
      >
        <span className="sl-runner-vresizer-grip" aria-hidden="true" />
      </div>

      <div className="sl-runner-io">
        <label className="sl-runner-io-label" htmlFor="sl-stdin-box">
          Standard Input (stdin)
        </label>
        <textarea
          id="sl-stdin-box"
          className="sl-runner-stdin"
          rows={2}
          placeholder="Optional program input..."
          value={stdin}
          onChange={(e) => setStdin(e.target.value)}
        />

        {error && <div className="sl-runner-error">{error}</div>}

        {result && (
          <div className="sl-runner-output">
            <div className="sl-runner-status-bar">
              <span className={`sl-runner-badge ${result.status === 'SUCCESS' ? 'ok' : 'err'}`}>
                {result.status}
              </span>
              {result.executionTimeMs != null && <span>{result.executionTimeMs} ms</span>}
              {result.memoryKb != null && <span>{(result.memoryKb / 1024).toFixed(1)} MB</span>}
              <span>Exit {result.exitCode}</span>
            </div>

            {result.compilerOutput && (
              <pre className="sl-runner-pre err">{result.compilerOutput}</pre>
            )}
            {result.stdout && (
              <pre className="sl-runner-pre">{result.stdout}</pre>
            )}
            {result.stderr && (
              <pre className="sl-runner-pre err">{result.stderr}</pre>
            )}
            {!result.compilerOutput && !result.stdout && !result.stderr && (
              <div className="sl-runner-empty">(No output)</div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}
