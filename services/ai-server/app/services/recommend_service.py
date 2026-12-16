"""
Recommendation Engine Core — heuristic rule-based personalised flight recommendations.

Provides three main capabilities:
1. recommend_by_preference(user_id)  — personalised flight recommendations
2. predict_price(flight_id)          — price trend analysis + buy/hold suggestion
3. predict_on_time_rate(flight_id)   — delay risk estimation

The engine uses heuristic rules (no real ML).  When an LLM is available it is used to
generate natural-language recommendation reasons; otherwise a template fallback is used.

All user/flight/airline data is fetched live from the Java backend at
``settings.backend_url`` (BACKEND_URL, default http://flight-backend:8082)
— no mock or placeholder data is used.
"""

import json
import logging
import random
import threading
import time
from datetime import timedelta
from typing import Any, Optional

import httpx

from app.config import settings
from app.utils.timeutil import now_cst
logger = logging.getLogger(__name__)


class RecommendationUnavailable(Exception):
    """Raised when the backend data sources required for recommendations are unavailable."""
    pass


# ──────────────────────────────────────────────────────────────────────────────
# Backend HTTP client (sync — copied from registry.py to avoid circular import)
# ──────────────────────────────────────────────────────────────────────────────

_BACKEND_BASE = settings.backend_url.rstrip("/")
_HTTP_TIMEOUT = 10.0  # seconds

# One pooled client for the whole process. Building an ``httpx.Client`` costs
# ~150ms (fresh SSL context + transport setup) and the flight-pool fetch issues
# one GET per popular route, so per-call clients added ~2.6s to a cold
# ``/for-you``. A single long-lived client also reuses keep-alive connections to
# the backend. ``httpx.Client`` is safe to share across threads, which is how
# FastAPI's sync endpoints run.
_client_lock = threading.Lock()
_client: Optional[httpx.Client] = None


def _http_client() -> httpx.Client:
    global _client
    if _client is None:
        with _client_lock:
            if _client is None:
                _client = httpx.Client(
                    timeout=_HTTP_TIMEOUT,
                    limits=httpx.Limits(
                        max_connections=20, max_keepalive_connections=10
                    ),
                )
    return _client


def _close_http_client() -> None:
    """Release the pooled client (used on shutdown and by tests)."""
    global _client
    with _client_lock:
        client, _client = _client, None
    if client is not None:
        try:
            client.close()
        except Exception:  # pragma: no cover - best-effort cleanup
            pass


def _backend_get(path: str, params: Optional[dict[str, Any]] = None) -> Optional[dict[str, Any]]:
    """Synchronous GET to the Java backend, forwarding the caller's JWT.

    The backend default-denies ``/api/**`` (``SecurityConfig``) and resolves the
    user from the JWT — it does **not** honour a ``?userId=`` query parameter.
    Without the caller's token every user-scoped call (``/api/orders``,
    ``/api/user/member``) returns 401, which previously made the whole
    recommendation pipeline fall back to placeholder values.
    """
    from app.agents.user_context import auth_headers

    headers = auth_headers()
    try:
        resp = _http_client().get(
            f"{_BACKEND_BASE}{path}", params=params, headers=headers
        )
        if resp.is_success:
            return resp.json()
        logger.warning("Backend GET %s returned %s", path, resp.status_code)
    except Exception as exc:
        logger.warning("Backend GET %s failed: %s", path, exc)
    return None


def _extract_data(resp: Optional[dict[str, Any]]) -> Optional[Any]:
    """Extract the 'data' field from a standard backend response.

    Handles responses of the shape ``{"code": 200, "data": ...}`` and returns
    ``None`` when the business code is non-200 or the payload is missing.
    """
    if not resp or not isinstance(resp, dict):
        return None
    code = resp.get("code")
    if code is not None and code != 200:
        return None
    return resp.get("data")


def _extract_list(data: Any) -> list:
    """Normalize backend data into a list, handling pagination wrappers.

    Supports both pagination shapes the backend actually returns:
      - ``com.baomidou...Page`` (orders): ``{"records": [...], "total": N}``
      - ``PageResult`` (flight search): ``{"content": [...], "total": N}``
      - Plain list: ``[...]``
      - Common wrapper keys: ``list`` / ``items`` / ``orders`` / ``flights``
    """
    if data is None:
        return []
    if isinstance(data, list):
        return data
    if isinstance(data, dict):
        for key in ("records", "content", "list", "items", "orders", "flights"):
            val = data.get(key)
            if isinstance(val, list):
                return val
    return []


# ──────────────────────────────────────────────────────────────────────────────
# Airport code → city name mapping (business knowledge, not mock data)
# ──────────────────────────────────────────────────────────────────────────────

_AIRPORT_CITY_MAP: dict[str, str] = {
    "PEK": "北京",
    "PKX": "北京",
    "SHA": "上海",
    "PVG": "上海",
    "CAN": "广州",
    "CTU": "成都",
    "TFU": "成都",
    "SYX": "三亚",
    "DLC": "大连",
    "TAO": "青岛",
    "SZX": "深圳",
    "KMG": "昆明",
    "HGH": "杭州",
    "HAK": "海口",
    "XMN": "厦门",
    "KWE": "贵阳",
    "HRB": "哈尔滨",
    "WUH": "武汉",
    "XIY": "西安",
    "CKG": "重庆",
    "URC": "乌鲁木齐",
    "NKG": "南京",
    "SHE": "沈阳",
    "TSN": "天津",
    "CGO": "郑州",
    "CSX": "长沙",
    "LHW": "兰州",
    "HET": "呼和浩特",
    "NGB": "宁波",
    "TNA": "济南",
    "SWA": "揭阳",
    "LJG": "丽江",
    "JHG": "西双版纳",
    "DNH": "敦煌",
    "LXA": "拉萨",
}

# Popular routes used to seed the flight pool (covers major Chinese corridors)
_POPULAR_ROUTES: list[dict[str, str]] = [
    {"from": "PEK", "to": "SHA"},
    {"from": "PEK", "to": "CAN"},
    {"from": "PEK", "to": "CTU"},
    {"from": "PEK", "to": "SYX"},
    {"from": "PEK", "to": "KMG"},
    {"from": "PEK", "to": "HGH"},
    {"from": "PEK", "to": "DLC"},
    {"from": "PEK", "to": "TAO"},
    {"from": "SHA", "to": "SYX"},
    {"from": "SHA", "to": "DLC"},
    {"from": "CAN", "to": "SYX"},
    {"from": "CAN", "to": "PEK"},
    {"from": "CTU", "to": "PEK"},
    {"from": "SZX", "to": "PEK"},
    {"from": "SYX", "to": "PEK"},
]


# ──────────────────────────────────────────────────────────────────────────────
# Backend data accessors (replace former mock data)
# ──────────────────────────────────────────────────────────────────────────────

def _take_hhmm(time_str: str) -> str:
    """Extract HH:MM from an ISO time/datetime string. Falls back to input[:5]."""
    if not time_str:
        return "00:00"
    if "T" in time_str:
        time_part = time_str.split("T")[1]
    elif " " in time_str:
        time_part = time_str.split(" ")[1]
    else:
        time_part = time_str
    parts = time_part.split(":")
    if len(parts) >= 2:
        return f"{parts[0]}:{parts[1]}"
    return time_part[:5] if len(time_part) >= 5 else time_part


def _first_present(source: dict, *keys: str) -> Any:
    """Return the first key whose value is not ``None``/``""``."""
    for key in keys:
        if key in source:
            value = source[key]
            if value is not None and value != "":
                return value
    return None


# Cabin class names arrive localised from the backend ("经济舱") and in English
# from the search API; normalise both to the engine's three canonical buckets.
_CABIN_ALIASES: dict[str, str] = {
    "economy": "economy", "coach": "economy", "经济舱": "economy", "经济": "economy",
    "business": "business", "商务舱": "business", "商务": "business",
    "first": "first", "头等舱": "first", "头等": "first",
}


def _normalize_cabin(value: Any) -> str:
    """Map a backend cabin label to ``economy`` / ``business`` / ``first``."""
    if value is None:
        return "economy"
    key = str(value).strip().lower()
    if not key:
        return "economy"
    return _CABIN_ALIASES.get(key, key)


def _get_user_orders(user_id: str = "") -> list[dict]:
    """从后端获取用户真实订单，解析为偏好画像格式。

    The backend resolves the account from the caller's JWT
    (``OrderController#myOrders`` calls ``getCurrentUserId()``) and **ignores**
    any ``?userId=`` query parameter, so no such parameter is sent. Field names
    are the real ``OrderVO`` ones (``departureAirportCode`` / ``cabinClassName``
    / ``price`` / ``createdAt``); the older snake_case guesses are kept only as
    backwards-compatible fallbacks.

    Returns a list of dicts shaped as::
        [{"route": "PEK→SHA", "count": N, "cabin": "economy",
          "avg_price": M, "last_date": "YYYY-MM-DD"}, ...]
    Returns ``[]`` when the backend is unreachable or the user has no orders.
    """
    resp = _backend_get("/api/orders", params={"page": 1, "size": 100})
    data = _extract_data(resp)
    raw_orders = _extract_list(data)

    if not raw_orders:
        return []

    # Aggregate orders by route
    route_buckets: dict[str, dict[str, Any]] = {}
    for o in raw_orders:
        if not isinstance(o, dict):
            continue
        dep_code = _first_present(
            o, "departureAirportCode", "depCode", "dep_code", "departureCode"
        )
        arr_code = _first_present(
            o, "arrivalAirportCode", "arrCode", "arr_code", "arrivalCode"
        )
        if not dep_code or not arr_code:
            continue
        route = f"{dep_code}→{arr_code}"
        cabin = _normalize_cabin(
            _first_present(o, "cabinClassName", "cabin", "cabin_class")
        )
        amount = _first_present(o, "price", "totalAmount", "total_amount")
        if not amount:
            amount = _first_present(o, "originalPrice", "original_price") or 0
        try:
            total_amount = float(amount or 0)
        except (TypeError, ValueError):
            total_amount = 0.0
        create_time = (
            _first_present(o, "createdAt", "createTime", "create_time")
            or _first_present(o, "departureTime", "departure_time")
            or ""
        )

        bucket = route_buckets.get(route)
        if bucket is None:
            bucket = {
                "route": route,
                "count": 0,
                "cabin": cabin,
                "_prices": [],
                "_latest_time": "",
            }
            route_buckets[route] = bucket
        bucket["count"] += 1
        bucket["_prices"].append(total_amount)
        # Track the latest createTime for last_date and cabin preference
        if create_time and create_time > bucket["_latest_time"]:
            bucket["_latest_time"] = create_time
            bucket["cabin"] = cabin  # cabin from the most recent order

    result: list[dict] = []
    for bucket in route_buckets.values():
        prices = bucket["_prices"]
        avg_price = sum(prices) / len(prices) if prices else 0
        last_date = bucket["_latest_time"][:10] if bucket["_latest_time"] else ""
        result.append({
            "route": bucket["route"],
            "count": bucket["count"],
            "cabin": bucket["cabin"],
            "avg_price": round(avg_price, 2),
            "last_date": last_date,
        })

    return result


def _get_member_level(user_id: str = "") -> str:
    """从后端获取用户真实会员等级。失败返回 'bronze'。

    Uses the real endpoint ``GET /api/user/member``
    (``UserController#getMemberInfo``), which resolves the account from the JWT
    and returns ``memberLevel`` in upper case (``BRONZE`` / ``SILVER`` /
    ``GOLD`` / ``PLATINUM``). The former ``/api/members/{id}`` route does not
    exist on the backend at all — it always answered ``code=404``.
    """
    resp = _backend_get("/api/user/member")
    data = _extract_data(resp)
    if data is None or not isinstance(data, dict):
        logger.warning("Member level lookup failed for user %s, defaulting to 'bronze'", user_id)
        return "bronze"
    level = _first_present(data, "memberLevel", "member_level", "level")
    if not level:
        logger.warning("Member level missing for user %s, defaulting to 'bronze'", user_id)
        return "bronze"
    return str(level).strip().lower()


def _normalise_flight(
    f: Any, default_from: str = "", default_to: str = ""
) -> Optional[dict]:
    """Convert a backend ``FlightVO`` into the snake_case shape the engine uses.

    Field names come from ``services/api-server/flight-common/src/main/java/
    com/flight/dto/response/FlightVO.java``. The legacy snake_case aliases are
    still accepted first-class so old fixtures keep working, but the camelCase
    names are what the backend actually returns.

    Returns ``None`` when the payload has no usable identifier.
    """
    if not isinstance(f, dict):
        return None

    flight_id = (
        f.get("id") or f.get("flightId") or f.get("flight_id") or f.get("flightNo")
    )
    if not flight_id:
        return None
    flight_id = str(flight_id)

    dep_code = (
        _first_present(f, "departureAirportCode", "depCode", "dep_code", "fromCode")
        or default_from
    )
    arr_code = (
        _first_present(f, "arrivalAirportCode", "arrCode", "arr_code", "toCode")
        or default_to
    )

    from_city = (
        _first_present(f, "departureCity", "depCity", "from_city")
        or _AIRPORT_CITY_MAP.get(dep_code, dep_code)
    )
    to_city = (
        _first_present(f, "arrivalCity", "arrCity", "to_city")
        or _AIRPORT_CITY_MAP.get(arr_code, arr_code)
    )

    # The backend exposes a per-flight punctuality rate (0-100). It is the only
    # real punctuality source: /api/flights/delay-stats does not exist, so the
    # old per-airline lookup always answered 404.
    punctuality_raw = _first_present(f, "punctualityRate", "punctuality_rate")
    try:
        punctuality = (
            max(0.0, min(100.0, float(punctuality_raw)))
            if punctuality_raw is not None
            else None
        )
    except (TypeError, ValueError):
        punctuality = None

    is_direct_raw = _first_present(f, "isDirect", "is_direct")
    is_direct = bool(is_direct_raw) if is_direct_raw is not None else True

    return {
        "flight_id": flight_id,
        "flight_no": f.get("flightNo") or f.get("flight_no") or flight_id,
        "airline": f.get("airlineName") or f.get("airline_name") or f.get("airline") or "",
        "from_code": dep_code,
        "to_code": arr_code,
        "from_city": from_city,
        "to_city": to_city,
        "economy_price": _first_present(f, "economyPrice", "economy_price") or 0,
        "business_price": _first_present(f, "businessPrice", "business_price") or 0,
        "first_price": _first_present(f, "firstPrice", "first_price") or 0,
        "duration_min": _first_present(f, "durationMinutes", "durationMin", "duration_min") or 0,
        "departure": _take_hhmm(
            _first_present(f, "departureTime", "depTime", "departure_time") or ""
        ),
        "arrival": _take_hhmm(
            _first_present(f, "arrivalTime", "arrTime", "arrival_time") or ""
        ),
        "is_direct": is_direct,
        "punctuality_rate": punctuality,
        "aircraft": f.get("aircraftType") or f.get("aircraft_type") or f.get("aircraft") or "",
    }


_FLIGHT_POOL_TTL_SECONDS = 300.0
_flight_pool_cache: dict[str, Any] = {"pool": [], "fetched_at": 0.0, "key": ""}

# How many calendar days ahead the pool may look when "today" yields nothing.
#
# The backend's flight search returns only flights that have not departed yet.
# Late in the evening every flight for the current day is already in the air, so
# querying ``today`` returns an empty page and ``recommend_by_preference``
# raised ``RecommendationUnavailable`` — ``/api/recommend/for-you`` answered 503
# every night after roughly 20:00 CST. Verified on the live stack at 23:09 CST:
# ``2026-11-01`` returned 0 flights while ``2026-11-02`` returned 19.
#
# Recommending a departed flight would be useless anyway, so falling forward to
# the next day is the correct behaviour rather than an empty result.
_POOL_LOOKAHEAD_DAYS = 1

# Wall-clock budget for the optional LLM reason generation step. The reasons are
# decoration only (heuristic wording is always available), and the whole
# ``/for-you`` response must fit within the api-gateway's 30s response-timeout
# plus Java's 30s read timeout. Keeping this well under that leaves room for the
# flight-pool fetch (~0.7s) and the per-candidate price predictions, and bounds
# the damage when the LLM provider hangs.
_LLM_REASON_BUDGET_SECONDS = 8.0


def _clear_flight_pool_cache() -> None:
    """Drop the cached flight pool (used by tests and after backend restarts)."""
    _flight_pool_cache["pool"] = []
    _flight_pool_cache["fetched_at"] = 0.0
    _flight_pool_cache["key"] = ""


def _pool_dates() -> list[str]:
    """Candidate search dates for the pool, starting from today (CST).

    Returns one entry per day in ``_POOL_LOOKAHEAD_DAYS`` plus today, as
    ``YYYY-MM-DD`` strings. The caller tries them in order and stops at the
    first date that yields flights.
    """
    today = now_cst()
    return [
        (today + timedelta(days=offset)).strftime("%Y-%m-%d")
        for offset in range(_POOL_LOOKAHEAD_DAYS + 1)
    ]


def _get_flight_pool(extra_routes: Optional[list[str]] = None) -> list[dict]:
    """从后端获取真实航班池。失败返回空列表。

    Queries the flight-search endpoint for several popular routes and merges
    the results into a deduplicated list. Each flight is normalised to the
    snake_case shape consumed by the recommendation engine.

    ``extra_routes`` are additional ``"PEK→SHA"`` style routes to fetch (the
    caller's own booked routes). Without them the pool only ever covers the 15
    hard-coded ``_POPULAR_ROUTES``, so a user whose history is e.g. ``SHA→PEK``
    would never see a single flight matching their preference — the personal
    scoring rules could not fire at all.

    The backend only returns flights that have **not departed yet**, so late in
    the evening the current day is empty and the pool would come back with
    nothing. In that case the search moves forward to the next calendar day
    (see ``_POOL_LOOKAHEAD_DAYS``) instead of reporting the backend as
    unavailable.

    Results are cached for ``_FLIGHT_POOL_TTL_SECONDS``. This matters: the pool
    costs one HTTP request per route, and ``recommend_by_preference`` used to
    call it 11 times per request (once plus twice per top-5 candidates via
    ``_find_flight``) — 165 serial requests with a 10s timeout each.
    """
    now = time.monotonic()
    if (
        _flight_pool_cache["pool"]
        and now - _flight_pool_cache["fetched_at"] < _FLIGHT_POOL_TTL_SECONDS
        # Key on the date the pool was actually built from, so a pool built
        # from tomorrow's flights is not reused as if it were today's.
        and _flight_pool_cache["key"] in _pool_dates()
    ):
        pool = _flight_pool_cache["pool"]
        # The cache is keyed by date only, so caller-specific routes still need
        # a (cheap, dedup-by-id) top-up on every request.
        return _extend_pool(pool, extra_routes)

    pool: list[dict] = []
    used_date = ""

    for search_date in _pool_dates():
        pool = []
        seen_ids: set[str] = set()

        for route in _POPULAR_ROUTES:
            resp = _backend_get(
                "/api/flights/search",
                params={"from": route["from"], "to": route["to"], "date": search_date},
            )
            data = _extract_data(resp)
            flights = _extract_list(data)

            for f in flights:
                normalised = _normalise_flight(f, route["from"], route["to"])
                if normalised is None or normalised["flight_id"] in seen_ids:
                    continue
                seen_ids.add(normalised["flight_id"])
                pool.append(normalised)

        if pool:
            used_date = search_date
            break

    if pool:
        _flight_pool_cache["pool"] = pool
        _flight_pool_cache["fetched_at"] = now
        _flight_pool_cache["key"] = used_date
        if used_date != _pool_dates()[0]:
            logger.info(
                "Flight pool for %s was empty (all flights departed); using %s instead",
                _pool_dates()[0],
                used_date,
            )

    return _extend_pool(pool, extra_routes)


def _extend_pool(pool: list[dict], extra_routes: Optional[list[str]]) -> list[dict]:
    """Append flights for caller-specific routes that the cached pool lacks.

    ``extra_routes`` entries look like ``"SHA→PEK"``. Only routes genuinely
    missing from ``pool`` trigger an HTTP request, and results are not written
    back into the cache (the cache is per-day, these routes are per-user).

    The search date follows the cached pool's date rather than "today", so when
    the pool had to look ahead to the next calendar day the extra routes stay on
    that same day instead of re-querying a day whose flights have all departed.
    """
    if not extra_routes:
        return pool

    covered = {f"{f['from_code']}→{f['to_code']}" for f in pool}
    extra: list[dict] = []
    known_ids = {f["flight_id"] for f in pool}
    search_date = _flight_pool_cache["key"] or _pool_dates()[0]

    for route in extra_routes:
        if not route or "→" not in route or route in covered:
            continue
        dep, arr = route.split("→", 1)
        dep, arr = dep.strip(), arr.strip()
        if len(dep) != 3 or len(arr) != 3:
            continue
        covered.add(route)
        resp = _backend_get(
            "/api/flights/search",
            params={"from": dep, "to": arr, "date": search_date},
        )
        for f in _extract_list(_extract_data(resp)):
            normalised = _normalise_flight(f, dep, arr)
            if normalised is None or normalised["flight_id"] in known_ids:
                continue
            known_ids.add(normalised["flight_id"])
            extra.append(normalised)

    return pool + extra if extra else pool


def _get_airline_punctuality(airline_name: str) -> float:
    """返回航司准点率（0-1），来自真实航班数据；无数据时返回 0.85。

    The backend has no ``/api/flights/delay-stats`` endpoint (every call used to
    404 and silently fall back to 0.85). Real punctuality lives on each flight as
    ``FlightVO.punctualityRate``, so it is derived from the cached flight pool —
    no extra HTTP request per candidate.
    """
    if not airline_name:
        return 0.85
    rates = [
        f["punctuality_rate"]
        for f in _get_flight_pool()
        if f.get("airline") == airline_name and f.get("punctuality_rate") is not None
    ]
    if not rates:
        logger.debug("No punctuality data for airline '%s', defaulting to 0.85", airline_name)
        return 0.85
    return max(0.0, min(1.0, (sum(rates) / len(rates)) / 100.0))


# ──────────────────────────────────────────────────────────────────────────────
# Season / month helpers
# ──────────────────────────────────────────────────────────────────────────────

def _get_current_season() -> str:
    """Return the current season based on the calendar month (China Standard Time)."""
    month = now_cst().month
    if month in (12, 1, 2):
        return "winter"
    if month in (3, 4, 5):
        return "spring"
    if month in (6, 7, 8):
        return "summer"
    return "autumn"


_SEASONAL_DESTINATIONS: dict[str, list[dict]] = {
    "winter": [
        {"city": "三亚", "code": "SYX", "reason": "冬季避寒胜地，温暖海滨"},
        {"city": "海口", "code": "HAK", "reason": "椰风海韵，冬日暖阳"},
        {"city": "厦门", "code": "XMN", "reason": "冬日暖阳，鼓浪屿悠闲时光"},
        {"city": "昆明", "code": "KMG", "reason": "春城四季如春，冬季舒适"},
    ],
    "summer": [
        {"city": "青岛", "code": "TAO", "reason": "啤酒海鲜，夏日避暑圣地"},
        {"city": "大连", "code": "DLC", "reason": "海滨城市，清凉一夏"},
        {"city": "贵阳", "code": "KWE", "reason": "爽爽贵阳，避暑天堂"},
        {"city": "哈尔滨", "code": "HRB", "reason": "冰城夏都，凉爽宜人"},
    ],
    "spring": [
        {"city": "杭州", "code": "HGH", "reason": "西湖春色，人间天堂"},
        {"city": "武汉", "code": "WUH", "reason": "樱花盛开，春意盎然"},
        {"city": "昆明", "code": "KMG", "reason": "花城春色，百花齐放"},
    ],
    "autumn": [
        {"city": "北京", "code": "PEK", "reason": "金秋北京，香山红叶"},
        {"city": "西安", "code": "XIY", "reason": "古都秋韵，千年风华"},
        {"city": "成都", "code": "CTU", "reason": "秋高气爽，巴适得板"},
    ],
}

# Time-of-day delay risk multipliers (higher = worse)
_TIME_SLOT_RISK: dict[str, float] = {
    "morning": 1.0,
    "noon": 1.15,
    "afternoon": 1.3,
    "evening": 1.5,
}


def _time_slot(departure_str: str) -> str:
    """Classify a departure time (HH:MM) into a time slot."""
    try:
        hour = int(departure_str.split(":")[0])
    except (ValueError, IndexError):
        return "morning"
    if hour < 10:
        return "morning"
    if hour < 13:
        return "noon"
    if hour < 18:
        return "afternoon"
    return "evening"


# ──────────────────────────────────────────────────────────────────────────────
# RecommendService
# ──────────────────────────────────────────────────────────────────────────────

class RecommendService:
    """Heuristic rule-based flight recommendation engine.

    Designed to work without LLM.  When an LLM is configured, it is used to
    generate personalised natural-language recommendation reasons.
    """

    def recommend_by_preference(self, user_id: str) -> list[dict]:
        """Return 3-5 personalised flight recommendations for a user.

        Algorithm (heuristic):
          1. Score flights matching the user's most-booked routes      (weight 40)
          2. Score flights matching the user's preferred destinations   (weight 30)
          3. Score seasonal hot destinations                           (weight 20)
          4. High member level → boost business/first class options    (weight 10)
        """
        orders = _get_user_orders(user_id)
        member_level = _get_member_level(user_id)

        # Fetch the user's own routes in addition to the popular routes: without
        # them the pool can never contain a flight on a route the user actually
        # flies, so rules 1 and 2 below would silently score nothing.
        booked_routes = [o["route"] for o in orders]

        # Check backend availability: if flight pool is empty, backend is unreachable
        flight_pool = _get_flight_pool(extra_routes=booked_routes)
        if not flight_pool:
            # Distinguish "user has no recommendations" from "backend is down"
            # Heuristic: flight_pool is empty only when backend is unreachable
            # (popular routes always have flights)
            raise RecommendationUnavailable("Backend flight search is unavailable")

        season = _get_current_season()
        seasonal_dests = _SEASONAL_DESTINATIONS.get(season, [])
        seasonal_codes = {d["code"] for d in seasonal_dests}

        # Build preference profiles
        order_routes: dict[str, int] = {}
        for o in orders:
            order_routes[o["route"]] = o["count"]

        # Derive destination preference from order history (arrCode of each route)
        search_cities: dict[str, int] = {}
        for o in orders:
            arr_code = o["route"].split("→")[-1] if "→" in o["route"] else ""
            if arr_code:
                search_cities[arr_code] = search_cities.get(arr_code, 0) + o["count"]

        # Prefer high-end cabins for gold / platinum members
        prefers_premium = member_level in ("gold", "platinum")

        scored: list[dict] = []

        for flight in flight_pool:
            score = 0
            reasons: list[str] = []

            # Rule 1: user's most-booked routes (weight 40)
            route_key = f"{flight['from_code']}→{flight['to_code']}"
            if route_key in order_routes:
                route_score = min(order_routes[route_key] * 8, 40)
                score += route_score
                reasons.append(f"您常飞{flight['from_city']}-{flight['to_city']}航线")

            # Rule 2: user's preferred destinations (weight 30)
            if flight["to_code"] in search_cities:
                search_score = min(search_cities[flight["to_code"]] * 6, 30)
                score += search_score
                if flight["to_code"] not in {d["code"] for d in seasonal_dests}:
                    reasons.append(f"您常飞{flight['to_city']}目的地")

            # Rule 3: seasonal hot destinations (weight 20)
            if flight["to_code"] in seasonal_codes:
                score += 20
                for d in seasonal_dests:
                    if d["code"] == flight["to_code"]:
                        reasons.append(d["reason"])
                        break

            # Rule 4: member level → premium cabin (weight 10)
            if prefers_premium:
                score += 10
                if member_level == "platinum":
                    reasons.append("铂金会员专属推荐")

            # Rule 5: punctuality bonus.
            #
            # Use this flight's own on-time rate, not the airline-wide average.
            # The average collapses every flight of an airline into one bucket,
            # so a 97.6% flight and a 91.9% flight scored identically and the
            # "top 5" was decided by dict ordering. ``punctuality_rate`` is the
            # real ``FlightVO.punctualityRate``; the airline figure is only a
            # fallback for data that somehow lacks it.
            flight_rate = flight.get("punctuality_rate")
            if flight_rate is None:
                punctuality = int(_get_airline_punctuality(flight["airline"]) * 100)
            else:
                punctuality = int(flight_rate)
            if punctuality >= 90:
                score += 5
                reasons.append("准点率优秀")
            elif punctuality >= 85:
                score += 2

            # Rule 6: direct flight bonus
            if flight["is_direct"]:
                score += 3

            if score > 0:
                # Determine recommended cabin class
                if prefers_premium and member_level == "platinum":
                    recommended_cabin = "first"
                    recommended_price = flight["first_price"]
                elif prefers_premium:
                    recommended_cabin = "business"
                    recommended_price = flight["business_price"]
                else:
                    recommended_cabin = "economy"
                    recommended_price = flight["economy_price"]

                scored.append({
                    "flight_id": flight["flight_id"],
                    "flight_no": flight["flight_no"],
                    "airline": flight["airline"],
                    "from_city": flight["from_city"],
                    "to_city": flight["to_city"],
                    "from_code": flight["from_code"],
                    "to_code": flight["to_code"],
                    "price": recommended_price,
                    "cabin": recommended_cabin,
                    "economy_price": flight["economy_price"],
                    "business_price": flight["business_price"],
                    "first_price": flight["first_price"],
                    "departure": flight["departure"],
                    "arrival": flight["arrival"],
                    "duration_min": flight["duration_min"],
                    "is_direct": flight["is_direct"],
                    "punctuality": punctuality,
                    "score": score,
                    "reasons": reasons,
                })

        # Sort descending by score, take top 5.
        #
        # The tie-breakers matter: scores are coarse (increments of 2/3/5/8/20),
        # so many flights land on the same total. Without a deterministic
        # secondary ordering the "top 5" depended on dict iteration order, i.e.
        # on nothing the user would recognise — and consecutive calls could
        # return different flights. Prefer cheaper, more punctual and faster
        # flights among equals.
        scored.sort(
            key=lambda x: (
                -x["score"],
                x["price"],
                -x["punctuality"],
                x["duration_min"],
                x["flight_no"],
            )
        )
        top_n = scored[:5]

        # ── LLM: generate personalised reason text ──
        llm_reason_map: dict[str, str] = {}
        self._generate_llm_reasons(user_id, member_level, top_n, llm_reason_map)

        # ── Price trend + on-time score for each ──
        result: list[dict] = []
        for item in top_n:
            try:
                price_trend = self.predict_price(item["flight_id"], flight_pool)
                on_time_score = self.predict_on_time_rate(item["flight_id"], flight_pool)
            except RecommendationUnavailable:
                # The candidate came from this very pool, so this should not
                # happen; skip rather than emit a fabricated trend.
                logger.warning(
                    "Candidate flight %s vanished from the pool, skipping", item["flight_id"]
                )
                continue

            # Merge reason from LLM or fallback to top heuristic reason
            reason = llm_reason_map.get(
                item["flight_id"],
                item["reasons"][0] if item["reasons"] else "系统智能推荐"
            )

            result.append({
                "flight_id": item["flight_id"],
                "flight_no": item["flight_no"],
                "airline": item["airline"],
                "from_city": item["from_city"],
                "to_city": item["to_city"],
                "from_code": item["from_code"],
                "to_code": item["to_code"],
                "price": item["price"],
                "cabin": item["cabin"],
                "economy_price": item["economy_price"],
                "business_price": item["business_price"],
                "first_price": item["first_price"],
                "departure": item["departure"],
                "arrival": item["arrival"],
                "duration_min": item["duration_min"],
                "is_direct": item["is_direct"],
                "punctuality": item["punctuality"],
                "score": item["score"],
                "reason": reason,
                "price_trend": price_trend,
                "on_time_score": on_time_score,
            })

        return result

    def predict_price(self, flight_id: str, flight_pool: Optional[list[dict]] = None) -> dict:
        """Predict price trend for a flight and return a buy/hold suggestion.

        Uses a deterministic pseudo-random algorithm seeded by flight_id so the
        same flight always returns the same trend (consistency without a DB).
        Current price is fetched from the backend flight pool; if the flight
        cannot be found (backend unavailable or unknown id) a
        ``RecommendationUnavailable`` exception is raised.

        ``flight_pool`` lets callers pass an already-fetched pool so a batch of
        predictions does not re-query the backend for every flight.
        """
        seed = sum(ord(c) for c in flight_id)
        rng = random.Random(seed)

        flight = self._find_flight(flight_id, flight_pool)
        if flight:
            current_price = flight["economy_price"]
        else:
            raise RecommendationUnavailable(f"Flight {flight_id} not found via backend")

        trend_roll = rng.random()
        if trend_roll < 0.35:
            trend = "rising"
            suggestion = "buy_now"
            description = "价格持续上涨中，建议立即购买"
            predicted_change_pct = round(rng.uniform(5, 20), 1)
        elif trend_roll < 0.65:
            trend = "stable"
            suggestion = "buy_now"
            description = "价格稳定，当前价格合理"
            predicted_change_pct = round(rng.uniform(-3, 3), 1)
        else:
            trend = "falling"
            suggestion = "wait"
            description = "价格有下降趋势，可等待观望"
            predicted_change_pct = round(rng.uniform(5, 15), 1)

        return {
            "flight_id": flight_id,
            "current_price": current_price,
            "trend": trend,
            "suggestion": suggestion,
            "description": description,
            "predicted_change_pct": predicted_change_pct,
            "confidence": round(rng.uniform(0.65, 0.92), 2),
        }

    def predict_on_time_rate(self, flight_id: str, flight_pool: Optional[list[dict]] = None) -> dict:
        """Estimate delay risk based on airline + route + time slot.

        Uses a deterministic pseudo-random algorithm seeded by flight_id.
        The airline base punctuality comes from the real ``punctualityRate``
        carried on each flight (see ``_get_airline_punctuality``). When the
        flight cannot be resolved the previous implementation silently invented
        an airline / departure / duration and still returned a confident-looking
        score; it now raises, matching ``predict_price``, so callers never
        present fabricated punctuality as real data.
        """
        flight = self._find_flight(flight_id, flight_pool)
        if flight is None:
            raise RecommendationUnavailable(f"Flight {flight_id} not found via backend")

        seed = sum(ord(c) for c in flight_id)
        rng = random.Random(seed)

        # Airline base rate (from real backend flight data)
        airline = flight["airline"]
        base_rate = _get_airline_punctuality(airline)

        # Time-of-day multiplier
        departure = flight["departure"]
        slot = _time_slot(departure)
        slot_mult = _TIME_SLOT_RISK.get(slot, 1.0)

        # Route length penalty (longer = more variance)
        duration = flight["duration_min"]
        if duration > 200:
            length_penalty = 0.06
        elif duration > 150:
            length_penalty = 0.03
        elif duration > 100:
            length_penalty = 0.01
        else:
            length_penalty = 0.0

        on_time_rate = max(0.50, min(0.98, base_rate - (slot_mult - 1.0) * 0.15 - length_penalty + rng.uniform(-0.03, 0.03)))
        on_time_score = round(on_time_rate * 100, 1)

        # Risk label
        if on_time_score >= 90:
            risk_label = "low"
            risk_text = "准点率很高，延误风险低"
        elif on_time_score >= 75:
            risk_label = "medium"
            risk_text = "准点率一般，存在一定延误可能"
        else:
            risk_label = "high"
            risk_text = "准点率偏低，延误风险较高"

        return {
            "flight_id": flight_id,
            "on_time_score": on_time_score,
            "risk_label": risk_label,
            "description": risk_text,
            "factors": {
                "airline": airline,
                "base_punctuality": round(base_rate * 100, 1),
                "time_slot": slot,
                "duration_min": duration,
            },
        }

    def recommend_destinations(self, season: str = "", budget: float = 1500) -> list[dict]:
        """Recommend destinations based on season and budget.

        ``avg_price`` is only reported when real flights to that destination are
        in the backend pool. Previously an empty pool produced ``budget * 0.8``,
        a fabricated price indistinguishable from a real one; such entries now
        carry ``source: "simulated"`` plus a warning and omit ``avg_price``.
        """
        if not season:
            season = _get_current_season()

        dests = _SEASONAL_DESTINATIONS.get(season, _SEASONAL_DESTINATIONS["spring"])

        flight_pool = _get_flight_pool()
        result: list[dict] = []
        for d in dests:
            # Find sample flights to this city for the average price
            matching_flights = [
                f for f in flight_pool
                if f["to_code"] == d["code"] and f.get("economy_price")
            ]

            entry: dict[str, Any] = {
                "city": d["city"],
                "airport_code": d["code"],
                "reason": d["reason"],
            }
            if matching_flights:
                entry["avg_price"] = round(
                    sum(f["economy_price"] for f in matching_flights) / len(matching_flights)
                )
            else:
                entry["avg_price"] = None
                entry["source"] = "simulated"
                entry["warning"] = (
                    "后端航班池中没有飞往该城市的航班，因此未提供平均票价，"
                    "请勿把该条目当作真实价格信息。"
                )
            result.append(entry)

        return result

    # ── helpers ──

    def _find_flight(
        self, flight_id: str, flight_pool: Optional[list[dict]] = None
    ) -> Optional[dict]:
        """Locate a flight by id from the backend flight pool.

        ``flight_pool`` may be supplied by a caller that already fetched it, so
        scoring a batch of candidates does not trigger one pool fetch per flight.

        The pool only covers today's popular routes, so a caller asking about any
        other flight (tomorrow's departure, a non-popular route, the endpoint's
        default ``CA1501``) would always miss. It therefore falls back to the
        backend's ``GET /api/flights/detail/{id}``, which resolves any real flight
        by numeric id. A pure flight *number* is resolved through
        ``GET /api/flights/search?flightNo=`` first.
        """
        pool = flight_pool if flight_pool is not None else _get_flight_pool()
        wanted = str(flight_id)
        for f in pool:
            if str(f["flight_id"]) == wanted:
                return f

        return self._find_flight_via_backend(wanted)

    def _find_flight_via_backend(self, flight_id: str) -> Optional[dict]:
        """Resolve a flight outside the cached pool via the backend detail route."""
        if flight_id.isdigit():
            resp = _backend_get(f"/api/flights/detail/{flight_id}")
            normalised = _normalise_flight(_extract_data(resp))
            if normalised:
                return normalised
            return None

        # Not a numeric id: treat it as a flight number and look it up.
        resp = _backend_get("/api/flights/search", params={"flightNo": flight_id})
        for f in _extract_list(_extract_data(resp)):
            normalised = _normalise_flight(f)
            if normalised and normalised["flight_no"].upper() == flight_id.upper():
                return normalised
        return None

    def _generate_llm_reasons(
        self,
        user_id: str,
        member_level: str,
        candidates: list[dict],
        out_map: dict[str, str],
    ) -> None:
        """Attempt to use LLM to generate natural-language reasons. Falls back silently.

        The reasons are pure decoration: every candidate already carries a
        heuristic reason, so the response is complete and correct without this
        call. It must therefore never hold the request open — the whole
        ``/for-you`` response has to fit inside the api-gateway's 30s
        ``response-timeout`` (and Java's 30s read timeout), while the shared
        LLM client would otherwise spend up to ~183s retrying providers.
        ``_LLM_REASON_BUDGET_SECONDS`` hard-caps this step; on expiry the caller
        transparently falls back to the heuristic wording.
        """
        if not candidates:
            return

        member_label = {"bronze": "铜卡", "silver": "银卡", "gold": "金卡", "platinum": "铂金"}.get(member_level, "普通")

        flight_descriptions = []
        for f in candidates:
            flight_descriptions.append(
                f"- {f['flight_no']} ({f['airline']}): {f['from_city']}→{f['to_city']}, "
                f"¥{f['economy_price']}(经济)/¥{f['business_price']}(商务)/¥{f['first_price']}(头等), "
                f"准点率{f['punctuality']}%, {'直飞' if f['is_direct'] else '中转'}"
            )

        system_prompt = (
            "你是一个航班推荐引擎。你需要为每个航班生成一句简短（15字以内）的个性化推荐理由。"
            "返回一个JSON对象，键是航班号，值是对应的推荐理由。"
        )
        user_prompt = (
            f"用户等级：{member_label}会员。\n"
            f"以下是推荐的航班：\n"
            + "\n".join(flight_descriptions)
            + "\n\n请为每个航班生成一句个性化推荐理由。返回格式：{\"CA1501\": \"推荐理由\", ...}"
        )

        try:
            # Lazy import to avoid circular dependency: llm_client → agents → orchestrator → llm_client
            from app.utils.llm_client import call_llm, llm_deadline

            with llm_deadline(_LLM_REASON_BUDGET_SECONDS):
                result = call_llm(system_prompt, user_prompt)
            if result:
                data = json.loads(result)
                for flight_no, reason in data.items():
                    for c in candidates:
                        if c["flight_no"] == flight_no:
                            out_map[c["flight_id"]] = str(reason)
                            break
        except Exception as e:
            logger.debug("LLM reason generation failed (will use heuristic fallback): %s", e)


# Singleton
recommend_service = RecommendService()
