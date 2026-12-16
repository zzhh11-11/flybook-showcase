/**
 * Safe localStorage wrapper that gracefully handles:
 * - Private browsing (Safari throws on setItem)
 * - Quota exceeded
 * - General errors
 *
 * Falls back to an in-memory store when localStorage is unavailable.
 */

const memoryStore: Record<string, string> = {};

function isAvailable(): boolean {
  try {
    const testKey = '__storage_test__';
    localStorage.setItem(testKey, '1');
    localStorage.removeItem(testKey);
    return true;
  } catch {
    return false;
  }
}

const _available = isAvailable();

export const safeStorage = {
  get(key: string): string | null {
    try {
      if (_available) return localStorage.getItem(key);
      return memoryStore[key] ?? null;
    } catch {
      return memoryStore[key] ?? null;
    }
  },

  set(key: string, value: string): void {
    try {
      if (_available) {
        localStorage.setItem(key, value);
      } else {
        memoryStore[key] = value;
      }
    } catch {
      memoryStore[key] = value;
    }
  },

  remove(key: string): void {
    try {
      if (_available) localStorage.removeItem(key);
      delete memoryStore[key];
    } catch {
      delete memoryStore[key];
    }
  },
};
