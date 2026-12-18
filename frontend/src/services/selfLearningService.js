import { API_BASE_URL } from '../config/api';
import { authService } from './authService';

async function apiFetch(path, options = {}) {
  const token = authService.getAuthToken();
  const res = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...options.headers,
    },
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    throw new Error(err.message || `Request failed (${res.status})`);
  }
  return res.json();
}

export const selfLearningService = {
  getProgress() {
    return apiFetch('/api/student/self-learning/progress');
  },

  saveProgress(payload) {
    return apiFetch('/api/student/self-learning/progress', {
      method: 'PUT',
      body: JSON.stringify(payload),
    });
  },

  savePreferences(preferredLanguage) {
    return apiFetch('/api/student/self-learning/preferences', {
      method: 'PUT',
      body: JSON.stringify({ preferredLanguage }),
    });
  },

  askTutor(payload) {
    return apiFetch('/api/student/self-learning/tutor', {
      method: 'POST',
      body: JSON.stringify(payload),
    });
  },

  async fetchLessonMarkdown(courseId, lang, topicNumber) {
    const padded = String(topicNumber).padStart(2, '0');
    const url = `/self-learning/lessons/${encodeURIComponent(courseId)}/${encodeURIComponent(lang)}/${padded}.md`;
    const res = await fetch(url);
    if (!res.ok) {
      throw new Error(`Lesson not found (${res.status})`);
    }
    return res.text();
  },
};
