import { API_BASE_URL } from '../config/api';
import { authService } from './authService';

export const ACADEMIC_API = '/api/academics';
export const ADMIN_ACADEMIC_API = '/api/admin/academics';

export async function academicRequest(path, options = {}) {
  const response = await fetch(API_BASE_URL + path, {
    ...options,
    headers: { ...authService.getAuthHeaders(), ...options.headers },
  });
  if (!response.ok) {
    const error = await response.json().catch(() => ({}));
    const failure = new Error(error.message || 'The academic request could not be completed.');
    failure.status = response.status;
    throw failure;
  }
  return response;
}

export async function academicData(path, options) {
  const response = await academicRequest(path, options);
  return response.status === 204 ? null : response.json();
}

export function sendAcademic(path, body, method = 'POST') {
  return academicData(path, {
    method,
    headers: body instanceof FormData ? undefined : { 'Content-Type': 'application/json' },
    body: body instanceof FormData ? body : JSON.stringify(body),
  });
}

export async function downloadAcademic(path, filename) {
  const response = await academicRequest(path);
  const url = URL.createObjectURL(await response.blob());
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
