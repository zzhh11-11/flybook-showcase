import { STORAGE_KEYS } from '../constants/storage';

export interface RecentView {
  from: string;
  to: string;
  fromCity?: string;
  toCity?: string;
  viewedAt: number; // unix ms
}

const KEY = STORAGE_KEYS.RECENT_VIEWS;
const MAX = 8;

export function recordRecentView(view: Omit<RecentView, 'viewedAt'>): void {
  if (!view.from || !view.to) return;
  try {
    const raw = localStorage.getItem(KEY);
    const list: RecentView[] = raw ? JSON.parse(raw) : [];
    // De-dup by from+to
    const filtered = list.filter(v => !(v.from === view.from && v.to === view.to));
    filtered.unshift({ ...view, viewedAt: Date.now() });
    const trimmed = filtered.slice(0, MAX);
    localStorage.setItem(KEY, JSON.stringify(trimmed));
  } catch {
    // ignore storage errors
  }
}

export function getRecentViews(): RecentView[] {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return [];
    const list: RecentView[] = JSON.parse(raw);
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

export function clearRecentViews(): void {
  try { localStorage.removeItem(KEY); } catch { /* noop */ }
}
