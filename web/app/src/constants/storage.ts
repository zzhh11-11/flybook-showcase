/**
 * Centralized localStorage key constants.
 *
 * Using constants instead of magic strings prevents typos and makes
 * it easy to audit all persistent client-side storage in one place.
 *
 * SECURITY NOTE: localStorage is vulnerable to XSS exfiltration.
 * In production, prefer httpOnly cookies for sensitive tokens.
 */

export const STORAGE_KEYS = {
  USER_ID: 'userId',
  ROLE: 'role',
  USERNAME: 'username',
  MEMBER_LEVEL: 'memberLevel',
  MILES: 'miles',
  AVATAR_URL: 'avatarUrl',
  DEVICE_ID: 'deviceId',
  THEME: 'theme',
  LANGUAGE: 'language',
  RECENT_VIEWS: 'flybook_recent_views',
  FAVORITES: 'flybook_favorites',
  // CSRF token for cross-site request forgery protection
  CSRF_TOKEN: 'csrf_token',
} as const;

/**
 * Authentication-related storage keys.
 * Used for batch operations like clearing auth data on logout or token invalidation.
 *
 * SECURITY NOTE: Token and refresh token are no longer stored in localStorage.
 * They are kept in HttpOnly cookies that JavaScript cannot access.
 */
export const AUTH_KEYS = [
  STORAGE_KEYS.USER_ID,
  STORAGE_KEYS.ROLE,
  STORAGE_KEYS.USERNAME,
  STORAGE_KEYS.MEMBER_LEVEL,
  STORAGE_KEYS.MILES,
  STORAGE_KEYS.AVATAR_URL,
] as const;
