"""Regression tests for the CST time helpers.

Why this file exists
--------------------
The ai-service container runs on UTC while the backend, MySQL and the product
itself run on China Standard Time. Between 00:00 and 08:00 CST the container's
naive ``datetime.now()`` is still on the *previous* calendar day, so flight
searches used yesterday's date. ``/api/flights/search`` matches flights by
calendar day, so every search returned zero results and the recommendation
pipeline reported "backend flight search is unavailable" for eight hours each
night. Observed live: at 00:29 CST the container read ``2026-10-28`` while the
backend successfully served ``2026-10-29`` (18 flights), and querying
``2026-10-28`` returned 0.

These tests pin the helpers down so the naive calls cannot creep back in.
"""

from datetime import date, timedelta, timezone

import pytest

from app.utils.timeutil import (
    CST,
    cst_date_str,
    now_cst,
    now_cst_iso,
    now_cst_str,
    today_cst,
    today_cst_str,
)

#: Tests assert a fixed offset rather than a name, because the image may or may
#: not ship tzdata; ``timezone(timedelta(hours=8))`` never depends on it.
CST_OFFSET = timedelta(hours=8)


class TestCstOffset:
    def test_cst_is_utc_plus_eight(self):
        assert CST.utcoffset(None) == CST_OFFSET

    def test_now_cst_is_timezone_aware(self):
        moment = now_cst()
        assert moment.tzinfo is not None
        assert moment.utcoffset() == CST_OFFSET

    def test_now_cst_does_not_depend_on_container_clock_zone(self):
        """``now_cst()`` must be the same instant regardless of the host TZ.

        A naive ``datetime.now()`` would fail this: it returns the container's
        wall clock, which is UTC in production and therefore 8 hours behind.
        """
        from datetime import datetime

        # Compare the absolute instant, not the wall-clock reading.
        from_cst = now_cst().astimezone(timezone.utc)
        from_utc = datetime.now(timezone.utc)
        assert abs((from_cst - from_utc).total_seconds()) < 5


class TestTodayHelpers:
    def test_today_cst_matches_now_cst_date(self):
        assert today_cst() == now_cst().date()

    def test_today_cst_str_is_iso_formatted(self):
        value = today_cst_str()
        assert len(value) == 10
        assert value[4] == "-" and value[7] == "-"
        # Round-trips through the same parser the backend validates with.
        assert date.fromisoformat(value) == today_cst()

    def test_cst_date_str_formats_any_date(self):
        assert cst_date_str(date(2026, 1, 5)) == "2026-01-05"


class TestMidnightBoundary:
    """The bug window: 00:00-08:00 CST, when UTC is still on the previous day."""

    @pytest.mark.parametrize(
        "utc_hour, expected_day_offset",
        [
            # 16:00 UTC == 00:00 CST next day, the classic off-by-one.
            (16, 1),
            # 23:30 UTC == 07:30 CST next day, still inside the window.
            (23, 1),
            # 00:00 UTC == 08:00 CST same day, window has closed.
            (0, 0),
            # 15:59 UTC == 23:59 CST same day, just before the window.
            (15, 0),
        ],
    )
    def test_cst_day_can_differ_from_utc_day(self, utc_hour, expected_day_offset):
        from datetime import datetime

        base = datetime(2026, 10, 28, tzinfo=timezone.utc).replace(hour=utc_hour)
        cst_moment = base.astimezone(CST)
        offset = (cst_moment.date() - base.date()).days
        assert offset == expected_day_offset

    def test_naive_utc_clock_would_pick_the_wrong_day(self, monkeypatch):
        """Pin the actual failure: a UTC container says "yesterday" tonight.

        We cannot move the real clock, so we simulate the container running on
        UTC by freezing ``datetime.now()`` to 16:30 UTC (== 00:30 CST).
        """

        class _FrozenDatetime:
            @staticmethod
            def now(tz=None):
                from datetime import datetime

                instant = datetime(2026, 10, 28, 16, 30, tzinfo=timezone.utc)
                return instant if tz is None else instant.astimezone(tz)

        import app.utils.timeutil as timeutil

        monkeypatch.setattr(timeutil, "datetime", _FrozenDatetime)
        # Safe: this is exactly the bug — the naive call reports 2026-10-28 ...
        assert _FrozenDatetime.now().date() == date(2026, 10, 28)
        # ... while the CST helper correctly reports 2026-10-29.
        assert timeutil.now_cst().date() == date(2026, 10, 29)


class TestCallSitesUseCst:
    """Guard the modules that regressed: they must not call naive ``now()``."""

    @pytest.mark.parametrize(
        "module_name",
        [
            "app.services.recommend_service",
            "app.services.flight_search",
            "app.services.pricing",
            "app.routers.flight",
            "app.routers.pricing_router",
            "app.agents.registry",
        ],
    )
    def test_module_imports_a_cst_helper(self, module_name):
        import importlib

        module = importlib.import_module(module_name)
        source = open(module.__file__, encoding="utf-8").read()
        assert "timeutil" in source, f"{module_name} must use app.utils.timeutil"

    def test_recommend_service_uses_cst_today(self, monkeypatch):
        """``_get_flight_pool`` must query the CST date, not the UTC one.

        The pool now tries today first and may fall forward to the next day when
        every flight for today has already departed (see ``_POOL_LOOKAHEAD_DAYS``),
        so the contract is: the first query must be today-in-CST, and every queried
        date must be one of the look-ahead dates — never yesterday.
        """
        import app.services.recommend_service as rs

        captured = {}

        def _fake_backend_get(path, params=None):
            captured.setdefault("dates", []).append((params or {}).get("date"))
            return None

        monkeypatch.setattr(rs, "_backend_get", _fake_backend_get)
        monkeypatch.setattr(rs, "_flight_pool_cache", {"pool": [], "fetched_at": 0.0, "key": ""})
        monkeypatch.setattr(rs, "_FLIGHT_POOL_TTL_SECONDS", 0.0)

        rs._get_flight_pool()

        dates = captured.get("dates") or []
        assert dates, "the pool must query the backend"
        assert dates[0] == today_cst_str(), dates
        assert set(dates) <= set(rs._pool_dates()), dates
        # Never the UTC-previous day (the bug this helper exists to prevent).
        assert today_cst_str() in set(dates), dates


class TestTimestampHelpers:
    """Admin-facing stamps must be CST, not the container clock.

    ``time.strftime("%Y-%m-%dT%H:%M:%S")`` reads the container wall clock, and
    the ai-service image runs on ``Etc/UTC``. The admin panel renders the value
    verbatim (``dayjs(last_trained).format('MM-DD HH:mm')``), and ``dayjs``
    parses a zone-less datetime string as *browser-local* time — so a UTC stamp
    appeared eight hours in the past. Observed live: a run at 04:49 CST was
    stamped ``2026-10-31T20:49:45``.
    """

    def test_iso_stamp_matches_cst_wall_clock(self):
        stamp = now_cst_iso()
        assert stamp == now_cst().strftime("%Y-%m-%dT%H:%M:%S")
        assert len(stamp) == 19
        assert stamp[10] == "T"

    def test_space_separated_stamp_matches_cst_wall_clock(self):
        stamp = now_cst_str()
        assert stamp == now_cst().strftime("%Y-%m-%d %H:%M:%S")
        assert len(stamp) == 19
        assert stamp[10] == " "

    def test_iso_stamp_is_parseable(self):
        """``dayjs`` must accept it; an unparseable value renders as '-'."""
        from datetime import datetime

        parsed = datetime.strptime(now_cst_iso(), "%Y-%m-%dT%H:%M:%S")
        assert parsed.year >= 2024

    @pytest.mark.parametrize(
        "module_name",
        [
            "app.routers.optimize",
            "app.routers.ml",
            "app.main",
        ],
    )
    def test_modules_do_not_use_naive_strftime(self, module_name):
        """A bare ``time.strftime`` stamp is the container clock — banned."""
        import importlib

        module = importlib.import_module(module_name)
        source = open(module.__file__, encoding="utf-8").read()
        assert "time.strftime" not in source, (
            f"{module_name} must use app.utils.timeutil for timestamps"
        )
