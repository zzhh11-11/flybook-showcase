import { describe, it, expect } from 'vitest';
import dayjs, { type Dayjs } from 'dayjs';
import {
  BOOKING_WINDOW_DAYS,
  MAX_ADVANCE_BOOKING_DAYS,
  PRICE_CALENDAR_DAYS,
  bookingWindowEnd,
  disabledOutsideBookingWindow,
  clampToBookingWindow,
} from '../bookingWindow';

describe('bookingWindow', () => {
  const today = dayjs().startOf('day');
  const fmt = (d: Dayjs) => d.format('YYYY-MM-DD');

  it('matches the backend days-ahead of 7 (today .. today+6)', () => {
    expect(BOOKING_WINDOW_DAYS).toBe(7);
    expect(MAX_ADVANCE_BOOKING_DAYS).toBe(6);
  });

  it('asks the price calendar for exactly the bookable window', () => {
    // Backend returns today..today+days inclusive → days+1 cells.
    expect(PRICE_CALENDAR_DAYS).toBe(MAX_ADVANCE_BOOKING_DAYS);
    expect(PRICE_CALENDAR_DAYS + 1).toBe(BOOKING_WINDOW_DAYS);
  });

  it('bookingWindowEnd is today + MAX_ADVANCE_BOOKING_DAYS', () => {
    expect(fmt(bookingWindowEnd())).toBe(fmt(today.add(MAX_ADVANCE_BOOKING_DAYS, 'day')));
  });

  it('bookingWindowEnd accepts a custom base day', () => {
    const base = today.add(3, 'day');
    expect(fmt(bookingWindowEnd(base))).toBe(fmt(base.add(MAX_ADVANCE_BOOKING_DAYS, 'day')));
  });

  describe('disabledOutsideBookingWindow', () => {
    it('does not disable an empty value', () => {
      expect(disabledOutsideBookingWindow(null)).toBe(false);
      expect(disabledOutsideBookingWindow(undefined)).toBe(false);
    });

    it('disables past dates', () => {
      expect(disabledOutsideBookingWindow(today.subtract(1, 'day'))).toBe(true);
    });

    it('allows today and the last day of the window', () => {
      expect(disabledOutsideBookingWindow(today)).toBe(false);
      expect(disabledOutsideBookingWindow(today.add(MAX_ADVANCE_BOOKING_DAYS, 'day'))).toBe(false);
    });

    it('disables dates past the window', () => {
      expect(disabledOutsideBookingWindow(today.add(MAX_ADVANCE_BOOKING_DAYS + 1, 'day'))).toBe(true);
    });

    it('honours a custom base day', () => {
      const base = today.add(2, 'day');
      expect(disabledOutsideBookingWindow(base.subtract(1, 'day'), base)).toBe(true);
      expect(disabledOutsideBookingWindow(base.add(MAX_ADVANCE_BOOKING_DAYS, 'day'), base)).toBe(false);
    });
  });

  describe('clampToBookingWindow', () => {
    it('keeps a date inside the window unchanged', () => {
      expect(clampToBookingWindow(fmt(today.add(3, 'day')))).toBe(fmt(today.add(3, 'day')));
    });

    it('clamps past dates up to today', () => {
      expect(clampToBookingWindow(fmt(today.subtract(10, 'day')))).toBe(fmt(today));
    });

    it('clamps far-future dates down to the window end', () => {
      expect(clampToBookingWindow(fmt(today.add(30, 'day')))).toBe(
        fmt(today.add(MAX_ADVANCE_BOOKING_DAYS, 'day'))
      );
    });

    it('falls back to tomorrow for missing or invalid values', () => {
      const tomorrow = fmt(today.add(1, 'day'));
      expect(clampToBookingWindow(undefined)).toBe(tomorrow);
      expect(clampToBookingWindow(null)).toBe(tomorrow);
      expect(clampToBookingWindow('not-a-date')).toBe(tomorrow);
    });

    it('accepts Date objects', () => {
      expect(clampToBookingWindow(new Date())).toBe(fmt(today));
    });
  });
});
