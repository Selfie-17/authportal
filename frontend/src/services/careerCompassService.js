import { API_ENDPOINTS } from '../config/api';
import { authService } from './authService';

/**
 * Service for recording CSE Career Compass clicks and retrieving admin analytics.
 */
export const careerCompassService = {
  /**
   * Records a click when a user opens CSE Career Compass.
   */
  async recordClick() {
    const res = await fetch(API_ENDPOINTS.CAREER_COMPASS_CLICK, {
      method: 'POST',
      keepalive: true,
      headers: {
        Accept: 'application/json',
        ...authService.getAuthHeaders(),
      },
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || 'Failed to record Career Compass click.');
    }
    return res.json();
  },

  /**
   * Fetches summary click overview (unique users + total clicks) for ADMIN.
   */
  async getOverview() {
    const res = await fetch(API_ENDPOINTS.CAREER_COMPASS_OVERVIEW, {
      headers: {
        Accept: 'application/json',
        ...authService.getAuthHeaders(),
      },
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || 'Failed to load Career Compass overview.');
    }
    return res.json();
  },

  /**
   * Fetches paginated detailed timestamped click logs ("ALL") or unique user click totals ("UNIQUE") for ADMIN.
   */
  async getDetailedStats(page = 0, size = 15, mode = 'ALL') {
    const url = new URL(API_ENDPOINTS.CAREER_COMPASS_STATS, window.location.origin);
    url.searchParams.set('page', page);
    url.searchParams.set('size', size);
    url.searchParams.set('mode', mode);

    const res = await fetch(url.toString(), {
      headers: {
        Accept: 'application/json',
        ...authService.getAuthHeaders(),
      },
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || 'Failed to load Career Compass detailed stats.');
    }
    return res.json();
  },
};
