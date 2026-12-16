import { useCallback, useEffect, useRef, useState } from 'react';
import { logger } from '../utils/logger';

export type RefreshStatus = 'idle' | 'fetching' | 'success' | 'error';

export interface UseAutoRefreshOptions {
  /** Interval in milliseconds between refreshes. Defaults to 30000 (30s). */
  intervalMs?: number;
  /** Whether auto-refresh is enabled. Defaults to true. */
  enabled?: boolean;
  /** Whether to fetch immediately on mount/enable. Defaults to true. */
  immediate?: boolean;
  /** Stop auto-refresh when document is hidden. Defaults to true. */
  pauseOnHidden?: boolean;
  /** Callback fired on each successful fetch. */
  onSuccess?: (data: unknown) => void;
  /** Callback fired on each failed fetch. */
  onError?: (error: unknown) => void;
}

export interface UseAutoRefreshReturn<T> {
  data: T | null;
  loading: boolean;
  status: RefreshStatus;
  lastUpdate: number | null;
  error: unknown;
  /** Trigger a manual refresh. */
  refresh: () => Promise<void>;
  /** Resume auto-refresh (sets enabled = true). */
  resume: () => void;
  /** Pause auto-refresh (sets enabled = false). */
  pause: () => void;
  /** Whether auto-refresh is currently enabled. */
  enabled: boolean;
  setEnabled: (enabled: boolean) => void;
}

/**
 * Hook that runs an async fetcher on a fixed interval with smart pausing.
 *
 * Pauses while the document is hidden (configurable), cleans up on unmount,
 * and exposes helpers to pause/resume the loop and force a manual refresh.
 */
export function useAutoRefresh<T = unknown>(
  fetcher: () => Promise<T>,
  options: UseAutoRefreshOptions = {},
): UseAutoRefreshReturn<T> {
  const {
    intervalMs = 30000,
    enabled: enabledProp = true,
    immediate = true,
    pauseOnHidden = true,
    onSuccess,
    onError,
  } = options;

  const [data, setData] = useState<T | null>(null);
  const [loading, setLoading] = useState<boolean>(immediate);
  const [status, setStatus] = useState<RefreshStatus>('idle');
  const [lastUpdate, setLastUpdate] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [enabled, setEnabled] = useState<boolean>(enabledProp);

  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const inFlightRef = useRef<boolean>(false);
  const onSuccessRef = useRef(onSuccess);
  const onErrorRef = useRef(onError);
  onSuccessRef.current = onSuccess;
  onErrorRef.current = onError;
  const enabledRef = useRef(enabled);
  enabledRef.current = enabled;

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const runFetch = useCallback(async () => {
    if (inFlightRef.current) return;
    if (pauseOnHidden && typeof document !== 'undefined' && document.hidden) return;
    inFlightRef.current = true;
    setLoading(true);
    setStatus('fetching');
    try {
      const result = await fetcherRef.current();
      setData(result);
      setError(null);
      setStatus('success');
      setLastUpdate(Date.now());
      onSuccessRef.current?.(result);
    } catch (err) {
      setError(err);
      setStatus('error');
      logger.warn('useAutoRefresh fetch failed', { error: err instanceof Error ? err.message : String(err) });
      onErrorRef.current?.(err);
    } finally {
      inFlightRef.current = false;
      setLoading(false);
    }
  }, [pauseOnHidden]);

  const scheduleNext = useCallback(() => {
    clearTimer();
    if (!enabledRef.current) return;
    timerRef.current = setTimeout(() => {
      timerRef.current = null;
      runFetch().finally(scheduleNext);
    }, intervalMs);
  }, [clearTimer, intervalMs, runFetch]);

  const refresh = useCallback(async () => {
    await runFetch();
  }, [runFetch]);

  const pause = useCallback(() => setEnabled(false), []);
  const resume = useCallback(() => setEnabled(true), []);

  // Initial fetch and timer when enabled changes
  useEffect(() => {
    if (!enabled) {
      clearTimer();
      return;
    }
    if (immediate) {
      runFetch();
    }
    scheduleNext();
    return clearTimer;
  }, [enabled, immediate, runFetch, scheduleNext, clearTimer]);

  // Pause when document is hidden; refresh immediately when it becomes visible
  useEffect(() => {
    if (!pauseOnHidden || typeof document === 'undefined') return;
    const handleVisibility = () => {
      if (document.hidden) {
        clearTimer();
      } else if (enabledRef.current) {
        runFetch();
        scheduleNext();
      }
    };
    document.addEventListener('visibilitychange', handleVisibility);
    return () => document.removeEventListener('visibilitychange', handleVisibility);
  }, [pauseOnHidden, runFetch, scheduleNext, clearTimer]);

  return {
    data,
    loading,
    status,
    lastUpdate,
    error,
    refresh,
    pause,
    resume,
    enabled,
    setEnabled,
  };
}

export default useAutoRefresh;
