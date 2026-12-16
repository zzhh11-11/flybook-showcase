import { useEffect, useRef, useState } from 'react';

export type ChangeDirection = 'up' | 'down' | 'same';

export interface UseValueChangeOptions {
  /** Direction considered "good" for the value (used to color the change indicator). */
  /** Defaults to 'up'. */
  betterDirection?: 'up' | 'down';
  /** Animation duration in ms. */
  durationMs?: number;
}

export interface UseValueChangeReturn {
  previous: number | null;
  direction: ChangeDirection;
  delta: number;
  /** Whether the most recent change is "good" (per betterDirection). */
  isPositive: boolean;
  /** A monotonically increasing counter that ticks on each change. Useful for keying. */
  changeId: number;
}

/**
 * Tracks how a numeric value changes over time, with a small grace window
 * to avoid flashing on tiny rounding differences.
 */
export function useValueChange(
  value: number,
  options: UseValueChangeOptions = {},
): UseValueChangeReturn {
  const { betterDirection = 'up', durationMs = 600 } = options;
  const previousRef = useRef<number | null>(null);
  const [previous, setPrevious] = useState<number | null>(null);
  const [changeId, setChangeId] = useState<number>(0);
  const [direction, setDirection] = useState<ChangeDirection>('same');
  const [delta, setDelta] = useState<number>(0);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    const prev = previousRef.current;
    if (prev === null) {
      previousRef.current = value;
      return;
    }
    if (prev === value) return;
    const diff = value - prev;
    setPrevious(prev);
    setDelta(diff);
    setDirection(diff > 0 ? 'up' : 'down');
    setChangeId(id => id + 1);
    previousRef.current = value;
    if (timerRef.current) clearTimeout(timerRef.current);
    timerRef.current = setTimeout(() => {
      setDirection('same');
      setDelta(0);
    }, durationMs);
    return () => {
      if (timerRef.current) clearTimeout(timerRef.current);
    };
  }, [value, durationMs]);

  const isPositive =
    direction === 'same'
      ? true
      : betterDirection === 'up'
      ? direction === 'up'
      : direction === 'down';

  return { previous, direction, delta, isPositive, changeId };
}

export default useValueChange;
