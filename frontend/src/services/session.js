import { API_BASE_URL } from '../config/api';
import { authService } from './authService';
import { unsaved } from '../utils/unsaved';

/**
 * Leaves the page completely, so nothing the last person loaded stays in memory.
 * This also stops requests and timers that still belong to their session.
 */
export function leaveSession(reason) {
  unsaved.clear(); // the next person must not see them, and leaving must not wait for an answer
  authService.clearAuth();
  sessionStorage.clear();
  window.location.replace(reason ? `/login?session=${reason}` : '/login');
}

/**
 * Ends the session when the server says its token is no longer valid. Temporary faults (503),
 * wrong passwords and missing permissions keep the person signed in.
 */
export function watchSession() {
  const browserFetch = window.fetch.bind(window);

  window.fetch = async (input, options) => {
    const token = authService.getAuthToken();
    const response = await browserFetch(input, options);
    const url = typeof input === 'string' ? input : input?.url || String(input);

    if (response.status === 401 && token && url.startsWith(API_BASE_URL) && token === authService.getAuthToken()) {
      const body = await response.clone().json().catch(() => ({}));
      if (body.code === 'UNAUTHORIZED') leaveSession('expired');
    }
    return response;
  };

  // Another tab signed out or switched account: this tab must not keep showing the previous person.
  let userId = authService.getAuthUser()?.id;
  window.addEventListener('storage', (event) => {
    if (event.key !== null && event.key !== 'auth_token' && event.key !== 'auth_user') return;
    const current = authService.isAuthenticated() ? authService.getAuthUser()?.id : undefined;
    if (current !== userId) {
      unsaved.clear();
      window.location.replace('/');
    }
  });
  // Signing in happens without a page load, so remember who is using this tab.
  window.addEventListener('auth-changed', () => {
    userId = authService.getAuthUser()?.id;
  });
}
