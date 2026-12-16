"""
Shared Chinese Public Holiday Utilities
=======================================

Centralised holiday detection for all ML services, replacing the
fragmented hardcoded holiday sets previously scattered across
``ml_schedule_service.py``, ``demand_forecast.py``, and ``rl_scheduler.py``.

Uses the ``chinese-calendar`` library when available; falls back to a
conservatively estimated built-in calendar covering 2024–2027 for
offline / air-gapped deployments.

Usage
-----
    from app.services.holidays import (
        is_holiday,
        is_spring_festival,
        is_national_day,
        is_summer_vacation,
        get_holiday_name,
        is_workday,
    )

    d = date(2026, 2, 17)
    assert is_holiday(d)        # Spring Festival
    assert is_spring_festival(d)
    assert get_holiday_name(d) == "Spring Festival"
"""

from __future__ import annotations

import logging
from datetime import date, timedelta
from typing import Optional

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Try the canonical libraries first
# ---------------------------------------------------------------------------

_chinese_calendar_available = False
_holidays_lib_available = False

try:
    from chinese_calendar import is_holiday as _cc_is_holiday
    from chinese_calendar import is_workday as _cc_is_workday
    from chinese_calendar import get_holiday_detail as _cc_get_detail
    _chinese_calendar_available = True
    logger.info("chinese-calendar is available — using for holiday detection.")
except ImportError:
    logger.debug("chinese-calendar not installed.")

try:
    import holidays as _holidays_lib
    _cn_holidays = _holidays_lib.country_holidays("CN", years=range(2024, 2028))
    _holidays_lib_available = True
    logger.info("holidays library is available — using for holiday detection.")
except ImportError:
    logger.debug("holidays library not installed.")


# ---------------------------------------------------------------------------
# Built-in fallback: approximate Chinese public holiday calendar
#
# Lunar-based holidays (Spring Festival, Dragon Boat, Mid-Autumn) are
# approximate ±1 day.  The fallback is intentionally conservative and
# covers 2024–2027 to avoid silent degradation after the current year.
# ---------------------------------------------------------------------------

def _build_fallback_calendar() -> dict[date, str]:
    """Build an approximate Chinese holiday calendar for 2024–2027.

    Returns a mapping of ``date → holiday_name``.
    """
    cal: dict[date, str] = {}

    # ── Spring Festival (lunar New Year, ~7-10 day window) ──────────
    # Dates sourced from published State Council schedules; approximate.
    _spring_festival_ranges: dict[int, list[tuple[int, int]]] = {
        2024: [(2, 10), (2, 11), (2, 12), (2, 13), (2, 14), (2, 15), (2, 16), (2, 17)],
        2025: [(1, 28), (1, 29), (1, 30), (1, 31), (2, 1), (2, 2), (2, 3), (2, 4)],
        2026: [(2, 14), (2, 15), (2, 16), (2, 17), (2, 18), (2, 19), (2, 20), (2, 21),
               (2, 22), (2, 23)],
        2027: [(2, 6),  (2, 7),  (2, 8),  (2, 9),  (2, 10), (2, 11), (2, 12), (2, 13),
               (2, 14)],
    }

    for year, days in _spring_festival_ranges.items():
        for m, d in days:
            try:
                cal[date(year, m, d)] = "Spring Festival"
            except ValueError:
                pass

    # ── New Year (Jan 1 ± adjacent weekend) ──────────────────────────
    for year in range(2024, 2028):
        try:
            cal[date(year, 1, 1)] = "New Year"
        except ValueError:
            pass

    # ── Qingming (Apr 4–6 window) ────────────────────────────────────
    for year in range(2024, 2028):
        for d in (4, 5, 6):
            try:
                cal[date(year, 4, d)] = "Qingming"
            except ValueError:
                pass

    # ── Labour Day (May 1–5) ─────────────────────────────────────────
    for year in range(2024, 2028):
        for d in range(1, 6):
            try:
                cal[date(year, 5, d)] = "Labour Day"
            except ValueError:
                pass

    # ── Dragon Boat Festival (lunar May 5, approx) ───────────────────
    _dragon_boat: dict[int, list[tuple[int, int]]] = {
        2024: [(6, 8), (6, 9), (6, 10)],
        2025: [(5, 31), (6, 1), (6, 2)],
        2026: [(6, 19), (6, 20), (6, 21)],
        2027: [(6, 8), (6, 9), (6, 10)],
    }
    for year, days in _dragon_boat.items():
        for m, d in days:
            try:
                cal[date(year, m, d)] = "Dragon Boat"
            except ValueError:
                pass

    # ── Mid-Autumn Festival (lunar Aug 15, approx) ───────────────────
    _mid_autumn: dict[int, list[tuple[int, int]]] = {
        2024: [(9, 15), (9, 16), (9, 17)],
        2025: [(10, 6), (10, 7), (10, 8)],
        2026: [(9, 25), (9, 26), (9, 27)],
        2027: [(9, 14), (9, 15), (9, 16)],
    }
    for year, days in _mid_autumn.items():
        for m, d in days:
            try:
                cal[date(year, m, d)] = "Mid-Autumn"
            except ValueError:
                pass

    # ── National Day (Oct 1–7) ───────────────────────────────────────
    for year in range(2024, 2028):
        for d in range(1, 8):
            try:
                cal[date(year, 10, d)] = "National Day"
            except ValueError:
                pass

    return cal


_FALLBACK_CALENDAR: dict[date, str] = _build_fallback_calendar()


# ---------------------------------------------------------------------------
# Public API
# ---------------------------------------------------------------------------

def is_holiday(d: date) -> bool:
    """Return True if *d* is a Chinese public holiday.

    Uses ``chinese-calendar``, ``holidays``, or a built-in fallback
    covering 2024–2027.
    """
    if _chinese_calendar_available:
        try:
            return bool(_cc_is_holiday(d))
        except Exception:
            pass
    if _holidays_lib_available:
        try:
            return d in _cn_holidays
        except Exception:
            pass
    return d in _FALLBACK_CALENDAR


def is_workday(d: date) -> bool:
    """Return True if *d* is a working day (not weekend, not holiday).

    Some holidays involve compensatory working weekends — this function
    accounts for that when using ``chinese-calendar``.
    """
    if _chinese_calendar_available:
        try:
            return bool(_cc_is_workday(d))
        except Exception:
            pass
    # Fallback: weekday + not a holiday
    if d in _FALLBACK_CALENDAR:
        return False
    return d.weekday() < 5  # Mon=0 .. Fri=4


def is_spring_festival(d: date) -> bool:
    """Return True if *d* falls within a Spring Festival holiday window."""
    if _chinese_calendar_available:
        try:
            _name = _cc_get_detail(d)
            if _name and isinstance(_name, (list, tuple)):
                return any("spring" in str(n).lower() or "春节" in str(n) for n in _name)
        except Exception:
            pass
    name = _FALLBACK_CALENDAR.get(d)
    return name == "Spring Festival"


def is_national_day(d: date) -> bool:
    """Return True if *d* falls within the National Day holiday (Oct 1–7)."""
    name = get_holiday_name(d)
    if name == "National Day":
        return True
    return d.month == 10 and 1 <= d.day <= 7


def is_summer_vacation(d: date) -> bool:
    """Return True if *d* is in the summer peak travel period (Jul–Aug)."""
    return d.month in (7, 8)


def get_holiday_name(d: date) -> Optional[str]:
    """Return the holiday name for *d*, or None if it's not a holiday."""
    if _chinese_calendar_available:
        try:
            detail = _cc_get_detail(d)
            if detail and isinstance(detail, (list, tuple)) and len(detail) > 0:
                names = [str(n) for n in detail if n]
                return " / ".join(names)
        except Exception:
            pass
    if _holidays_lib_available:
        try:
            return _cn_holidays.get(d)
        except Exception:
            pass
    return _FALLBACK_CALENDAR.get(d)


def get_holiday_dates_between(start: date, end: date) -> list[date]:
    """Return all public holidays in the inclusive range [start, end]."""
    result: list[date] = []
    delta = (end - start).days
    if delta < 0:
        return result
    for i in range(delta + 1):
        d = start + timedelta(days=i)
        if is_holiday(d):
            result.append(d)
    return result


def get_holiday_window(d: date, days_before: int = 1, days_after: int = 1) -> set[date]:
    """Return a set of dates around *d* if *d* is a holiday (inclusive).

    Useful as a Prophet regressor window.
    """
    window: set[date] = set()
    for offset in range(-days_before, days_after + 1):
        candidate = d + timedelta(days=offset)
        if is_holiday(candidate):
            window.add(candidate)
    return window
