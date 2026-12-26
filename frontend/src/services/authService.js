import { API_ENDPOINTS } from '../config/api';

const TOKEN_KEY = 'auth_token';
const USER_KEY = 'auth_user';

async function postPublic(url, body, fallback) {
  let response;
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify(body),
    });
  } catch {
    const error = new Error('Unable to connect to the portal. Please check your connection and try again.');
    error.status = 0;
    throw error;
  }
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data.message || fallback);
    error.status = response.status;
    error.code = data.code;
    error.errors = data.errors || null;
    throw error;
  }
  return data;
}

/**
 * Authentication service handling communication with Spring Boot backend endpoints.
 */
export const authService = {
  /** Asks for a password reset link. The answer never says whether the account exists. */
  requestPasswordReset(email) {
    return postPublic(API_ENDPOINTS.PASSWORD_FORGOT, { email }, 'The request could not be sent.');
  },

  /** Sets a new password with the token from the emailed link. */
  resetPassword(token, newPassword) {
    return postPublic(API_ENDPOINTS.PASSWORD_RESET, { token, newPassword }, 'The password could not be changed.');
  },

  /**
   * Authenticate an existing user with email and password.
   * @param {Object} credentials { email, password }
   * @returns {Promise<Object>} AuthResponse { token, tokenType, expiresIn, user }
   */
  async login({ email, password }) {
    return postPublic(API_ENDPOINTS.LOGIN, { email, password }, 'Login failed');
  },

  /**
   * Persist authenticated token and user profile in browser storage.
   * Aligns with backend stateless JWT architecture.
   */
  saveAuth(authResponse) {
    if (authResponse?.token) {
      localStorage.setItem(TOKEN_KEY, authResponse.token);
    }
    if (authResponse?.user) {
      localStorage.setItem(USER_KEY, JSON.stringify(authResponse.user));
    }
    window.dispatchEvent(new Event('auth-changed'));
  },

  /** Ends the session on the server, for every device. The browser forgets it even when this fails. */
  async logout() {
    const headers = this.getAuthHeaders();
    if (!headers.Authorization) return;
    await fetch(API_ENDPOINTS.LOGOUT, { method: 'POST', headers, signal: AbortSignal.timeout(4000) }).catch(() => {});
  },

  /** Whether the current session proves the person owns the email address. */
  hasVerifiedEmail() {
    try {
      const payload = this.getAuthToken().split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
      return JSON.parse(atob(payload)).verifiedEmail === true;
    } catch {
      return false;
    }
  },

  /**
   * Retrieve currently stored JWT token.
   */
  getAuthToken() {
    return localStorage.getItem(TOKEN_KEY);
  },

  /**
   * Retrieve currently stored user profile.
   */
  getAuthUser() {
    try {
      const user = localStorage.getItem(USER_KEY);
      return user ? JSON.parse(user) : null;
    } catch {
      return null;
    }
  },

  /**
   * Clear session upon logout.
   */
  clearAuth() {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
  },

  /**
   * Exchanges a single-use OAuth authorization code for an application JWT.
   * @param {string} code One-time authorization code
   * @returns {Promise<Object>} AuthResponse { token, tokenType, expiresIn, user }
   */
  async exchangeOAuthCode(code) {
    return postPublic(API_ENDPOINTS.OAUTH2_EXCHANGE, { code }, 'OAuth code exchange failed.');
  },

  /**
   * Builds Authorization headers for authenticated requests.
   */
  getAuthHeaders() {
    const token = this.getAuthToken();
    const headers = { 'Accept': 'application/json' };
    if (token) {
      headers['Authorization'] = `Bearer ${token}`;
    }
    return headers;
  },

  /**
   * Check if an active token exists.
   */
  isAuthenticated() {
    return Boolean(localStorage.getItem(TOKEN_KEY));
  },

  /**
   * Alias for getAuthUser.
   */
  getUser() {
    return this.getAuthUser();
  },

  /**
   * Updates stored user profile in local storage.
   */
  setUser(user) {
    if (user) {
      localStorage.setItem(USER_KEY, JSON.stringify(user));
    }
  },
};

