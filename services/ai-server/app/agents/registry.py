"""
Tool Registry — unified schema registration and execution for AI Agent tools.

All tools are defined with JSON Schema (Draft-07) for interoperability with
both OpenAI Function Calling and Anthropic Tool Use protocols.

Customer-service tools (get_my_orders, get_order_detail, refund_order,
change_order, get_queue_status, get_flight_status) attempt real HTTP calls
to the Java backend at ``settings.backend_url`` (BACKEND_URL, default
http://flight-backend:8082) and fall back to simulated data when the backend
is unreachable.
"""

from __future__ import annotations

import contextvars
import logging
from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Dict, List, Optional, Tuple

import httpx

from app.agents.base_agent import Tool
from app.config import settings
from app.services.backend_flight_client import (
    backend_flight_client,
    BackendUnavailableError,
    BackendFlightSearchError,
)
from app.services.flight_search import CITY_TO_IATA
from app.utils.timeutil import today_cst_str

logger = logging.getLogger(__name__)

# Module-level UTC timezone reference.  Kept here so that executors whose
# parameter is named ``timezone`` (shadowing the imported ``timezone`` class)
# can still reference UTC without relying on the shadowed name.
_UTC_TZ = timezone.utc

# ---------------------------------------------------------------------------
# rag_search 工具调用迭代限制
# ---------------------------------------------------------------------------
# 使用 contextvar 跟踪单次 agent 调用过程中 rag_search 的调用次数。
# contextvar 在异步调用链中正确传播，且每个 agent 节点执行开始时重置为 0。
# 当计数器达到 MAX_RAG_TOOL_CALLS 时，_exec_rag_search 不再真正查询知识库，
# 而是返回"已达到知识库检索上限"提示，防止 LLM 递归调用导致成本失控。
_rag_tool_call_counter: contextvars.ContextVar[int] = contextvars.ContextVar(
    "rag_tool_call_counter", default=0
)


def reset_rag_tool_call_counter() -> None:
    """重置 rag_search 调用计数器。应在每次 agent 节点执行开始时调用。"""
    _rag_tool_call_counter.set(0)


def get_rag_tool_call_count() -> int:
    """返回当前 agent 调用过程中 rag_search 的累计调用次数。"""
    return _rag_tool_call_counter.get()

# ---------------------------------------------------------------------------
# Backend HTTP client (sync — tool executors are synchronous)
# ---------------------------------------------------------------------------

_BACKEND_BASE = settings.backend_url.rstrip("/")
_HTTP_TIMEOUT = 10.0  # seconds

# Common IANA timezones (used by time tools).  Keeps the LLM-facing schema
# small while still covering the most-asked cities.
_COMMON_TIMEZONES: Dict[str, str] = {
    "北京": "Asia/Shanghai",
    "上海": "Asia/Shanghai",
    "香港": "Asia/Hong_Kong",
    "东京": "Asia/Tokyo",
    "首尔": "Asia/Seoul",
    "新加坡": "Asia/Singapore",
    "曼谷": "Asia/Bangkok",
    "迪拜": "Asia/Dubai",
    "伦敦": "Europe/London",
    "巴黎": "Europe/Paris",
    "法兰克福": "Europe/Berlin",
    "纽约": "America/New_York",
    "洛杉矶": "America/Los_Angeles",
    "悉尼": "Australia/Sydney",
    "UTC": "UTC",
}


_AUTH_HEADERS = {}  # populated at startup if api_key configured

# The Java backend wraps every response in ``Result<T>``:
#   {"code": 200, "message": "success", "data": <payload>}
# Tool executors work with the *payload*, so unwrap it centrally here rather
# than in each of the (12+) call sites.  Anything that is not envelope-shaped
# is returned unchanged, which keeps health probes and non-JSON payloads safe.
_SUCCESS_CODES = (200, 0, "200", "0")


def _unwrap_envelope(payload: Optional[Dict[str, Any]]) -> Optional[Any]:
    """Return ``Result.data`` when *payload* is a backend envelope.

    Non-envelope payloads (e.g. ``{"ok": True}`` from a health probe) are
    returned as-is so callers that expect a raw dict keep working.

    The backend reports *business* failures (``BadRequestException`` etc.) as
    HTTP 200 with a non-success ``code`` in the envelope, so the message has to
    be captured here or it is lost — that is how "航班已起飞，无法改签" used to
    become "订单服务暂时不可用".
    """
    if not isinstance(payload, dict):
        return payload
    if "code" not in payload or "data" not in payload:
        return payload

    code = payload.get("code")
    if code in _SUCCESS_CODES:
        return payload.get("data")

    message = payload.get("message")
    logger.warning(
        "Backend envelope returned code=%s message=%s",
        code,
        message,
    )
    if message:
        _remember_backend_error(str(message))
    return None


# ---------------------------------------------------------------------------
# Backend payload normalisation helpers
# ---------------------------------------------------------------------------
# The backend has two different pagination shapes depending on the endpoint:
#   * ``PageResult<T>``  -> {"content": [...], "total": n, ...}
#   * MyBatis-Plus ``Page<T>`` -> {"records": [...], "total": n, "current": n}
# and a few endpoints return a bare list.  These helpers flatten all three.


def _extract_items(payload: Any) -> Tuple[List[Dict[str, Any]], Optional[int]]:
    """Return ``(items, total)`` from any backend list-shaped payload."""
    if payload is None:
        return [], None
    if isinstance(payload, list):
        return [x for x in payload if isinstance(x, dict)], len(payload)
    if isinstance(payload, dict):
        for key in ("records", "content", "orders", "list", "items"):
            value = payload.get(key)
            if isinstance(value, list):
                total = payload.get("total")
                return (
                    [x for x in value if isinstance(x, dict)],
                    int(total) if isinstance(total, (int, float)) else len(value),
                )
    return [], None


def _first_present(source: Dict[str, Any], *keys: str) -> Any:
    """Return the first non-empty value among *keys* (None when all absent)."""
    for key in keys:
        value = source.get(key)
        if value is not None and value != "":
            return value
    return None


def _map_order_vo(vo: Dict[str, Any]) -> Dict[str, Any]:
    """Normalise a backend ``OrderVO`` into the AI-facing order shape.

    ``OrderVO`` has no ``orderId``/``flightRoute``/``cabin`` fields — the
    identifiers are ``id`` (numeric DB id) and ``orderNo`` (user-facing code).
    Both are exposed so the LLM can talk about the order the user knows while
    the tools keep using the numeric id for the REST paths.
    """
    departure_city = vo.get("departureCity") or ""
    arrival_city = vo.get("arrivalCity") or ""
    route = (
        f"{departure_city} → {arrival_city}"
        if departure_city and arrival_city
        else ""
    )
    return {
        "orderId": vo.get("id"),
        "orderNo": vo.get("orderNo"),
        "status": vo.get("status"),
        "flightNo": vo.get("flightNo"),
        "airlineName": vo.get("airlineName"),
        "flightRoute": route,
        "departureCity": departure_city,
        "arrivalCity": arrival_city,
        "departureAirport": vo.get("departureAirportCode"),
        "arrivalAirport": vo.get("arrivalAirportCode"),
        "departureTime": vo.get("departureTime"),
        "arrivalTime": vo.get("arrivalTime"),
        "passengerName": vo.get("passengerName"),
        "passengerPhone": vo.get("passengerPhone"),
        "seatNo": vo.get("seatNo"),
        "cabinClassName": vo.get("cabinClassName"),
        "ticketType": vo.get("ticketType"),
        "price": vo.get("price"),
        "discount": vo.get("discount"),
        "originalPrice": vo.get("originalPrice"),
        "createdAt": vo.get("createdAt"),
        "paidAt": vo.get("paidAt"),
        "refundedAt": vo.get("refundedAt"),
        "contactName": vo.get("contactName"),
        "contactPhone": vo.get("contactPhone"),
    }


def _order_ref_candidates(order: Dict[str, Any]) -> List[str]:
    """Collect the identifiers a caller might use to reference *order*."""
    refs: List[str] = []
    for key in ("id", "orderId", "orderNo", "order_no", "order_id"):
        value = order.get(key)
        if value is not None and str(value) not in refs:
            refs.append(str(value))
    return refs


def _resolve_order_id(order_ref: str) -> Optional[int]:
    """Resolve a user-supplied order reference to the backend's numeric id.

    ``GET /api/orders/{id}`` only accepts the numeric DB id — passing an
    ``orderNo`` such as ``ORD-20250610-0001`` yields HTTP 400.  Numeric refs are
    used directly; anything else is matched against the caller's own order list
    (which the backend already scopes to the JWT principal).
    """
    ref = str(order_ref or "").strip()
    if not ref:
        return None
    if ref.isdigit():
        return int(ref)

    payload = _backend_get("/api/orders/all")
    items, _total = _extract_items(payload)
    wanted = ref.upper()
    for item in items:
        for candidate in _order_ref_candidates(item):
            if candidate.upper() == wanted:
                # Match may be the orderNo — always return the numeric id.
                item_id = item.get("id")
                if item_id is None:
                    return None
                return int(item_id)
    logger.warning("Could not resolve order reference %s to a numeric id", order_ref)
    return None


def _backend_get(path: str, params: Optional[Dict[str, Any]] = None) -> Optional[Dict[str, Any]]:
    """Synchronous GET to the Java backend, forwarding the caller's JWT.

    The backend's ``/api/**`` routes require an authenticated principal
    (``SecurityConfig`` default-deny) and read the user from the JWT — they do
    **not** honour a ``?userId=`` query parameter. We therefore forward the
    current request's ``Authorization: Bearer`` header via
    ``user_context.auth_headers()``; without it the backend returns 401 and the
    tool falls back to simulated data.
    """
    from app.agents.user_context import auth_headers

    headers = {**_AUTH_HEADERS, **auth_headers()}
    try:
        with httpx.Client(timeout=_HTTP_TIMEOUT) as client:
            resp = client.get(f"{_BACKEND_BASE}{path}", params=params, headers=headers)
            if resp.is_success:
                return _unwrap_envelope(resp.json())
            logger.warning("Backend GET %s returned %s", path, resp.status_code)
            _remember_backend_error(_error_message_from_response(resp))
    except Exception as exc:
        logger.warning("Backend GET %s failed: %s", path, exc)
    return None


# CSRF tokens handed out by the backend, keyed by the caller's JWT.
#
# Why this is needed: the backend enables Spring Security's cookie-based CSRF
# protection for unsafe methods (POST/PUT/PATCH/DELETE) and only exempts
# /api/auth/**, the payment gateway callbacks and /oauth/**.  A server-to-server
# POST such as /api/orders/{id}/refund therefore returns 403 unless it echoes
# the XSRF-TOKEN cookie in an X-XSRF-TOKEN header — the token is not tied to the
# user (it is a random UUID), so caching it per JWT is safe and avoids a
# round-trip on every write.
_CSRF_TOKENS: Dict[str, str] = {}

# The last backend error message seen on a failed call, per thread.  Executors
# use it to tell the user the *real* reason (e.g. "航班已起飞，无法改签") instead
# of a generic "service unavailable".  ContextVars would leak between the
# executor and the helper that set them in async code, so a plain dict keyed by
# the caller's token is used and always cleared before a call.
_LAST_BACKEND_ERROR: Dict[str, str] = {}


def _remember_backend_error(message: str) -> None:
    """Record the backend's error message for the current caller."""
    from app.agents.user_context import get_user_access_token

    _LAST_BACKEND_ERROR[get_user_access_token() or ""] = message


def _pop_backend_error() -> Optional[str]:
    """Return and clear the last backend error message for the caller."""
    from app.agents.user_context import get_user_access_token

    return _LAST_BACKEND_ERROR.pop(get_user_access_token() or "", None)


def _degraded_warning(
    fallback: str = "后端订单服务不可用，以上为演示数据，不是真实订单。",
) -> str:
    """Build the ``warning`` text for a simulated-data fallback.

    The generic sentence was misleading: an anonymous caller gets 401
    ("未登录"), a contract mismatch gets a business message, and only a real
    outage is "服务不可用".  Surfacing the backend's own words tells the user
    (and the LLM) whether retrying or re-logging-in would actually help.
    """
    from app.agents.user_context import get_user_access_token

    reason = _LAST_BACKEND_ERROR.pop(get_user_access_token() or "", None)
    if not reason:
        return fallback
    if "未登录" in reason or "401" in reason or "认证" in reason:
        return (
            f"当前会话未携带有效登录凭证（后端返回：{reason}），"
            "以上为演示数据，不是真实订单。请重新登录后再试。"
        )
    return f"后端返回「{reason}」，以上为演示数据，不是真实订单。"


def _error_message_from_response(resp: Any) -> str:
    """Extract the backend's human-readable error message from a response.

    Business failures come back as a ``Result`` envelope (``code``/``message``);
    framework-level ones (401/403/404) come back as Spring's default error body
    with an ``error``/``message`` field.  Both are covered here.
    """
    try:
        body = resp.json()
    except Exception:  # noqa: BLE001 - non-JSON error bodies are common
        return f"后端返回 HTTP {getattr(resp, 'status_code', '?')}"
    if isinstance(body, dict):
        message = body.get("message") or body.get("error")
        if message:
            return str(message)
    return f"后端返回 HTTP {getattr(resp, 'status_code', '?')}"


def _fetch_csrf_token() -> Optional[str]:
    """Obtain the backend's XSRF-TOKEN for the current caller.

    Reads it from the ``Set-Cookie`` of an authenticated GET; the backend issues
    (or refreshes) the token on any request because of
    ``NonDeletingCsrfTokenRepository``.
    """
    from app.agents.user_context import auth_headers, get_user_access_token

    token = get_user_access_token() or ""
    cached = _CSRF_TOKENS.get(token)
    if cached:
        return cached

    headers = {**_AUTH_HEADERS, **auth_headers()}
    try:
        with httpx.Client(timeout=_HTTP_TIMEOUT) as client:
            resp = client.get(f"{_BACKEND_BASE}/api/auth/me", headers=headers)
            cookies = getattr(resp, "cookies", None)
            if cookies is None:
                return None
            xsrf = cookies.get("XSRF-TOKEN")
            if xsrf:
                _CSRF_TOKENS[token] = xsrf
                return xsrf
            logger.warning("Backend issued no XSRF-TOKEN cookie (status %s)", resp.status_code)
    except Exception as exc:  # noqa: BLE001 - best-effort, POST will still be attempted
        logger.warning("Could not obtain CSRF token: %s", exc)
    return None


def _backend_post(path: str, json_body: Optional[Dict[str, Any]] = None) -> Optional[Dict[str, Any]]:
    """Synchronous POST to the Java backend, forwarding the caller's JWT.

    Also echoes the CSRF token, because the backend rejects unsafe methods that
    do not carry ``X-XSRF-TOKEN`` (see ``SecurityConfig``).  On a 403 the cached
    token is dropped and the request is retried once, which covers the case of a
    backend restart invalidating the previous cookie.
    """
    from app.agents.user_context import auth_headers, get_user_access_token

    base_headers = {**_AUTH_HEADERS, **auth_headers()}

    def _attempt(extra: Dict[str, str]) -> Optional[Any]:
        headers = {**base_headers, **extra}
        with httpx.Client(timeout=_HTTP_TIMEOUT) as client:
            resp = client.post(f"{_BACKEND_BASE}{path}", json=json_body, headers=headers)
            if resp.is_success:
                return _unwrap_envelope(resp.json())
            logger.warning("Backend POST %s returned %s", path, resp.status_code)
            _remember_backend_error(_error_message_from_response(resp))
            return None

    try:
        xsrf = _fetch_csrf_token()
        extra = {}
        if xsrf:
            extra = {"X-XSRF-TOKEN": xsrf, "Cookie": f"XSRF-TOKEN={xsrf}"}
        result = _attempt(extra)
        if result is None and xsrf:
            # The token may have been rotated (backend restart / expiry) — drop
            # the cache and retry once with a fresh token.
            _CSRF_TOKENS.pop(get_user_access_token() or "", None)
            fresh = _fetch_csrf_token()
            if fresh and fresh != xsrf:
                result = _attempt(
                    {"X-XSRF-TOKEN": fresh, "Cookie": f"XSRF-TOKEN={fresh}"}
                )
        return result
    except Exception as exc:
        logger.warning("Backend POST %s failed: %s", path, exc)
    return None


# ---------------------------------------------------------------------------
# JSON Schema tool definitions
# ---------------------------------------------------------------------------

TOOL_SCHEMAS: Dict[str, Dict[str, Any]] = {
    "search_flights": {
        "name": "search_flights",
        "description": "Search available flights by departure city, destination city, and date.",
        "parameters": {
            "type": "object",
            "properties": {
                "departure": {
                    "type": "string",
                    "description": "Departure city name (e.g. 北京, Shanghai)",
                },
                "destination": {
                    "type": "string",
                    "description": "Destination city name (e.g. 上海, Tokyo)",
                },
                "date": {
                    "type": "string",
                    "description": "Departure date in YYYY-MM-DD format",
                },
            },
            "required": ["departure", "destination", "date"],
        },
    },
    "get_order": {
        "name": "get_order",
        "description": "Retrieve order details by order ID.",
        "parameters": {
            "type": "object",
            "properties": {
                "order_id": {
                    "type": "string",
                    "description": "The unique order identifier",
                },
            },
            "required": ["order_id"],
        },
    },
    "get_my_orders": {
        "name": "get_my_orders",
        "description": "Retrieve all orders for the current authenticated user. Returns a list of orders with status, flight info, and price details. No parameters needed — the account is identified by the caller's login session.",
        "parameters": {
            "type": "object",
            "properties": {},
            "required": [],
        },
    },
    "get_order_detail": {
        "name": "get_order_detail",
        "description": "Retrieve full detail for a specific order including passenger info, seat, flight status, and refund/change eligibility.",
        "parameters": {
            "type": "object",
            "properties": {
                "order_id": {
                    "type": "string",
                    "description": "The unique order identifier",
                },
            },
            "required": ["order_id"],
        },
    },
    "refund_order": {
        "name": "refund_order",
        "description": "Request a refund for an existing order. The order must belong to the current logged-in user. Returns refund status, amount, and estimated arrival time.",
        "parameters": {
            "type": "object",
            "properties": {
                "order_id": {
                    "type": "string",
                    "description": "The order ID to refund",
                },
                "reason": {
                    "type": "string",
                    "description": "Reason for the refund request (optional)",
                },
            },
            "required": ["order_id"],
        },
    },
    "change_order": {
        "name": "change_order",
        "description": "Request a flight change for an existing order. The order must belong to the current logged-in user. Specify the new flight number.",
        "parameters": {
            "type": "object",
            "properties": {
                "order_id": {
                    "type": "string",
                    "description": "The order ID to change",
                },
                "new_flight_no": {
                    "type": "string",
                    "description": "The new flight number to change to (e.g. CA5678)",
                },
                "reason": {
                    "type": "string",
                    "description": "Reason for the change (optional)",
                },
            },
            "required": ["order_id", "new_flight_no"],
        },
    },
    "get_queue_status": {
        "name": "get_queue_status",
        "description": "Get the current waitlist / queue status for the logged-in user. Returns position, total waiting, and estimated wait time. No parameters needed.",
        "parameters": {
            "type": "object",
            "properties": {},
            "required": [],
        },
    },
    "get_member_info": {
        "name": "get_member_info",
        "description": "Retrieve membership details for the logged-in user (level, points, benefits). No parameters needed.",
        "parameters": {
            "type": "object",
            "properties": {},
            "required": [],
        },
    },
    "get_flight_info": {
        "name": "get_flight_info",
        "description": "Get detailed information about a specific flight by flight number (aircraft type, departure/arrival time, duration, gate info).",
        "parameters": {
            "type": "object",
            "properties": {
                "flight_number": {
                    "type": "string",
                    "description": "Flight number, e.g. CA1234, MU5678",
                },
            },
            "required": ["flight_number"],
        },
    },
    "get_flight_status": {
        "name": "get_flight_status",
        "description": "Get the real-time status of a flight (ON_TIME, DELAYED, CANCELLED, BOARDING, etc.) with gate and weather info.",
        "parameters": {
            "type": "object",
            "properties": {
                "flight_number": {
                    "type": "string",
                    "description": "Flight number, e.g. CA1234",
                },
                "date": {
                    "type": "string",
                    "description": "Date in YYYY-MM-DD format (optional, defaults to today)",
                },
            },
            "required": ["flight_number"],
        },
    },

    # ── Time tools ───────────────────────────────────────────────────────
    "get_current_time": {
        "name": "get_current_time",
        "description": "Get the current date and time, optionally in a specific timezone. Useful for answering 'what time is it now' questions, computing booking deadlines, check-in windows, etc.",
        "parameters": {
            "type": "object",
            "properties": {
                "timezone": {
                    "type": "string",
                    "description": "IANA timezone name (e.g. Asia/Shanghai, America/New_York, UTC) or a city name in Chinese (北京/上海/东京/伦敦/纽约). Defaults to Asia/Shanghai.",
                },
            },
            "required": [],
        },
    },
    "convert_time": {
        "name": "convert_time",
        "description": "Convert a datetime from one timezone to another. Useful for international layovers, connecting flights, and cross-timezone scheduling.",
        "parameters": {
            "type": "object",
            "properties": {
                "datetime_str": {
                    "type": "string",
                    "description": "The datetime to convert, in ISO 8601 format (e.g. 2026-07-01T14:30:00).",
                },
                "from_timezone": {
                    "type": "string",
                    "description": "Source IANA timezone or Chinese city name (e.g. Asia/Shanghai or 北京).",
                },
                "to_timezone": {
                    "type": "string",
                    "description": "Target IANA timezone or Chinese city name (e.g. America/New_York or 纽约).",
                },
            },
            "required": ["datetime_str", "from_timezone", "to_timezone"],
        },
    },
    "calculate_date_diff": {
        "name": "calculate_date_diff",
        "description": "Calculate the difference (in days) between two dates, or compute a date offset from a base date. Useful for refund windows (e.g. 'within 7 days before departure'), advance-booking discounts, and trip-duration queries.",
        "parameters": {
            "type": "object",
            "properties": {
                "start_date": {
                    "type": "string",
                    "description": "Start date in YYYY-MM-DD format. Required for diff mode; acts as base for offset mode.",
                },
                "end_date": {
                    "type": "string",
                    "description": "End date in YYYY-MM-DD format (required for diff mode, ignored in offset mode).",
                },
                "offset_days": {
                    "type": "integer",
                    "description": "Number of days to add (positive) or subtract (negative) from start_date. Use this for offset mode.",
                },
            },
            "required": ["start_date"],
        },
    },

    # ── Order filtering tools ────────────────────────────────────────────
    "get_orders_by_status": {
        "name": "get_orders_by_status",
        "description": "List the logged-in user's orders filtered by status. Useful for 'show me my pending orders' or 'list my completed trips'.",
        "parameters": {
            "type": "object",
            "properties": {
                "status": {
                    "type": "string",
                    "description": "Order status to filter by. One of: PENDING, CONFIRMED, TICKETED, CANCELLED, REFUNDED, CHANGED, USED.",
                },
            },
            "required": ["status"],
        },
    },
    "get_orders_by_date_range": {
        "name": "get_orders_by_date_range",
        "description": "List the logged-in user's orders whose departure time falls within a date range. Useful for 'my flights in July' or 'orders for next week'.",
        "parameters": {
            "type": "object",
            "properties": {
                "start_date": {
                    "type": "string",
                    "description": "Start date in YYYY-MM-DD format (inclusive).",
                },
                "end_date": {
                    "type": "string",
                    "description": "End date in YYYY-MM-DD format (inclusive).",
                },
            },
            "required": ["start_date", "end_date"],
        },
    },

    # ── Flight extension tools ───────────────────────────────────────────
    "get_transfer_flights": {
        "name": "get_transfer_flights",
        "description": "Search connecting/transfer flights from origin to destination via a transfer city, with configurable minimum and maximum layover time. Use this when no direct flight exists or when comparing layover options.",
        "parameters": {
            "type": "object",
            "properties": {
                "from_place": {
                    "type": "string",
                    "description": "Departure city name (e.g. 北京, 上海)",
                },
                "transfer": {
                    "type": "string",
                    "description": "Transfer city name (e.g. 广州, 成都)",
                },
                "to_place": {
                    "type": "string",
                    "description": "Destination city name (e.g. 三亚, 乌鲁木齐)",
                },
                "min_transfer_hours": {
                    "type": "number",
                    "description": "Minimum layover time in hours (default 2.0).",
                },
                "max_transfer_hours": {
                    "type": "number",
                    "description": "Maximum layover time in hours (default 5.0).",
                },
            },
            "required": ["from_place", "transfer", "to_place"],
        },
    },
    "get_cheapest_flights": {
        "name": "get_cheapest_flights",
        "description": "Find the cheapest flights for a given route and date. Returns sorted flight list with price, airline, departure time and punctuality. Use this for price-sensitive recommendations.",
        "parameters": {
            "type": "object",
            "properties": {
                "departure": {
                    "type": "string",
                    "description": "Departure city name (e.g. 北京, Shanghai)",
                },
                "destination": {
                    "type": "string",
                    "description": "Destination city name (e.g. 上海, Tokyo)",
                },
                "date": {
                    "type": "string",
                    "description": "Departure date in YYYY-MM-DD format.",
                },
                "top_n": {
                    "type": "integer",
                    "description": "Number of cheapest options to return (default 3, max 10).",
                },
            },
            "required": ["departure", "destination", "date"],
        },
    },
    "get_flight_delay_stats": {
        "name": "get_flight_delay_stats",
        "description": "Get delay statistics for a specific flight or route over a recent period (default: last 30 days). Returns average delay, on-time rate, and worst-case delay. Useful for assessing punctuality before booking.",
        "parameters": {
            "type": "object",
            "properties": {
                "flight_number": {
                    "type": "string",
                    "description": "Flight number (e.g. CA1234). Either this or route must be provided.",
                },
                "departure": {
                    "type": "string",
                    "description": "Departure city (used together with destination for route-level stats).",
                },
                "destination": {
                    "type": "string",
                    "description": "Destination city (used together with departure for route-level stats).",
                },
                "days": {
                    "type": "integer",
                    "description": "Lookback window in days (default 30, max 90).",
                },
            },
            "required": [],
        },
    },
    "get_airline_info": {
        "name": "get_airline_info",
        "description": "Look up airline information by airline code, name, or IATA code. Returns full name, Chinese name, country, hub airport, and punctuality rate. Useful for answering 'which airline is CA' or comparing carriers.",
        "parameters": {
            "type": "object",
            "properties": {
                "query": {
                    "type": "string",
                    "description": "Airline IATA code (e.g. CA, MU, CZ), ICAO code (e.g. CCA), or airline name (e.g. 中国国际航空, Air China).",
                },
            },
            "required": ["query"],
        },
    },

    # ── Weather tool (reuses FlightTicketMCP wrapper) ────────────────────
    "get_weather_by_city": {
        "name": "get_weather_by_city",
        "description": "Get current and forecast weather for a city. Useful for trip planning, layover decisions, and pre-travel advice. Supports optional date range for multi-day forecasts.",
        "parameters": {
            "type": "object",
            "properties": {
                "city": {
                    "type": "string",
                    "description": "City name (e.g. 北京, Shanghai, Tokyo)",
                },
                "start_date": {
                    "type": "string",
                    "description": "Forecast start date in YYYY-MM-DD format (optional, defaults to today).",
                },
                "end_date": {
                    "type": "string",
                    "description": "Forecast end date in YYYY-MM-DD format (optional, defaults to start_date).",
                },
            },
            "required": ["city"],
        },
    },

    # ── RAG knowledge-base retrieval tool ───────────────────────────────
    "rag_search": {
        "name": "rag_search",
        "description": "当用户询问航空公司政策、行李规定、安检规则、特殊旅客服务、航班延误处理、机上服务、退票改签规则等知识性问题时调用此工具。查询航班、预订、订单状态等业务操作时不要调用此工具，改用 search_flights / get_order 等工具。",
        "parameters": {
            "type": "object",
            "properties": {
                "query": {
                    "type": "string",
                    "description": "知识库检索查询文本，如'充电宝能带上飞机吗'或'行李超重怎么收费'",
                },
                "category": {
                    "type": "string",
                    "description": "可选的知识分类过滤，缩小检索范围",
                    "enum": ["baggage", "security", "flight", "service", "special", "airlines", "member", "faq", "refund"],
                },
            },
            "required": ["query"],
        },
    },
}


# ---------------------------------------------------------------------------
# Tool executor functions (callables)
# ---------------------------------------------------------------------------


def _city_to_iata(city: str) -> str:
    """城市名转 IATA 码；若已是 IATA 码或未命中映射则原样返回（让后端校验）。"""
    if not city:
        return city
    return CITY_TO_IATA.get(city, city)


def _map_flight_vo(vo: dict, date: str) -> dict:
    """Map backend FlightVO to AI tool return format."""
    return {
        "flightNo": vo.get("flightNo", ""),
        "airlineCode": vo.get("airlineCode", ""),
        "airlineName": vo.get("airlineName", ""),
        "departure": vo.get("departureCity", ""),
        "departureAirport": vo.get("departureAirportCode", ""),
        "destination": vo.get("arrivalCity", ""),
        "arrivalAirport": vo.get("arrivalAirportCode", ""),
        "date": date,
        "departureTime": vo.get("departureTime", ""),
        "arrivalTime": vo.get("arrivalTime", ""),
        "durationMinutes": vo.get("durationMinutes"),
        "economyPrice": vo.get("economyPrice"),
        "businessPrice": vo.get("businessPrice"),
        "firstPrice": vo.get("firstPrice"),
        "economySeats": vo.get("economySeats"),
        "punctualityRate": vo.get("punctualityRate"),
        "status": vo.get("status", ""),
        "aircraftType": vo.get("aircraftType", ""),
    }


def _exec_search_flights(departure: str, destination: str, date: str) -> Dict[str, Any]:
    """Execute a flight search via the real backend HTTP API."""
    try:
        from_code = _city_to_iata(departure)
        to_code = _city_to_iata(destination)
        flight_vos = backend_flight_client.search_flights(from_code, to_code, date)
        flights = [_map_flight_vo(vo, date) for vo in flight_vos]
        return {"flights": flights, "count": len(flights)}
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.warning("search_flights via backend failed: %s", exc)
        return {"flights": [], "count": 0, "error": "航班搜索服务暂时不可用，请稍后重试"}
    except Exception as exc:
        logger.exception("search_flights unexpected error: %s", exc)
        return {"flights": [], "count": 0, "error": "航班搜索失败，请稍后重试"}


def _exec_get_order(order_id: str) -> Dict[str, Any]:
    """Retrieve one order's detail by numeric id or order number.

    Never fabricates an order.  ``get_order`` is what a user asks when they want
    to know about *their* booking, so returning a plausible-looking fake order
    (carrying the id they happened to type) is worse than returning nothing:
    they would read it as confirmation that the booking exists.
    """
    numeric_id = _resolve_order_id(order_id)
    if numeric_id is None:
        return {
            "error": "ORDER_NOT_FOUND",
            "message": f"没有查询到订单 {order_id}。请确认订单号是否正确，或登录后查看我的订单。",
            "orderId": order_id,
        }

    payload = _backend_get(f"/api/orders/{numeric_id}")
    if isinstance(payload, dict) and payload:
        return _map_order_vo(payload)

    backend_error = _pop_backend_error()
    return {
        "error": "ORDER_NOT_FOUND",
        "message": backend_error
        or f"没有查询到订单 {order_id}，该订单可能不存在或不属于当前账号。",
        "orderId": order_id,
    }


def _exec_get_my_orders(user_id: str = "") -> Dict[str, Any]:
    """Retrieve all orders for a user — tries backend first.

    The backend derives the user from the JWT (``OrderController.myOrders``
    calls ``getCurrentUserId()``), so ``user_id`` is only used for the
    simulated fallback and ownership checks — it is NOT sent as a query
    parameter, because the backend ignores it.
    """
    result = _backend_get("/api/orders")
    items, total = _extract_items(result)
    if items:
        return {
            "orders": [_map_order_vo(item) for item in items],
            "count": total if total is not None else len(items),
        }
    if result is not None and isinstance(result, (list, dict)):
        # Backend answered (possibly an empty page) — report it honestly
        # instead of inventing orders.
        return {
            "orders": [],
            "count": 0,
            "message": "当前账号下没有查询到订单。",
        }

    # Fallback simulated data
    return {
        "orders": [
            {
                "orderId": "ORD-20250610-0001",
                "flightNo": "CA1234",
                "flightRoute": "北京 → 上海",
                "departureTime": "2025-06-15T08:30:00",
                "status": "CONFIRMED",
                "price": 1280,
                "cabin": "economy",
                "seat": "12A",
            },
            {
                "orderId": "ORD-20250609-0002",
                "flightNo": "MU5678",
                "flightRoute": "上海 → 广州",
                "departureTime": "2025-06-20T14:00:00",
                "status": "CONFIRMED",
                "price": 1450,
                "cabin": "economy",
                "seat": "8C",
            },
        ],
        "count": 2,
        "userId": user_id,
        "source": "simulated",
        "warning": _degraded_warning(),
    }


def _exec_get_order_detail(order_id: str) -> Dict[str, Any]:
    """Retrieve full order detail — same as get_order but with richer context."""
    return _exec_get_order(order_id)


def _verify_order_ownership(order_id: str, user_id: str) -> bool:
    """Verify that an order belongs to the caller.

    ``/api/orders`` and ``/api/orders/all`` are already scoped to the JWT
    principal, so "present in the caller's own order list" *is* the ownership
    proof.  We deliberately do **not** compare ``OrderVO.userId`` (a numeric DB
    id) against ``user_id`` (the JWT ``sub`` / public id) — they live in
    different id spaces, and that comparison always failed.
    """
    numeric_id = _resolve_order_id(order_id)
    if numeric_id is None:
        logger.warning("Ownership check failed: unknown order reference %s", order_id)
        return False

    payload = _backend_get(f"/api/orders/{numeric_id}")
    if isinstance(payload, dict) and payload.get("id") is not None:
        # The backend resolved the order for *this* principal (a foreign id
        # would have produced 403/404), so ownership is established.
        return True

    # Fall back to the caller's own order list.
    list_payload = _backend_get("/api/orders/all")
    items, _total = _extract_items(list_payload)
    for item in items:
        for candidate in _order_ref_candidates(item):
            if candidate == str(numeric_id):
                return True

    logger.warning("Ownership check failed: order %s not in caller's order list", order_id)
    return False


def _exec_refund_order(order_id: str, user_id: str = "", reason: str = "") -> Dict[str, Any]:
    """Request a refund — verifies ownership, then POSTs to the backend.

    ``RefundRequest`` only carries ``reason``; the order comes from the path and
    the user from the JWT.  A failed POST is reported as an error, never as a
    fabricated success.
    """
    numeric_id = _resolve_order_id(order_id)
    if numeric_id is None:
        return {
            "error": "ORDER_NOT_FOUND",
            "message": f"无法找到订单 {order_id}，请确认订单号是否正确。",
            "orderId": order_id,
        }
    if not _verify_order_ownership(str(numeric_id), user_id):
        return {
            "error": "UNAUTHORIZED",
            "message": f"订单 {order_id} 不属于当前用户，无法操作。",
            "orderId": order_id,
        }

    body: Dict[str, Any] = {}
    if reason:
        body["reason"] = reason
    _pop_backend_error()  # discard any stale message from earlier calls
    result = _backend_post(f"/api/orders/{numeric_id}/refund", json_body=body)
    if isinstance(result, dict) and result.get("id") is not None:
        order = _map_order_vo(result)
        return {
            "orderId": order.get("orderId"),
            "orderNo": order.get("orderNo"),
            "refundStatus": order.get("status"),
            "message": "退票申请已提交，等待管理员审核后原路退款。",
            "reason": reason or "用户申请",
        }

    backend_error = _pop_backend_error()
    return {
        "error": "REFUND_FAILED",
        "message": backend_error
        or "退票申请提交失败，订单服务暂时不可用，请稍后重试或联系人工客服。",
        "orderId": order_id,
        "backendMessage": backend_error,
    }


def _exec_change_order(order_id: str, user_id: str = "", new_flight_no: str = "", reason: str = "") -> Dict[str, Any]:
    """Request a flight change — resolves the new flight/seat, then POSTs.

    ``ChangeRequest`` requires ``newFlightId`` + ``newSeatId`` (both numeric),
    so the flight number the user knows has to be resolved to a flight id and
    an available seat id first.  Any resolution failure is returned as a
    structured error instead of a fabricated success.
    """
    numeric_id = _resolve_order_id(order_id)
    if numeric_id is None:
        return {
            "error": "ORDER_NOT_FOUND",
            "message": f"无法找到订单 {order_id}，请确认订单号是否正确。",
            "orderId": order_id,
        }
    if not _verify_order_ownership(str(numeric_id), user_id):
        return {
            "error": "UNAUTHORIZED",
            "message": f"订单 {order_id} 不属于当前用户，无法操作。",
            "orderId": order_id,
        }

    current = _backend_get(f"/api/orders/{numeric_id}")
    if not isinstance(current, dict) or current.get("id") is None:
        return {
            "error": "ORDER_NOT_FOUND",
            "message": f"无法读取订单 {order_id} 的当前信息，请稍后重试。",
            "orderId": order_id,
        }

    new_flight_no = (new_flight_no or "").strip().upper()
    if not new_flight_no:
        return {"error": "INVALID_ARGUMENT", "message": "请提供要改签的新航班号。"}

    departure_time = str(current.get("departureTime") or "")
    travel_date = departure_time[:10] if len(departure_time) >= 10 else ""
    flight_id = _resolve_flight_id(new_flight_no, travel_date)
    if flight_id is None:
        return {
            "error": "FLIGHT_NOT_FOUND",
            "message": f"没有查到航班 {new_flight_no}"
            + (f"（{travel_date}）" if travel_date else "")
            + " 的可预订信息，请确认航班号或日期。",
            "orderId": order_id,
            "newFlightNo": new_flight_no,
        }

    seat_id = _resolve_available_seat_id(flight_id)
    if seat_id is None:
        return {
            "error": "NO_SEAT_AVAILABLE",
            "message": f"航班 {new_flight_no} 已无可改签的空余座位，请选择其他航班。",
            "orderId": order_id,
            "newFlightNo": new_flight_no,
        }

    body: Dict[str, Any] = {"newFlightId": flight_id, "newSeatId": seat_id}
    if reason:
        body["reason"] = reason
    _pop_backend_error()  # discard any stale message from earlier calls
    result = _backend_post(f"/api/orders/{numeric_id}/change", json_body=body)
    if isinstance(result, dict) and result.get("id") is not None:
        order = _map_order_vo(result)
        return {
            "orderId": order.get("orderId"),
            "orderNo": order.get("orderNo"),
            "changeStatus": order.get("status"),
            "newFlightNo": new_flight_no,
            "newSeatNo": order.get("seatNo"),
            "reason": reason or "用户申请改签",
            "message": "改签申请已提交，请以订单最终状态为准。",
        }

    backend_error = _pop_backend_error()
    return {
        "error": "CHANGE_FAILED",
        "message": backend_error
        or "改签申请提交失败，订单服务暂时不可用，请稍后重试或联系人工客服。",
        "orderId": order_id,
        "newFlightNo": new_flight_no,
        "backendMessage": backend_error,
    }


def _resolve_flight_id(flight_no: str, travel_date: str) -> Optional[int]:
    """Resolve a flight number (+ optional date) to the backend's numeric id."""
    params: Dict[str, Any] = {"flightNo": flight_no}
    if travel_date:
        params["date"] = travel_date
    payload = _backend_get("/api/flights/search", params=params)
    items, _total = _extract_items(payload)
    if not items:
        return None
    # Prefer an exact flightNo match; the search may also match by route.
    for item in items:
        if str(item.get("flightNo", "")).upper() == flight_no:
            flight_id = item.get("id")
            return int(flight_id) if flight_id is not None else None
    flight_id = items[0].get("id")
    return int(flight_id) if flight_id is not None else None


def _resolve_available_seat_id(flight_id: int) -> Optional[int]:
    """Pick the first seat on *flight_id* whose status is AVAILABLE."""
    payload = _backend_get(f"/api/flights/detail/{flight_id}/seats")
    items, _total = _extract_items(payload)
    for seat in items:
        status = str(seat.get("status") or "").upper()
        if status in ("AVAILABLE", "1"):
            seat_id = seat.get("id")
            if seat_id is not None:
                return int(seat_id)
    return None


def _exec_get_queue_status(user_id: str = "") -> Dict[str, Any]:
    """Get waitlist status — tries backend first."""
    result = _backend_get("/api/waiting/my-status")
    items, _total = _extract_items(result)
    if items:
        active = [
            entry
            for entry in items
            if str(entry.get("status") or "").upper() in ("WAITING", "NOTIFIED")
        ]
        entry = active[0] if active else items[0]
        return {
            "status": entry.get("status"),
            "flightNo": entry.get("flightNo"),
            "position": entry.get("position"),
            "waitingAhead": entry.get("waitingAhead"),
            "estimatedWaitHours": entry.get("estimatedWaitHours"),
            "availableSeats": entry.get("availableSeats"),
            "queueId": entry.get("queueId"),
            "entries": items,
            "count": len(items),
        }
    if result is not None and isinstance(result, (list, dict)):
        return {
            "status": "NONE",
            "entries": [],
            "count": 0,
            "message": "当前没有候补排队记录。",
        }

    # Fallback simulated data
    import random
    return {
        "userId": user_id,
        "position": random.randint(1, 20),
        "totalWaiting": random.randint(10, 50),
        "estimatedWaitMinutes": random.randint(5, 60),
        "status": "WAITING",
        "lastUpdated": "2025-06-13T10:00:00Z",
        "source": "simulated",
        "warning": "后端排队服务不可用，以上为演示数据。",
    }


def _exec_get_member_info(user_id: str = "") -> Dict[str, Any]:
    """Retrieve member details — tries backend, falls back to simulation.

    The backend exposes the current user's membership at
    ``GET /api/user/member`` (UserController.getMemberInfo), scoped by the JWT
    — there is no ``/api/members/{id}`` route.
    """
    result = _backend_get("/api/user/member")
    if isinstance(result, dict) and result:
        return result
    if isinstance(result, dict):
        # Envelope unwrapped to an empty dict — the backend answered, but the
        # account has no membership row.  Say so instead of inventing one.
        return {
            "userId": user_id,
            "memberLevel": "BRONZE",
            "message": "当前账号暂无会员信息。",
        }

    # Fallback simulated data
    return {
        "userId": user_id,
        "level": "金卡会员",
        "points": 28500,
        "pointsToNextLevel": 21500,
        "nextLevel": "白金会员",
        "discountRate": 0.88,
        "benefits": ["1.5倍积分", "优先登机", "免费选座", "贵宾休息室"],
        "memberSince": "2022-03-15",
        "source": "simulated",
        "warning": "后端会员服务不可用，以上为演示数据，不代表真实会员权益。",
    }


def _exec_get_flight_info(flight_number: str) -> Dict[str, Any]:
    """Get flight info from the Java backend, or clearly-labelled simulation."""
    try:
        info = backend_flight_client.get_flight_info(flight_number)
        if info:
            return {**info, "source": "backend"}
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.warning("get_flight_info via backend failed: %s", exc)
    except Exception as exc:
        logger.warning("get_flight_info via backend failed unexpectedly: %s", exc)

    return {
        "flightNo": flight_number,
        "airline": "中国国际航空",
        "aircraft": "Boeing 737-800",
        "departureTime": "08:30",
        "arrivalTime": "10:50",
        "duration": "2h20m",
        "status": "ON_TIME",
        "source": "simulated",
        "warning": "航班信息服务不可用，以上为演示数据。",
    }


def _exec_get_flight_status(flight_number: str, date: Optional[str] = None) -> Dict[str, Any]:
    """Get flight status from the Java backend, or clearly-labelled simulation."""
    try:
        track = backend_flight_client.track_flight(flight_number)
        if track:
            result = {**track, "source": "backend"}
            if date:
                result["requestedDate"] = date
            return result
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.warning("get_flight_status via backend failed: %s", exc)
    except Exception as exc:
        logger.warning("get_flight_status via backend failed unexpectedly: %s", exc)

    return {
        "flightNo": flight_number,
        "status": "ON_TIME",
        "departureGate": "A12",
        "estimatedDeparture": "08:30",
        "weatherCondition": "晴",
        "source": "simulated",
        "warning": "航班状态服务不可用，以上为演示数据，不是实时状态。",
    }


# ---------------------------------------------------------------------------
# Time tool executors
# ---------------------------------------------------------------------------


def _resolve_timezone(tz_input: Optional[str]) -> str:
    """Resolve a timezone string to an IANA name.

    Accepts IANA names directly (e.g. 'Asia/Shanghai') or Chinese city names
    from the _COMMON_TIMEZONES map.  Falls back to the input string itself
    so that ZoneInfo can raise a clear error if invalid.
    """
    if not tz_input:
        return "Asia/Shanghai"
    if tz_input in _COMMON_TIMEZONES:
        return _COMMON_TIMEZONES[tz_input]
    return tz_input


def _exec_get_current_time(timezone: Optional[str] = None) -> Dict[str, Any]:
    """Return the current date/time in the requested timezone."""
    try:
        from zoneinfo import ZoneInfo

        tz_name = _resolve_timezone(timezone)
        tz = ZoneInfo(tz_name)
        now = datetime.now(tz=tz)
        return {
            "datetime": now.isoformat(timespec="seconds"),
            "date": now.strftime("%Y-%m-%d"),
            "time": now.strftime("%H:%M:%S"),
            "weekday": ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][now.weekday()],
            "timezone": tz_name,
            "utcOffset": now.strftime("%z"),
            "unixTimestamp": int(now.timestamp()),
        }
    except Exception as exc:
        logger.warning("get_current_time failed: %s", exc)
        # Fallback to UTC.  Use the module-level _UTC_TZ constant because the
        # ``timezone`` parameter shadows the imported ``timezone`` class here.
        now = datetime.now(tz=_UTC_TZ)
        return {
            "datetime": now.isoformat(timespec="seconds"),
            "date": now.strftime("%Y-%m-%d"),
            "time": now.strftime("%H:%M:%S"),
            "weekday": ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"][now.weekday()],
            "timezone": "UTC",
            "utcOffset": "+0000",
            "unixTimestamp": int(now.timestamp()),
            "warning": f"Invalid timezone '{timezone}', returned UTC instead.",
        }


def _exec_convert_time(
    datetime_str: str,
    from_timezone: str,
    to_timezone: str,
) -> Dict[str, Any]:
    """Convert a datetime from one timezone to another."""
    from zoneinfo import ZoneInfo

    src_tz_name = _resolve_timezone(from_timezone)
    dst_tz_name = _resolve_timezone(to_timezone)

    try:
        src_tz = ZoneInfo(src_tz_name)
        dst_tz = ZoneInfo(dst_tz_name)
    except Exception as exc:
        return {"error": "INVALID_TIMEZONE", "message": f"无效时区: {exc}"}

    # Parse the input datetime.  Accept "YYYY-MM-DD" or "YYYY-MM-DDTHH:MM:SS".
    try:
        # Try full ISO first, fall back to date-only.
        try:
            naive = datetime.fromisoformat(datetime_str)
        except ValueError:
            naive = datetime.strptime(datetime_str, "%Y-%m-%d")
    except ValueError as exc:
        return {"error": "INVALID_DATETIME", "message": f"无法解析时间 '{datetime_str}': {exc}"}

    localized = naive.replace(tzinfo=src_tz)
    converted = localized.astimezone(dst_tz)

    return {
        "originalDatetime": localized.isoformat(timespec="seconds"),
        "originalTimezone": src_tz_name,
        "convertedDatetime": converted.isoformat(timespec="seconds"),
        "convertedTimezone": dst_tz_name,
        "convertedDate": converted.strftime("%Y-%m-%d"),
        "convertedTime": converted.strftime("%H:%M:%S"),
        "convertedWeekday": ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][converted.weekday()],
        "timeDifferenceHours": (converted.utcoffset() - localized.utcoffset()).total_seconds() / 3600,
    }


def _exec_calculate_date_diff(
    start_date: str,
    end_date: Optional[str] = None,
    offset_days: Optional[int] = None,
) -> Dict[str, Any]:
    """Calculate the difference in days between two dates, or apply an offset."""
    try:
        start = datetime.strptime(start_date, "%Y-%m-%d").date()
    except ValueError as exc:
        return {"error": "INVALID_DATE", "message": f"无法解析日期 '{start_date}': {exc}"}

    # Offset mode: add N days to start_date
    if offset_days is not None:
        result = start + timedelta(days=offset_days)
        return {
            "mode": "offset",
            "startDate": start.isoformat(),
            "offsetDays": offset_days,
            "resultDate": result.isoformat(),
            "weekday": ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][result.weekday()],
        }

    # Diff mode: compute the gap between start_date and end_date
    if end_date is None:
        return {"error": "MISSING_PARAMETER", "message": "需要提供 end_date 或 offset_days 之一。"}
    try:
        end = datetime.strptime(end_date, "%Y-%m-%d").date()
    except ValueError as exc:
        return {"error": "INVALID_DATE", "message": f"无法解析日期 '{end_date}': {exc}"}

    delta = (end - start).days
    return {
        "mode": "diff",
        "startDate": start.isoformat(),
        "endDate": end.isoformat(),
        "daysBetween": delta,
        "inclusiveDays": delta + 1,
        "direction": "future" if delta >= 0 else "past",
    }


# ---------------------------------------------------------------------------
# Order-filtering tool executors
# ---------------------------------------------------------------------------


def _exec_get_orders_by_status(status: str, user_id: str = "") -> Dict[str, Any]:
    """List a user's orders filtered by status.

    ``OrderController.myOrders`` only accepts ``page``/``size`` — it ignores a
    ``?status=`` parameter, so the filter has to happen client-side.
    """
    norm_status = (status or "").upper().strip()
    payload = _backend_get("/api/orders")
    if isinstance(payload, (list, dict)):
        items, _total = _extract_items(payload)
        orders = [_map_order_vo(item) for item in items]
        filtered = [
            order
            for order in orders
            if str(order.get("status") or "").upper() == norm_status
        ]
        return {"orders": filtered, "count": len(filtered), "status": norm_status}

    # Fallback: filter the simulated list
    simulated = _exec_get_my_orders(user_id).get("orders", [])
    filtered = [o for o in simulated if str(o.get("status", "")).upper() == norm_status]
    return {
        "orders": filtered,
        "count": len(filtered),
        "status": norm_status,
        "source": "simulated",
        "warning": _degraded_warning(),
    }


def _exec_get_orders_by_date_range(
    start_date: str, end_date: str, user_id: str = ""
) -> Dict[str, Any]:
    """List a user's orders whose departure time falls within [start_date, end_date].

    As with status filtering, the backend does not support date query params on
    ``/api/orders``; the range is applied client-side over ``departureTime``.
    """
    try:
        start_dt = datetime.strptime(start_date, "%Y-%m-%d").date()
        end_dt = datetime.strptime(end_date, "%Y-%m-%d").date()
    except (ValueError, TypeError) as exc:
        return {"error": "INVALID_DATE", "message": f"无法解析日期范围: {exc}"}

    payload = _backend_get("/api/orders")
    if isinstance(payload, (list, dict)):
        items, _total = _extract_items(payload)
        orders = [_map_order_vo(item) for item in items]
        filtered: List[Dict[str, Any]] = []
        for order in orders:
            departure = order.get("departureTime")
            if not departure:
                continue
            try:
                dep_date = datetime.fromisoformat(str(departure)).date()
            except ValueError:
                continue
            if start_dt <= dep_date <= end_dt:
                filtered.append(order)
        return {
            "orders": filtered,
            "count": len(filtered),
            "range": [start_date, end_date],
        }

    # Fallback: filter simulated data by parsing departureTime
    simulated = _exec_get_my_orders(user_id).get("orders", [])
    filtered = []
    for o in simulated:
        dep = o.get("departureTime", "")
        try:
            dep_date = datetime.fromisoformat(dep).date()
        except (ValueError, TypeError):
            continue
        if start_dt <= dep_date <= end_dt:
            filtered.append(o)
    return {
        "orders": filtered,
        "count": len(filtered),
        "range": [start_date, end_date],
        "source": "simulated",
        "warning": _degraded_warning(),
    }


# ---------------------------------------------------------------------------
# Flight extension tool executors
# ---------------------------------------------------------------------------


def _exec_get_transfer_flights(
    from_place: str,
    transfer: str,
    to_place: str,
    min_transfer_hours: Optional[float] = None,
    max_transfer_hours: Optional[float] = None,
) -> Dict[str, Any]:
    """Search connecting itineraries on the Java backend, or simulated data.

    ``min_transfer_hours`` / ``max_transfer_hours`` describe the acceptable
    layover window; the backend returns every connecting itinerary for the
    route, so the window is applied here against ``connectionMinutes``.
    """
    min_minutes = float(min_transfer_hours) * 60 if min_transfer_hours is not None else 120.0
    max_minutes = float(max_transfer_hours) * 60 if max_transfer_hours is not None else 300.0

    try:
        itineraries, date_used = backend_flight_client.find_upcoming_transit_flights(
            _city_to_iata(from_place),
            _city_to_iata(to_place),
            via=_city_to_iata(transfer) if transfer else None,
        )
        if itineraries:
            matched = [
                it for it in itineraries
                if isinstance(it.get("connectionMinutes"), (int, float))
                and min_minutes <= float(it["connectionMinutes"]) <= max_minutes
            ]
            # The backend has real itineraries for this route; if none of them
            # fit the requested layover window, say so instead of inventing a
            # flight that does not exist.
            return {
                "flights": matched,
                "count": len(matched),
                "transfer": transfer,
                "date": date_used,
                "source": "backend",
                "totalItineraries": len(itineraries),
                "layoverWindowHours": [min_minutes / 60, max_minutes / 60],
                "note": (
                    f"{len(matched)} of {len(itineraries)} backend itineraries on "
                    f"{date_used} fall inside the {min_minutes / 60}-{max_minutes / 60}h "
                    "layover window."
                ),
            }
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.warning("get_transfer_flights via backend failed: %s", exc)
    except Exception as exc:
        logger.warning("get_transfer_flights via backend failed unexpectedly: %s", exc)

    # Fallback simulated data
    return {
        "flights": [
            {
                "firstLeg": {
                    "flightNo": "CA1234",
                    "from": from_place,
                    "to": transfer,
                    "departure": "08:00",
                    "arrival": "10:30",
                },
                "secondLeg": {
                    "flightNo": "CZ5678",
                    "from": transfer,
                    "to": to_place,
                    "departure": "13:00",
                    "arrival": "16:30",
                },
                "transferCity": transfer,
                "transferTimeHours": 2.5,
                "totalPrice": 1880,
            }
        ],
        "count": 1,
        "transfer": transfer,
        "source": "simulated",
        "warning": "中转航班服务不可用，以上为演示数据。",
    }


def _exec_get_cheapest_flights(
    departure: str,
    destination: str,
    date: str,
    top_n: Optional[int] = None,
) -> Dict[str, Any]:
    """Find the cheapest flights for a route/date, sorted by price ascending."""
    n = max(1, min(int(top_n) if top_n is not None else 3, 10))

    # Reuse the search_flights executor to get the candidate list
    base = _exec_search_flights(departure=departure, destination=destination, date=date)
    flights = base.get("flights", [])

    def _price_key(f: Dict[str, Any]) -> float:
        return float(f.get("economyPrice") or f.get("price") or 999999)

    flights_sorted = sorted(flights, key=_price_key)[:n]
    return {
        "flights": flights_sorted,
        "count": len(flights_sorted),
        "departure": departure,
        "destination": destination,
        "date": date,
    }


def _exec_get_flight_delay_stats(
    flight_number: Optional[str] = None,
    departure: Optional[str] = None,
    destination: Optional[str] = None,
    days: Optional[int] = None,
) -> Dict[str, Any]:
    """Get delay statistics for a flight or route over a recent lookback window.

    The Java backend has no delay-statistics endpoint, so this executor always
    derives the numbers locally from a deterministic seed (stable per flight /
    route). The result is explicitly marked ``source: "simulated"`` so the LLM
    cannot present it as measured operational data. We deliberately skip the
    backend round-trip entirely: probing ``/api/flights/delay-stats`` would 404
    on every call and spam the logs without ever succeeding.
    """
    lookback = max(1, min(int(days) if days is not None else 30, 90))

    # Fallback simulated statistics (deterministic per flight_number/route)
    import hashlib

    seed_str = flight_number or f"{departure}-{destination}"
    seed = int(hashlib.md5(seed_str.encode("utf-8")).hexdigest()[:8], 16)
    avg_delay_min = seed % 25  # 0-24 minutes
    on_time_rate = round(0.95 - (seed % 20) / 100.0, 3)  # 0.75-0.95
    worst_delay_min = (seed % 90) + 30  # 30-119 minutes

    return {
        "flightNumber": flight_number,
        "route": f"{departure} → {destination}" if departure and destination else None,
        "lookbackDays": lookback,
        "averageDelayMinutes": avg_delay_min,
        "onTimeRate": on_time_rate,
        "worstDelayMinutes": worst_delay_min,
        "cancelledCount": seed % 3,
        "sampleSize": lookback,
        "source": "simulated",
        "warning": "后端未提供延误统计接口，以上为演示数据，不是真实统计数据。",
    }


# A small built-in airline lookup table for the get_airline_info fallback.
_AIRLINE_DB: List[Dict[str, str]] = [
    {"iata": "CA", "icao": "CCA", "name": "Air China", "nameCn": "中国国际航空", "country": "中国", "hub": "PEK", "punctualityRate": 0.92},
    {"iata": "MU", "icao": "CES", "name": "China Eastern", "nameCn": "中国东方航空", "country": "中国", "hub": "PVG", "punctualityRate": 0.88},
    {"iata": "CZ", "icao": "CSN", "name": "China Southern", "nameCn": "中国南方航空", "country": "中国", "hub": "CAN", "punctualityRate": 0.86},
    {"iata": "HU", "icao": "CHH", "name": "Hainan Airlines", "nameCn": "海南航空", "country": "中国", "hub": "HAK", "punctualityRate": 0.90},
    {"iata": "FM", "icao": "CSH", "name": "Shanghai Airlines", "nameCn": "上海航空", "country": "中国", "hub": "PVG", "punctualityRate": 0.87},
    {"iata": "ZH", "icao": "CSZ", "name": "Shenzhen Airlines", "nameCn": "深圳航空", "country": "中国", "hub": "SZX", "punctualityRate": 0.89},
    {"iata": "3U", "icao": "CSC", "name": "Sichuan Airlines", "nameCn": "四川航空", "country": "中国", "hub": "CTU", "punctualityRate": 0.91},
    {"iata": "MF", "icao": "CXA", "name": "XiamenAir", "nameCn": "厦门航空", "country": "中国", "hub": "XMN", "punctualityRate": 0.90},
    {"iata": "JL", "icao": "JAL", "name": "Japan Airlines", "nameCn": "日本航空", "country": "日本", "hub": "HND", "punctualityRate": 0.94},
    {"iata": "NH", "icao": "ANA", "name": "All Nippon Airways", "nameCn": "全日空", "country": "日本", "hub": "HND", "punctualityRate": 0.95},
    {"iata": "KE", "icao": "KAL", "name": "Korean Air", "nameCn": "大韩航空", "country": "韩国", "hub": "ICN", "punctualityRate": 0.91},
    {"iata": "OZ", "icao": "AAR", "name": "Asiana Airlines", "nameCn": "韩亚航空", "country": "韩国", "hub": "ICN", "punctualityRate": 0.89},
    {"iata": "SQ", "icao": "SIA", "name": "Singapore Airlines", "nameCn": "新加坡航空", "country": "新加坡", "hub": "SIN", "punctualityRate": 0.93},
    {"iata": "EK", "icao": "UAE", "name": "Emirates", "nameCn": "阿联酋航空", "country": "阿联酋", "hub": "DXB", "punctualityRate": 0.92},
    {"iata": "BA", "icao": "BAW", "name": "British Airways", "nameCn": "英国航空", "country": "英国", "hub": "LHR", "punctualityRate": 0.78},
    {"iata": "LH", "icao": "DLH", "name": "Lufthansa", "nameCn": "汉莎航空", "country": "德国", "hub": "FRA", "punctualityRate": 0.85},
    {"iata": "AF", "icao": "AFR", "name": "Air France", "nameCn": "法国航空", "country": "法国", "hub": "CDG", "punctualityRate": 0.82},
    {"iata": "AA", "icao": "AAL", "name": "American Airlines", "nameCn": "美国航空", "country": "美国", "hub": "DFW", "punctualityRate": 0.80},
    {"iata": "UA", "icao": "UAL", "name": "United Airlines", "nameCn": "美联航", "country": "美国", "hub": "ORD", "punctualityRate": 0.81},
]


def _exec_get_airline_info(query: str) -> Dict[str, Any]:
    """Look up airline information by IATA/ICAO code or name (Chinese/English).

    The backend exposes no airline directory endpoint, so this resolves purely
    against the built-in ``_AIRLINE_DB`` table. Results are tagged
    ``source: "local_db"`` to make clear they are static reference data rather
    than live operational data.
    """
    q = query.strip()
    if not q:
        return {"error": "EMPTY_QUERY", "message": "查询不能为空。"}

    # Fallback to the local airline DB
    q_upper = q.upper()
    for airline in _AIRLINE_DB:
        if (
            airline["iata"].upper() == q_upper
            or airline["icao"].upper() == q_upper
            or airline["name"].lower() == q.lower()
            or airline["nameCn"] == q
            or q in airline["nameCn"]
            or q.lower() in airline["name"].lower()
        ):
            return {**airline, "source": "local_db"}

    return {
        "error": "NOT_FOUND",
        "message": f"未找到与 '{q}' 匹配的航司信息。",
        "query": q,
    }


# ---------------------------------------------------------------------------
# Weather tool executor (reuses FlightTicketMCP wrapper)
# ---------------------------------------------------------------------------


def _exec_get_weather_by_city(
    city: str,
    start_date: Optional[str] = None,
    end_date: Optional[str] = None,
) -> Dict[str, Any]:
    """Get weather for a city from open-meteo (via weather_service).

    The result shape mirrors what this executor returned historically:
    ``current`` holds the reading and ``forecast`` holds a single projected row.
    open-meteo's ``current`` block has no multi-day semantics, so the forecast
    row is derived from the same reading and explicitly labelled as such rather
    than presented as a measured forecast.
    """
    try:
        from app.services.weather_service import get_weather_for_city

        reading = get_weather_for_city(city, start_date, end_date)
        temperature = reading.get("temperature")
        condition = reading.get("condition")
        humidity = reading.get("humidity")

        result: Dict[str, Any] = {
            "city": city,
            "current": {
                "temperature": temperature,
                "condition": condition,
                "humidity": humidity,
            },
            "forecast": [
                {
                    "date": start_date or today_cst_str(),
                    "high": temperature,
                    "low": temperature,
                    "condition": condition,
                    "derivedFromCurrent": True,
                }
            ],
            "source": reading.get("source", "unknown"),
        }
        if reading.get("unavailable"):
            result["unavailable"] = True
            result["warning"] = reading.get("note")
        return result
    except Exception as exc:
        logger.warning("get_weather_by_city failed: %s", exc)

    # Fallback simulated weather
    import random

    conditions = ["晴", "多云", "阴", "小雨", "中雨", "雷阵雨", "雪"]
    cond = random.choice(conditions)
    return {
        "city": city,
        "current": {
            "temperature": random.randint(15, 32),
            "condition": cond,
            "humidity": random.randint(40, 90),
            "windSpeed": random.randint(1, 20),
        },
        "forecast": [
            {
                "date": (start_date or today_cst_str()),
                "high": random.randint(20, 35),
                "low": random.randint(8, 20),
                "condition": random.choice(conditions),
            }
        ],
        "source": "simulated",
        "warning": "天气服务不可用，以上为演示数据。",
    }


# ---------------------------------------------------------------------------
# RAG knowledge-base retrieval tool executor
# ---------------------------------------------------------------------------


def _exec_rag_search(query: str, category: Optional[str] = None) -> Dict[str, Any]:
    """执行 RAG 知识库检索。

    被设计为通过 BaseAgent 的 tool calling 机制调用（tool.fn(**args)），
    因此参数签名与 TOOL_SCHEMAS["rag_search"].parameters 对齐：
    - query: 知识库检索查询文本（必填）
    - category: 可选的知识分类过滤

    迭代限制：单次 agent 调用过程中最多真正查询 MAX_RAG_TOOL_CALLS 次，
    超过后返回"已达到知识库检索上限"提示，防止 LLM 递归调用导致成本失控。
    """
    import time

    if not query:
        return {"error": "query parameter is required"}

    # 迭代限制检查（延迟导入以避免循环依赖）
    try:
        from app.rag.langgraph_nodes import MAX_RAG_TOOL_CALLS
    except ImportError:
        MAX_RAG_TOOL_CALLS = 3
    current_count = _rag_tool_call_counter.get()
    if current_count >= MAX_RAG_TOOL_CALLS:
        logger.warning(
            "rag_search call limit reached: %d/%d, returning limit message",
            current_count, MAX_RAG_TOOL_CALLS,
        )
        return {
            "answer": "已达到知识库检索上限，请基于已获取的信息回答用户，或建议联系人工客服获取更多帮助。",
            "sources": None,
            "chunk_count": 0,
            "used_knowledge": False,
            "limit_reached": True,
        }

    # 递增计数器（在真正查询前递增，确保并发/递归调用也被计入）
    _rag_tool_call_counter.set(current_count + 1)

    start_time = time.time()
    success = False
    try:
        from app.rag.service import get_rag_service
        rag_service = get_rag_service()

        # 检查 RAG 是否已初始化
        stats = rag_service.get_stats()
        if not stats.get("initialized"):
            # 尝试自动初始化
            init_result = rag_service.initialize()
            if init_result.get("status") not in ("success", "already_initialized"):
                return {"error": "knowledge base not initialized", "answer": None}

        # 执行查询（category 暂未透传到 RAGService.query，保留参数以兼容工具 schema）
        result = rag_service.query(query)
        success = True
        return {
            "answer": result.get("answer", ""),
            "sources": result.get("sources"),
            "chunk_count": result.get("chunk_count", 0),
            "used_knowledge": result.get("used_knowledge", False),
        }
    except Exception as e:
        logger.error(f"rag_search tool failed: {e}")
        return {"error": str(e), "answer": None}
    finally:
        # 记录 Prometheus 指标
        try:
            latency = time.time() - start_time
            from app.rag.monitoring import (
                RAG_TOOL_CALLS_TOTAL,
                RAG_TOOL_CALL_LATENCY_SECONDS,
                RAG_TOOL_SLOW_CALLS_TOTAL,
            )
            RAG_TOOL_CALLS_TOTAL.labels(status="success" if success else "error").inc()
            RAG_TOOL_CALL_LATENCY_SECONDS.observe(latency)
            if latency > 10.0:
                RAG_TOOL_SLOW_CALLS_TOTAL.inc()
                logger.warning(
                    "Slow rag_search tool call: latency=%.2fs, query=%s",
                    latency, query[:100],
                )
        except ImportError:
            pass  # monitoring 模块不可用时静默跳过


# Map tool names -> executor callables
TOOL_EXECUTORS: Dict[str, Callable] = {
    "search_flights": _exec_search_flights,
    "get_order": _exec_get_order,
    "get_my_orders": _exec_get_my_orders,
    "get_order_detail": _exec_get_order_detail,
    "refund_order": _exec_refund_order,
    "change_order": _exec_change_order,
    "get_queue_status": _exec_get_queue_status,
    "get_member_info": _exec_get_member_info,
    "get_flight_info": _exec_get_flight_info,
    "get_flight_status": _exec_get_flight_status,
    # Time tools
    "get_current_time": _exec_get_current_time,
    "convert_time": _exec_convert_time,
    "calculate_date_diff": _exec_calculate_date_diff,
    # Order filtering tools
    "get_orders_by_status": _exec_get_orders_by_status,
    "get_orders_by_date_range": _exec_get_orders_by_date_range,
    # Flight extension tools
    "get_transfer_flights": _exec_get_transfer_flights,
    "get_cheapest_flights": _exec_get_cheapest_flights,
    "get_flight_delay_stats": _exec_get_flight_delay_stats,
    "get_airline_info": _exec_get_airline_info,
    # Weather tool
    "get_weather_by_city": _exec_get_weather_by_city,
    # RAG knowledge-base retrieval tool
    "rag_search": _exec_rag_search,
}

# Map agent types -> relevant tool names
AGENT_TOOLS: Dict[str, List[str]] = {
    "flight_search": [
        "search_flights",
        "get_flight_info",
        "get_flight_status",
        "get_current_time",
        "convert_time",
        "get_cheapest_flights",
        "get_transfer_flights",
        "get_flight_delay_stats",
        "get_airline_info",
        "get_weather_by_city",
    ],
    "booking": [
        "search_flights",
        "get_order",
        "get_flight_info",
        "get_order_detail",
        "get_current_time",
        "calculate_date_diff",
        "get_cheapest_flights",
        "get_airline_info",
        "rag_search",
    ],
    "support": [
        "get_my_orders",
        "get_order",
        "get_order_detail",
        "refund_order",
        "change_order",
        "get_queue_status",
        "get_flight_status",
        "get_flight_info",
        "get_current_time",
        "calculate_date_diff",
        "get_orders_by_status",
        "get_orders_by_date_range",
        "rag_search",
    ],
    "travel_planner": [
        "search_flights",
        "get_flight_info",
        "get_flight_status",
        "get_current_time",
        "convert_time",
        "calculate_date_diff",
        "get_transfer_flights",
        "get_cheapest_flights",
        "get_weather_by_city",
        "get_airline_info",
        "get_flight_delay_stats",
        "rag_search",
    ],
    "member_concierge": [
        "get_member_info",
        "get_order",
        "get_my_orders",
        "get_orders_by_status",
        "get_orders_by_date_range",
        "get_current_time",
        "rag_search",
    ],
    "operations_monitor": [
        "get_flight_status",
        "get_flight_info",
        "get_current_time",
        "convert_time",
        "get_flight_delay_stats",
        "get_weather_by_city",
    ],
    "general": [
        "get_current_time",
        "convert_time",
        "calculate_date_diff",
        "get_airline_info",
        "get_weather_by_city",
        "rag_search",
    ],
}


def _with_context_user_id(fn: Callable[..., Any]) -> Callable[..., Any]:
    """Wrap a tool executor so ``user_id`` defaults to the authenticated caller.

    The LLM does not know the backend user id — it is not in the conversation and
    the user has no reason to memorise a UUID.  When ``user_id`` is omitted (it is
    now optional in every schema) the authenticated identity from
    ``user_context`` is filled in, which is also the *authoritative* one: the
    backend scopes every ``/api/**`` call by the JWT regardless of what the model
    passes.
    """
    import functools
    import inspect

    if "user_id" not in inspect.signature(fn).parameters:
        return fn

    @functools.wraps(fn)
    def wrapper(**kwargs: Any) -> Any:
        if not kwargs.get("user_id"):
            from app.agents.user_context import get_current_user_id

            kwargs["user_id"] = get_current_user_id() or ""
        return fn(**kwargs)

    return wrapper


def get_tools_for_agent(agent_type: str) -> List[Tool]:
    """Build a list of Tool objects for a given agent type."""
    tool_names = AGENT_TOOLS.get(agent_type, [])
    tools: List[Tool] = []
    for name in tool_names:
        schema_info = TOOL_SCHEMAS.get(name)
        executor = TOOL_EXECUTORS.get(name)
        if schema_info and executor:
            tools.append(Tool(
                name=name,
                description=schema_info["description"],
                schema=schema_info["parameters"],
                fn=_with_context_user_id(executor),
            ))
    return tools


def get_tool_schemas() -> Dict[str, Dict[str, Any]]:
    """Return all registered tool schemas (for documentation/debugging)."""
    return dict(TOOL_SCHEMAS)


def execute_tool(tool_name: str, **kwargs) -> Any:
    """Execute a tool by name with arbitrary keyword arguments."""
    executor = TOOL_EXECUTORS.get(tool_name)
    if not executor:
        raise ValueError(f"Unknown tool: {tool_name}")
    return executor(**kwargs)


def validate_tool_schema_executor_alignment() -> list[str]:
    """校验所有 TOOL_SCHEMAS 参数名与 TOOL_EXECUTORS 执行器签名参数名对齐。

    契约（双向）：
    * schema 里声明的每个属性，执行器都必须能接收（否则 LLM 传了会 TypeError）；
    * 执行器里**没有默认值**的参数，必须在 schema 里声明（否则 LLM 无从得知）。

    执行器带默认值的参数是内部钩子（例如 ``user_id``，由工具层从登录会话
    自动填充），LLM 不该也不需要提供，因此允许不出现在 schema 中。

    Returns:
        不匹配的工具名列表（空列表表示全部对齐）
    """
    import inspect
    mismatches = []
    for tool_name, executor in TOOL_EXECUTORS.items():
        schema = TOOL_SCHEMAS.get(tool_name)
        if not schema:
            mismatches.append(tool_name)
            continue
        schema_params = set(schema.get("parameters", {}).get("properties", {}).keys())
        sig = inspect.signature(executor)
        exec_params = {
            p.name for p in sig.parameters.values()
            if p.kind in (inspect.Parameter.POSITIONAL_OR_KEYWORD, inspect.Parameter.KEYWORD_ONLY)
        }
        exec_required = {
            p.name for p in sig.parameters.values()
            if p.kind in (inspect.Parameter.POSITIONAL_OR_KEYWORD, inspect.Parameter.KEYWORD_ONLY)
            and p.default is inspect.Parameter.empty
        }
        if not schema_params.issubset(exec_params) or not exec_required.issubset(schema_params):
            mismatches.append(tool_name)
            logger.error(
                "Tool %s schema-executor parameter mismatch: schema=%s, exec=%s, exec_required=%s",
                tool_name, sorted(schema_params), sorted(exec_params), sorted(exec_required),
            )
    return mismatches
