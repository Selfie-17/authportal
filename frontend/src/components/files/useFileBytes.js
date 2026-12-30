import { useCallback, useEffect, useState } from 'react';
import { academicRequest } from '../../services/academicsService';

/** The content of one stored file: { bytes, error, problem(message), retry() }. A file never shows the content of another one. */
export function useFileBytes(path) {
  const [result, setResult] = useState({});
  const [attempt, setAttempt] = useState(0);
  const { bytes, error } = result.path === path ? result : {};
  const problem = useCallback((message) => setResult({ path, error: message }), [path]);

  useEffect(() => {
    const controller = new AbortController();
    setResult({});
    academicRequest(path, { signal: controller.signal, cache: 'no-store' })
      .then((response) => response.arrayBuffer())
      .then((data) => { if (!controller.signal.aborted) setResult({ path, bytes: new Uint8Array(data) }); })
      .catch((failure) => { if (!controller.signal.aborted) problem(failure.message || 'The file could not be loaded.'); });
    return () => controller.abort();
  }, [path, attempt, problem]);

  return { bytes, error, problem, retry: () => setAttempt((now) => now + 1) };
}
