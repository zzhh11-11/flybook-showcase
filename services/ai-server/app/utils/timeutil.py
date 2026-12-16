"""Canonical time helpers.

The AI service must reason about flight dates in **China Standard Time**, the
same clock the Java backend and MySQL use (``serverTimezone=Asia/Shanghai``).

``datetime.now()`` returns the *container's* local time. The ai-service image
runs on ``Etc/UTC``, so between 00:00 and 08:00 CST a naive ``now()`` is still
on the previous calendar day. That is not cosmetic: flight searches issued with
yesterday's date match only already-departed flights, so the search returns
nothing and the recommendation pipeline reports "backend unavailable" for eight
hours every night. Verified on the live stack: at 00:29 CST the container read
``2026-10-28`` while the backend served ``2026-10-29`` (18 flights) — querying
``2026-10-28`` yielded 0.

Use :func:`now_cst` / :func:`today_cst` instead of bare ``datetime.now()`` /
``date.today()`` for anything that touches flight dates, pricing horizons or
"today"/"tomorrow" resolution.

``app.services.nl_search_service`` grows its own identical helper; it is kept
for backwards compatibility but new code should import from here.
"""

from datetime import date, datetime, timedelta, timezone
from typing import Final

#: China Standard Time (UTC+8). China has observed no DST since 1991, so a
#: fixed offset is exact and avoids depending on tzdata being installed.
CST: Final[timezone] = timezone(timedelta(hours=8), name="Asia/Shanghai")


def now_cst() -> datetime:
    """Current time in China Standard Time (timezone-aware)."""
    return datetime.now(CST)


def today_cst() -> date:
    """Current calendar day in China Standard Time."""
    return now_cst().date()


def today_cst_str() -> str:
    """Current calendar day in China Standard Time as ``YYYY-MM-DD``."""
    return now_cst().strftime("%Y-%m-%d")


def cst_date_str(value: date) -> str:
    """Format a date as ``YYYY-MM-DD`` (kept for symmetry at call sites)."""
    return value.strftime("%Y-%m-%d")


def now_cst_iso() -> str:
    """Current CST wall-clock time as ``YYYY-MM-DDTHH:MM:SS``.

    Used for "last trained / last run" stamps that an admin UI renders verbatim.
    ``time.strftime("%Y-%m-%dT%H:%M:%S")`` reads the *container* clock, and the
    ai-service image runs on ``Etc/UTC`` — so the admin panel showed a timestamp
    eight hours behind the backend, MySQL and the operator's own clock. Verified
    live: a training run at 04:49 CST was stamped ``2026-10-31T20:49:45``.
    """
    return now_cst().strftime("%Y-%m-%dT%H:%M:%S")


def now_cst_str() -> str:
    """Current CST wall-clock time as ``YYYY-MM-DD HH:MM:SS``."""
    return now_cst().strftime("%Y-%m-%d %H:%M:%S")
