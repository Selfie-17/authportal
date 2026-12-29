import { openPdfTab, showPdfTabError } from '../utils/pdfTab';
import { API_ENDPOINTS } from '../config/api';
import { authService } from './authService';
import { reportCache } from './cache/reportCache';
import { pdfCache } from './cache/pdfCache';
import { gridCache } from './cache/gridCache';

// In-flight request deduplication map to prevent parallel duplicate GET requests
const pendingRequests = new Map();

/**
 * Service managing Teacher Evaluation Spreadsheet Table, JSON uploads,
 * single-student evaluation reports, and persistent teacher feedback.
 * Supports multi-provider AI evaluations (Gemini, Ollama), client-side memoization,
 * and instant 0ms report/PDF switching.
 */
// Marks that are being saved. A report is read only afterwards, or it would show the marks from before.
const runningSaves = new Set();
let reportGeneration = 0;

/** Forgets loaded reports, and also those still on their way, which may hold older marks. */
function forgetReports() {
  reportCache.clear();
  reportGeneration += 1;
  [...pendingRequests.keys()].filter((key) => key.startsWith('report:')).forEach((key) => pendingRequests.delete(key));
}

export const evaluationService = {
  // Re-export cache instances for explicit invalidation when needed
  reportCache,
  pdfCache,
  gridCache,

  /**
   * Builds authenticated request headers.
   */
  getHeaders(isMultipart = false) {
    const token = authService.getAuthToken();
    const headers = {};
    if (token) {
      headers['Authorization'] = `Bearer ${token}`;
    }
    if (!isMultipart) {
      headers['Accept'] = 'application/json';
      headers['Content-Type'] = 'application/json';
    }
    return headers;
  },

  /**
   * Fetches the dynamic evaluation table grid:
   * Dynamic weeks, dynamic student rows, and compact score summaries.
   * Utilizes Stale-While-Revalidate caching for instant tab transitions.
   */
  async getGrid(forceRefresh = false, semester = null, sessionYear = null, courseId = null) {
    const semKey = semester != null || sessionYear != null || courseId != null
      ? `${semester ?? 'def'}:${sessionYear ?? 'def'}:${courseId ?? 'all'}`
      : null;
    if (!forceRefresh && gridCache.has(semKey)) {
      return gridCache.get(semKey);
    }

    const cacheKey = `grid:sem${semester ?? 'def'}:sess${sessionYear ?? 'def'}:course${courseId ?? 'all'}`;
    if (pendingRequests.has(cacheKey)) {
      return pendingRequests.get(cacheKey);
    }

    const fetchPromise = (async () => {
      try {
        const params = new URLSearchParams();
        if (semester != null) params.append('semester', String(semester));
        if (sessionYear != null) params.append('sessionYear', String(sessionYear));
        if (courseId != null) params.append('courseId', String(courseId));
        const qs = params.toString();
        const url = qs
          ? `${API_ENDPOINTS.TEACHER_EVALUATIONS_GRID}?${qs}`
          : API_ENDPOINTS.TEACHER_EVALUATIONS_GRID;
        const response = await fetch(url, {
          method: 'GET',
          headers: this.getHeaders(),
        });

        if (!response.ok) {
          const data = await response.json().catch(() => ({}));
          throw Object.assign(new Error(data.message || 'Failed to load evaluation table grid.'), { status: response.status });
        }
        const data = await response.json();
        gridCache.set(semKey, data);
        if (semKey === null && data?.selectedSemester != null) {
          gridCache.set(`${data.selectedSemester}:${data.selectedSessionYear ?? 'def'}:${data.selectedCourseId ?? 'all'}`, data);
        }
        return data;
      } finally {
        pendingRequests.delete(cacheKey);
      }
    })();

    pendingRequests.set(cacheKey, fetchPromise);
    return fetchPromise;
  },

  /**
   * Uploads an evaluation JSON file (multipart/form-data) with optional provider and semester.
   */
  async uploadJsonFile(file, provider = null, semester = null, sessionYear = null, courseId = null) {
    const formData = new FormData();
    formData.append('file', file);

    const token = authService.getAuthToken();
    const headers = {};
    if (token) {
      headers['Authorization'] = `Bearer ${token}`;
    }

    const params = new URLSearchParams();
    if (provider) params.append('provider', provider);
    if (semester != null) params.append('semester', String(semester));
    if (sessionYear != null) params.append('sessionYear', String(sessionYear));
    if (courseId) params.append('courseId', String(courseId));
    const qs = params.toString();
    const url = qs
      ? `${API_ENDPOINTS.TEACHER_EVALUATIONS_UPLOAD}?${qs}`
      : API_ENDPOINTS.TEACHER_EVALUATIONS_UPLOAD;

    const response = await fetch(url, {
      method: 'POST',
      headers,
      body: formData,
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw new Error(data.message || 'Failed to upload and process evaluation JSON file.');
    }
    // Invalidate grid and report caches on new upload
    gridCache.invalidate();
    forgetReports();
    return data;
  },

  /** Subjects of one term, for the import form. */
  async getSubjects(sessionYear, semester) {
    const response = await fetch(`${API_ENDPOINTS.TEACHER_EVALUATIONS_UPLOAD.replace(/upload$/, 'subjects')}?sessionYear=${sessionYear}&semester=${semester}`,
      { headers: this.getHeaders() });
    const data = await response.json().catch(() => null);
    if (!response.ok) throw new Error(data?.message || 'The subjects could not be loaded.');
    return data;
  },

  /**
   * Uploads raw JSON string directly with optional provider and semester.
   */
  async uploadJsonString(jsonString, provider = null, semester = null) {
    const params = new URLSearchParams();
    if (provider) params.append('provider', provider);
    if (semester != null) params.append('semester', String(semester));
    const qs = params.toString();
    const url = qs
      ? `${API_ENDPOINTS.TEACHER_EVALUATIONS_UPLOAD_JSON}?${qs}`
      : API_ENDPOINTS.TEACHER_EVALUATIONS_UPLOAD_JSON;

    const response = await fetch(url, {
      method: 'POST',
      headers: this.getHeaders(),
      body: jsonString,
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw new Error(data.message || 'Failed to process evaluation JSON data.');
    }
    // Invalidate grid and report caches on new upload
    gridCache.invalidate();
    forgetReports();
    return data;
  },

  /** Lets later readers wait for a save that is running or queued. */
  trackSave(save) {
    runningSaves.add(save);
    save.finally(() => runningSaves.delete(save));
  },

  /**
   * Fetches the detailed multi-provider student report for a specific Student ID, Week, optional Provider, and optional Semester.
   * Caches response in memory so switching between Gemini & Ollama takes 0ms with zero network requests.
   */
  async getStudentReport(studentId, week, provider = null, forceRefresh = false, semester = null, sessionYear = null, courseId = null) {
    if (!studentId || !week) {
      throw new Error('Student ID and week are required.');
    }

    const normId = studentId.trim().toUpperCase();
    const normWeek = week.trim();
    const cacheParts = [normWeek];
    if (semester != null) cacheParts.push(`sem${semester}`);
    if (sessionYear != null) cacheParts.push(`session${sessionYear}`);
    if (courseId != null) cacheParts.push(`course${courseId}`);
    const cacheWeek = cacheParts.join('::');

    while (runningSaves.size) await Promise.allSettled([...runningSaves]);

    // 1. Check in-memory report cache (0ms instant return)

    if (!forceRefresh && reportCache.has(normId, cacheWeek)) {
      const cached = reportCache.get(normId, cacheWeek);
      if (provider && cached.reports && cached.reports[provider.toLowerCase()]) {
        return {
          ...cached.reports[provider.toLowerCase()],
          studentEmail: cached.studentEmail,
          reports: cached.reports,
          availableProviders: cached.availableProviders || Object.keys(cached.reports),
        };
      }
      return cached;
    }

    // 2. Request deduplication
    const reqKey = `report:${normId}:${cacheWeek.toLowerCase()}`;
    if (pendingRequests.has(reqKey)) {
      return pendingRequests.get(reqKey);
    }

    const generation = reportGeneration;
    const fetchPromise = (async () => {
      try {
        const params = new URLSearchParams({ studentId: normId, week: normWeek });
        if (provider) {
          params.append('provider', provider);
        }
        if (semester != null) {
          params.append('semester', String(semester));
        }
        if (sessionYear != null) {
          params.append('sessionYear', String(sessionYear));
        }
        if (courseId != null) {
          params.append('courseId', String(courseId));
        }
        const url = `${API_ENDPOINTS.TEACHER_EVALUATIONS_REPORT}?${params.toString()}`;

        const response = await fetch(url, {
          method: 'GET',
          headers: this.getHeaders(),
        });

        if (!response.ok) {
          const data = await response.json().catch(() => ({}));
          throw new Error(data.message || `Failed to load evaluation report for ${studentId} (${week}).`);
        }
        const data = await response.json();

        // Cache the multi-provider response
        if (generation === reportGeneration) reportCache.set(normId, cacheWeek, data);
        return data;
      } finally {
        if (pendingRequests.get(reqKey) === fetchPromise) pendingRequests.delete(reqKey);
      }
    })();

    pendingRequests.set(reqKey, fetchPromise);
    return fetchPromise;
  },

  /**
   * Saves or updates teacher feedback (reviewed Yes/No, feedback text, optional score & sections) for Student ID + Week.
   */
  async saveFeedback(payload) {
    const response = await fetch(API_ENDPOINTS.TEACHER_EVALUATIONS_FEEDBACK, {
      method: 'POST',
      headers: this.getHeaders(),
      body: JSON.stringify(payload),
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw Object.assign(new Error(data.message || 'Failed to save teacher feedback.'), { status: response.status });
    }

    // The next opening must show what is stored now.
    gridCache.invalidate();
    forgetReports();

    return data;
  },

  /**
   * Updates the final awarded score and section-by-section breakdown for a student's evaluation report.
   */
  async updateScore(payload) {
    const response = await fetch(API_ENDPOINTS.TEACHER_EVALUATIONS_SCORE, {
      method: 'PATCH',
      keepalive: true, // a change made just before the page closes still arrives
      headers: this.getHeaders(),
      body: JSON.stringify(payload),
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw Object.assign(new Error(data.message || 'Failed to update marks.'), { status: response.status });
    }

    // The table and a reopened report must show the new marks.
    gridCache.invalidate();
    forgetReports();

    return data;
  },

  /**
   * Deletes a student's evaluation report for a specific week (optionally provider-scoped), or all reports if week is omitted.
   */
  async deleteStudentReport(studentId, week, provider = null, semester = null, sessionYear = null, courseId = null) {
    const params = new URLSearchParams({ studentId });
    if (week) params.append('week', week);
    if (provider) params.append('provider', provider);
    if (semester != null) params.append('semester', String(semester));
    if (sessionYear != null) params.append('sessionYear', String(sessionYear));
    if (courseId != null) params.append('courseId', String(courseId));
    const url = `${API_ENDPOINTS.TEACHER_EVALUATIONS_REPORT}?${params.toString()}`;

    const response = await fetch(url, {
      method: 'DELETE',
      headers: this.getHeaders(),
    });

    if (!response.ok) {
      const data = await response.json().catch(() => ({}));
      throw new Error(data.message || `Failed to delete evaluation report for ${studentId}.`);
    }

    // Invalidate caches
    forgetReports();
    pdfCache.clear();
    gridCache.invalidate();

    return await response.json();
  },

  /** A PDF belongs to one term and subject, so the cache must keep them apart. */
  pdfCacheWeek(week, { semester, sessionYear, courseId } = {}) {
    return [week, semester ?? '', sessionYear ?? '', courseId ?? ''].join('::');
  },

  /**
   * Fetches the student's uploaded PDF report as both a secure Blob URL and Uint8Array data.
   * Memoizes in pdfCache to completely eliminate repeated multi-MB downloads from cloud storage.
   */
  async getStudentPdfData(studentId, week, forceRefresh = false, scope = {}) {
    const normId = (studentId || '').trim().toUpperCase();
    const normWeek = (week || '').trim();
    const cacheWeek = this.pdfCacheWeek(normWeek, scope);

    // 1. Check in-memory PDF cache
    if (!forceRefresh && pdfCache.has(normId, cacheWeek)) {
      const cached = pdfCache.get(normId, cacheWeek);
      if (cached && (cached.blobUrl || typeof cached === 'string')) {
        return typeof cached === 'string'
          ? { blobUrl: cached, uint8Array: null }
          : cached;
      }
    }

    // 2. Request deduplication
    const pdfKey = `pdf:${normId}:${cacheWeek.toLowerCase()}`;
    if (pendingRequests.has(pdfKey)) {
      return pendingRequests.get(pdfKey);
    }

    const fetchPromise = (async () => {
      try {
        const url = API_ENDPOINTS.TEACHER_EVALUATIONS_PDF(normId, normWeek, scope);
        const headers = this.getHeaders();
        headers['Accept'] = 'application/pdf, */*';

        const fetchStart = performance.now();
        const response = await fetch(url, {
          method: 'GET',
          headers,
        });

        if (!response.ok) {
          let errorMsg = `PDF not found for student ${normId} (${normWeek}).`;
          try {
            const data = await response.json();
            if (data && data.message) errorMsg = data.message;
          } catch (_) {}
          const error = new Error(errorMsg);
          error.status = response.status;
          throw error;
        }

        const bodyStart = performance.now();
        const arrayBuffer = await response.arrayBuffer();
        console.info('pdf_fetch_timing', {
          headers_ms: Math.round(bodyStart - fetchStart),
          body_ms: Math.round(performance.now() - bodyStart),
          bytes: arrayBuffer.byteLength,
        });
        const blob = new Blob([arrayBuffer], { type: 'application/pdf' });
        const blobUrl = window.URL.createObjectURL(blob);
        const uint8Array = new Uint8Array(arrayBuffer);

        const pdfData = {
          blobUrl,
          blob,
          uint8Array,
          arrayBuffer,
        };

        pdfCache.set(normId, cacheWeek, pdfData);
        return pdfData;
      } finally {
        pendingRequests.delete(pdfKey);
      }
    })();

    pendingRequests.set(pdfKey, fetchPromise);
    return fetchPromise;
  },

  /**
   * Fetches the student's uploaded PDF report as a secure Blob URL for inline viewing.
   */
  async getStudentPdfBlobUrl(studentId, week, forceRefresh = false, scope = {}) {
    const data = await this.getStudentPdfData(studentId, week, forceRefresh, scope);
    return data.blobUrl;
  },

  /**
   * Downloads the student's uploaded PDF report.
   */
  async downloadStudentPdf(studentId, week, filename = 'observation_report.pdf', scope = {}) {
    const blobUrl = await this.getStudentPdfBlobUrl(studentId, week, false, scope);
    const link = document.createElement('a');
    link.href = blobUrl;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
  },

  /**
   * Opens the student's uploaded PDF report in a new browser tab.
   * Handles pre-opening a blank tab to bypass browser popup blockers.
   */
  async openStudentPdfInNewTab(studentId, week, scope = {}) {
    if (!studentId || !week) {
      throw new Error('Student ID and week are required to open PDF.');
    }

    const newTab = openPdfTab(`PDF - ${studentId} ${week}`);

    try {
      const data = await this.getStudentPdfData(studentId, week, false, scope);
      if (newTab && !newTab.closed) {
        newTab.location.href = data.blobUrl;
      } else {
        window.open(data.blobUrl, '_blank');
      }
    } catch (err) {
      showPdfTabError(newTab, err.message);
      throw err;
    }
  },
};
