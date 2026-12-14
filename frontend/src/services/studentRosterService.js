import { API_ENDPOINTS } from '../config/api';
import { authService } from './authService';

async function request(url, options = {}) {
  const response = await fetch(url, {
    ...options,
    headers: { ...authService.getAuthHeaders(), ...options.headers },
  });
  if (!response.ok) {
    const error = await response.json().catch(() => ({}));
    throw new Error(error.message || 'The roster request failed.');
  }
  return response.json();
}

export const studentRosterService = {
  list(filters, page, size, signal) {
    const params = new URLSearchParams({ ...filters, page, size });
    return request(`${API_ENDPOINTS.ADMIN_STUDENTS}?${params}`, { signal });
  },

  save(studentId, details, version) {
    const creating = version === undefined;
    const url = creating
      ? API_ENDPOINTS.ADMIN_STUDENTS
      : `${API_ENDPOINTS.ADMIN_STUDENTS}/${encodeURIComponent(studentId)}?version=${version}`;
    return request(url, {
      method: creating ? 'POST' : 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(creating ? { studentId, details } : details),
    });
  },
};
