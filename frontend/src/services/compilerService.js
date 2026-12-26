import { API_BASE_URL } from '../config/api';
import { authService } from './authService';

/**
 * Client service for compiling and executing C and Java workspaces.
 */
export const compilerService = {
  async run({ language, entryFile, files, stdin, signal, codingSession }) {
    const token = authService.getAuthToken();
    const res = await fetch(`${API_BASE_URL}/api/compiler/run${codingSession ? `?session=${encodeURIComponent(codingSession)}` : ''}`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify({ language, entryFile, files, stdin }),
      signal,
    });

    if (!res.ok) {
      let msg = `Compiler request failed (${res.status})`;
      try {
        const err = await res.json();
        if (err?.message) msg = err.message;
      } catch {
        // ignore JSON parse error
      }
      throw new Error(msg);
    }

    return res.json();
  },
};
