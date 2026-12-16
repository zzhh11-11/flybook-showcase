const STORAGE_KEY = 'chat_sessions_history';
/** The id of the conversation currently open in the chat widget. */
export const ACTIVE_SESSION_KEY = 'chat_session_id';
const MAX_SESSIONS = 5;
const EXPIRE_DAYS = 7;
const EXPIRE_MS = EXPIRE_DAYS * 24 * 60 * 60 * 1000;

export interface ChatSessionSummary {
  id: string;
  previewText: string;
  updatedAt: number;
}

function readSessions(): ChatSessionSummary[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as ChatSessionSummary[];
    if (!Array.isArray(parsed)) return [];
    return parsed;
  } catch {
    return [];
  }
}

function writeSessions(sessions: ChatSessionSummary[]): void {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(sessions));
  } catch {
    // Ignore storage quota / private-mode errors.
  }
}

function filterExpired(sessions: ChatSessionSummary[]): ChatSessionSummary[] {
  const now = Date.now();
  return sessions.filter((s) => now - s.updatedAt <= EXPIRE_MS);
}

/**
 * Save or update a session summary. Keeps at most 5 entries and removes
 * entries older than 7 days.
 */
export function saveSession(sessionId: string, previewText: string): void {
  const sessions = filterExpired(readSessions());
  const withoutCurrent = sessions.filter((s) => s.id !== sessionId);
  withoutCurrent.push({
    id: sessionId,
    previewText: previewText.slice(0, 60),
    updatedAt: Date.now(),
  });
  const sorted = withoutCurrent.sort((a, b) => b.updatedAt - a.updatedAt).slice(0, MAX_SESSIONS);
  writeSessions(sorted);
}

/**
 * Return the stored session summaries, newest first, with expired entries removed.
 */
export function getSessions(): ChatSessionSummary[] {
  return filterExpired(readSessions()).sort((a, b) => b.updatedAt - a.updatedAt);
}

/**
 * Remove a single session summary.
 */
export function deleteSession(sessionId: string): void {
  const sessions = filterExpired(readSessions()).filter((s) => s.id !== sessionId);
  writeSessions(sessions);
}

/**
 * Forget every locally stored conversation reference.
 *
 * Call this on logout and whenever the authenticated identity changes. The
 * conversation ids live in plain localStorage and are shared by every account
 * that uses this browser, so without this a second user logging in on the same
 * machine would reopen the previous user's chat — and the widget would fetch
 * that thread's messages (order numbers, member tier, mileage) from the
 * backend. The backend now refuses cross-account reads, but the client must not
 * keep pointing at somebody else's conversation in the first place.
 */
export function clearAllSessions(): void {
  try {
    localStorage.removeItem(STORAGE_KEY);
    localStorage.removeItem(ACTIVE_SESSION_KEY);
  } catch {
    // Ignore storage errors (private mode / disabled storage).
  }
}

/**
 * Drop an inaccessible conversation and move the widget onto a fresh id.
 *
 * The backend refuses both reads and writes for a session owned by another
 * account (or one created before ownership tracking existed). Staying on that
 * id would leave every later message rejected, so the caller must switch to a
 * new conversation instead of only removing the entry from the list.
 *
 * Returns the replacement id so the caller can update its own state.
 */
export function replaceInaccessibleSession(sessionId: string): string {
  deleteSession(sessionId);
  const replacementId =
    typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  try {
    localStorage.setItem(ACTIVE_SESSION_KEY, replacementId);
  } catch {
    // Ignore storage errors; the in-memory id still keeps the session usable.
  }
  return replacementId;
}
