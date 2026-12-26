import { API_BASE_URL } from '../config/api';
import { authService } from './authService';

function authHeaders() {
  const token = authService.getAuthToken();
  return {
    'Content-Type': 'application/json',
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
  };
}

/**
 * Buffered, non-blocking coding behaviour tracker + ADMIN analytics client.
 */
export class CodingTracker {
  constructor() {
    this.sessionId = null;
    this.enabled = false;
    this.sequence = 0;
    this.clockOffset = 0;
    this.snapshotSeq = 0;
    this.queue = [];
    this.flushing = false;
    this.ended = false;
  }

  async start({ language, projectName = 'workspace', problemTitle = null }) {
    try {
      const res = await fetch(`${API_BASE_URL}/api/coding-analytics/sessions/start`, {
        method: 'POST',
        headers: authHeaders(),
        body: JSON.stringify({ language, projectName, problemTitle }),
      });
      if (!res.ok) return null;
      const data = await res.json();
      if (data.enabled === false || !data.sessionId) {
        this.enabled = false;
        this.sessionId = null;
        this.queue = [];
        return null;
      }
      this.enabled = true;
      this.sessionId = data.sessionId;
      this.clockOffset = data.startedAt - Date.now(); // follow the server's clock
      this.ended = false;
      this.enqueue('SESSION_STARTED', null, language, { projectName });
      return this.sessionId;
    } catch {
      this.enabled = false;
      return null;
    }
  }

  enqueue(type, filePath = null, language = null, metadata = null) {
    if (!this.enabled || !this.sessionId || this.ended) return;
    this.sequence += 1;
    const eventId = `${this.sessionId || 'pending'}-${this.sequence}-${Math.random().toString(36).slice(2, 8)}`;
    this.queue.push({
      eventId,
      sequence: this.sequence,
      timestamp: Date.now() + this.clockOffset,
      type,
      filePath,
      language,
      metadata,
    });
    if (this.queue.length > 500) {
      this.queue.splice(0, this.queue.length - 500);
    }
  }

  async flush() {
    if (!this.enabled || !this.sessionId || this.flushing || this.queue.length === 0) return;
    this.flushing = true;
    const batch = this.queue.slice(0, 100);
    try {
      const res = await fetch(
        `${API_BASE_URL}/api/coding-analytics/sessions/${encodeURIComponent(this.sessionId)}/events`,
        {
          method: 'POST',
          headers: authHeaders(),
          body: JSON.stringify({ events: batch }),
        }
      );
      if (res.ok) {
        this.queue.splice(0, batch.length);
      }
    } catch {
      // Keep buffered events for safe retry on next 5s tick
    } finally {
      this.flushing = false;
    }
  }

  async snapshot({ snapshotType, activeFile, files }) {
    if (!this.enabled || !this.sessionId || !files || files.length === 0) return;
    this.snapshotSeq += 1;
    const seq = this.snapshotSeq;
    try {
      await fetch(
        `${API_BASE_URL}/api/coding-analytics/sessions/${encodeURIComponent(this.sessionId)}/snapshots`,
        {
          method: 'POST',
          headers: authHeaders(),
          body: JSON.stringify({
            snapshotSeq: seq,
            timestamp: Date.now() + this.clockOffset,
            snapshotType,
            activeFile,
            lastEventSeq: this.sequence,
            files: files.map((f) => ({ path: f.path, content: f.content })),
          }),
        }
      );
    } catch {
      // Non-blocking: never interrupt editor usage
    }
  }

  async end(activeDurationMs) {
    if (!this.enabled || !this.sessionId || this.ended) return;
    this.enqueue('SESSION_ENDED', null, null, { activeDurationMs });
    await this.flush();
    this.ended = true;
    try {
      await fetch(
        `${API_BASE_URL}/api/coding-analytics/sessions/${encodeURIComponent(this.sessionId)}/end`,
        {
          method: 'POST',
          headers: authHeaders(),
          body: JSON.stringify({ endedAt: Date.now(), activeDurationMs }),
          keepalive: true,
        }
      );
    } catch {
      // ignore on unload
    }
  }
}

export const adminCodingAnalyticsService = {
  async getStatus() {
    const res = await fetch(`${API_BASE_URL}/api/admin/coding-analytics/status`, {
      headers: authHeaders(),
    });
    if (!res.ok) {
      throw new Error(res.status === 403 ? 'Access denied: ADMIN role required.' : `Failed to load tracking status (${res.status})`);
    }
    return res.json();
  },

  async setStatus(enabled) {
    const res = await fetch(`${API_BASE_URL}/api/admin/coding-analytics/status`, {
      method: 'PUT',
      headers: authHeaders(),
      body: JSON.stringify({ enabled: Boolean(enabled) }),
    });
    if (!res.ok) {
      throw new Error(res.status === 403 ? 'Access denied: ADMIN role required.' : `Failed to update tracking status (${res.status})`);
    }
    return res.json();
  },

  async getOverview(filters = {}) {
    const params = new URLSearchParams();
    Object.entries(filters).forEach(([k, v]) => {
      if (v !== undefined && v !== null && String(v).trim() !== '') {
        params.set(k, String(v).trim());
      }
    });
    const qs = params.toString();
    const res = await fetch(
      `${API_BASE_URL}/api/admin/coding-analytics/overview${qs ? `?${qs}` : ''}`,
      { headers: authHeaders() }
    );
    if (!res.ok) {
      throw new Error(res.status === 403 ? 'Access denied: ADMIN role required.' : `Failed to load analytics (${res.status})`);
    }
    return res.json();
  },

  async getSessionDetail(sessionId) {
    const res = await fetch(
      `${API_BASE_URL}/api/admin/coding-analytics/sessions/${encodeURIComponent(sessionId)}`,
      { headers: authHeaders() }
    );
    if (!res.ok) {
      throw new Error(res.status === 403 ? 'Access denied: ADMIN role required.' : `Failed to load session (${res.status})`);
    }
    return res.json();
  },

  async getSnapshot(sessionId, snapshotSeq) {
    const res = await fetch(
      `${API_BASE_URL}/api/admin/coding-analytics/sessions/${encodeURIComponent(sessionId)}/snapshots/${snapshotSeq}`,
      { headers: authHeaders() }
    );
    if (!res.ok) {
      throw new Error(`Failed to load snapshot (${res.status})`);
    }
    return res.json();
  },

  async downloadExport(sessionId, type) {
    const token = authService.getAuthToken();
    const res = await fetch(
      `${API_BASE_URL}/api/admin/coding-analytics/sessions/${encodeURIComponent(sessionId)}/export?type=${encodeURIComponent(type)}`,
      {
        headers: token ? { Authorization: `Bearer ${token}` } : {},
      }
    );
    if (!res.ok) {
      throw new Error(res.status === 403 ? 'Access denied: ADMIN role required.' : `Export failed (${res.status})`);
    }
    const blob = await res.blob();
    const ext = type === 'events' ? 'jsonl' : 'json';
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `coding-${type}-${sessionId}.${ext}`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
  },
};
