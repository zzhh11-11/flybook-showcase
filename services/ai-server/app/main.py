import asyncio
import hmac
import logging
import logging.config
import os
import re
import threading
import time
import uuid
from contextlib import asynccontextmanager
from typing import Optional

from fastapi import FastAPI, Request, HTTPException, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
# 容错导入：opentelemetry-instrumentation-fastapi 在 chromadb 传递依赖下
# 可能出现版本不一致，import 失败不应阻塞 app 启动。
try:
    import opentelemetry.instrumentation.fastapi as otel_fastapi
    from opentelemetry.instrumentation.fastapi import FastAPIInstrumentor
    _OTEL_FASTAPI_OK = True
except Exception as _otel_err:  # pragma: no cover - defensive
    _OTEL_FASTAPI_OK = False
    otel_fastapi = None
    FastAPIInstrumentor = None
    _OTEL_FASTAPI_ERROR = str(_otel_err)
from starlette.middleware.base import BaseHTTPMiddleware
from starlette.status import WS_1008_POLICY_VIOLATION

from app.config import settings
from app.agents.metrics import http_requests_total, http_request_duration_seconds
from app.otel import init_otel
from app.utils.timeutil import now_cst_iso
from app.routers import flight, health, metrics, ml, optimize, pricing_router, recommend, search, weather
from app.routers.mcp import router as mcp_router
from app.rag.router import router as rag_router
from app.rag.langgraph_router import router as rag_langgraph_router
from app.ws import flight_ws_router, waitlist_ws_router, payment_ws_router


# ── Demand forecast: routes supported by the frontend ────────────────────
# Limit training to these routes to keep startup time and memory usage low
# while still using the full route_master.csv for realistic demand tiers.
_DEMAND_FORECAST_ROUTES = [
    "PEK-SHA",
    "SHA-PEK",
    "PVG-CAN",
    "CAN-PVG",
    "CTU-SZX",
    "SZX-CTU",
]


# ── JSON Structured Logging (Fix #27) ───────────────────────────────────
# Configure JSON-formatted logging for production observability.
# Each log entry is a JSON object that can be ingested by Filebeat,
# Logstash, or any JSON-compatible log aggregator without additional parsing.

_JSON_LOG_CONFIG = {
    "version": 1,
    "disable_existing_loggers": False,
    "formatters": {
        "json": {
            "()": "json_log_formatter.JSONFormatter",
            "format": "%(message)s",
        },
        "standard": {
            "format": "%(asctime)s [%(levelname)s] %(name)s: %(message)s",
        },
    },
    "handlers": {
        "console_json": {
            "class": "logging.StreamHandler",
            "stream": "ext://sys.stdout",
            "formatter": "json",
        },
        "console_plain": {
            "class": "logging.StreamHandler",
            "stream": "ext://sys.stdout",
            "formatter": "standard",
        },
    },
    "root": {
        "level": "INFO",
        "handlers": ["console_json"],
    },
    "loggers": {
        "uvicorn.access": {"level": "WARNING", "propagate": False},
        "httpx": {"level": "WARNING", "propagate": False},
        "httpcore": {"level": "WARNING", "propagate": False},
        "openai": {"level": "WARNING", "propagate": False},
        "anthropic": {"level": "WARNING", "propagate": False},
    },
}

# Try to use JSON formatter; fall back to standard plain-text if not installed.
try:
    import json_log_formatter  # noqa: F401
    logging.config.dictConfig(_JSON_LOG_CONFIG)
except ImportError:
    # Remove the JSON formatter (not available) so dictConfig doesn't fail
    _JSON_LOG_CONFIG["formatters"].pop("json", None)
    _JSON_LOG_CONFIG["handlers"].pop("console_json", None)
    _JSON_LOG_CONFIG["root"]["handlers"] = ["console_plain"]
    logging.config.dictConfig(_JSON_LOG_CONFIG)

logger = logging.getLogger(__name__)
logger.info("AI Service starting — JSON structured logging enabled")

# ═══════════════════════════════════════════════════════════════════════════
# PII Redaction helpers (Fix #23)
# ═══════════════════════════════════════════════════════════════════════════

# Patterns for Chinese and international PII
_PII_PATTERNS = [
    # Chinese ID card number (18 digits, 17 + check digit or 15 old-format)
    (re.compile(r'\b[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx]\b'), '[ID_NUMBER]'),
    # Chinese mobile phone number
    (re.compile(r'\b1[3-9]\d{9}\b'), '[PHONE_NUMBER]'),
    # Chinese landline number (with optional area code)
    (re.compile(r'\b\d{3,4}-\d{7,8}\b'), '[PHONE_NUMBER]'),
    # Email addresses
    (re.compile(r'\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Z|a-z]{2,}\b'), '[EMAIL]'),
    # Chinese name patterns (surname + given name in context of "姓名", "乘客", "旅客", "联系人")
    (re.compile(r'(?:姓名|乘客|旅客|联系人|名字|用户)[：:]\s*[一-鿿]{2,4}'), lambda m: m.group().rsplit(':', 1)[0].rsplit('：', 1)[0] + '：[NAME_REDACTED]'),
    # Passport numbers (common formats)
    (re.compile(r'\b[EG]\d{7,8}\b'), '[PASSPORT_NUMBER]'),
    # Chinese bank card number (16-19 digits)
    (re.compile(r'\b\d{16,19}\b'), '[CARD_NUMBER]'),
]


def _redact_pii(text: str) -> str:
    """Redact personally identifiable information from text before sending to external LLMs."""
    if not text:
        return text
    for pattern, replacement in _PII_PATTERNS:
        if callable(replacement):
            text = pattern.sub(replacement, text)
        else:
            text = pattern.sub(replacement, text)
    return text


# ═══════════════════════════════════════════════════════════════════════════
# Prompt Injection Sanitization (Fix #24)
# ═══════════════════════════════════════════════════════════════════════════

# Patterns that attackers might use to override system instructions
_INJECTION_PATTERNS = [
    re.compile(r'(?:^|\n)\s*(?:system|instructions?|prompt|你现在的角色|新的指令|忽略|ignore|override|disregard)\s*[:：]\s*', re.IGNORECASE),
    re.compile(r'(?:^|\n)\s*\[(?:system|instructions?|prompt|角色|指令)\]\s*', re.IGNORECASE),
    re.compile(r'(?:^|\n)\s*(?:从现在开始|从今以后|你的新|you are now|your new|forget|忘记|不管).*(?:指令|角色|身份|system|role)', re.IGNORECASE),
    re.compile(r'<\s*(?:system|instructions?|prompt)\s*>', re.IGNORECASE),
    re.compile(r'(?:DAN|jailbreak)\s*(?:prompt|mode|模式)', re.IGNORECASE),
]


def _sanitize_context(context: Optional[dict]) -> Optional[dict]:
    """Sanitize user-provided context to prevent prompt injection.

    Strips known instruction-override patterns from string values.
    """
    if context is None:
        return None
    if not isinstance(context, dict):
        return None

    sanitized = {}
    for key, value in context.items():
        if isinstance(value, str):
            for pattern in _INJECTION_PATTERNS:
                value = pattern.sub('[FILTERED] ', value)
            # Truncate long string values
            if len(value) > 500:
                value = value[:500] + "..."
        elif isinstance(value, dict):
            value = _sanitize_context(value)
        elif isinstance(value, list):
            value = [_sanitize_context_item(v) for v in value[:20]]  # limit list length
        sanitized[str(key)[:100]] = value  # limit key length
    return sanitized


def _sanitize_context_item(item):
    if isinstance(item, str):
        for pattern in _INJECTION_PATTERNS:
            item = pattern.sub('[FILTERED] ', item)
        if len(item) > 500:
            item = item[:500] + "..."
        return item
    elif isinstance(item, dict):
        return _sanitize_context(item)
    elif isinstance(item, list):
        return [_sanitize_context_item(v) for v in item[:20]]
    return item


# ═══════════════════════════════════════════════════════════════════════════
# Rate Limiter (Fix #26)
# ═══════════════════════════════════════════════════════════════════════════

class RateLimiter:
    """Simple in-memory sliding-window rate limiter."""

    def __init__(self, max_calls: int, window_seconds: float = 60.0):
        self.max_calls = max_calls
        self.window = window_seconds
        self._clients: dict[str, list[float]] = {}

    def is_allowed(self, client_id: str) -> bool:
        now = time.time()
        if client_id not in self._clients:
            self._clients[client_id] = []
        # Remove expired entries
        cutoff = now - self.window
        self._clients[client_id] = [t for t in self._clients[client_id] if t > cutoff]
        if len(self._clients[client_id]) >= self.max_calls:
            return False
        self._clients[client_id].append(now)
        return True

    def cleanup(self) -> None:
        """Periodically clean up stale client entries."""
        now = time.time()
        cutoff = now - self.window * 2
        stale = [cid for cid, times in self._clients.items() if not times or times[-1] < cutoff]
        for cid in stale:
            del self._clients[cid]


# Initialize rate limiter for LLM endpoints
_llm_rate_limiter: Optional[RateLimiter] = None


def _get_rate_limiter() -> Optional[RateLimiter]:
    global _llm_rate_limiter
    limit = settings.llm_rate_limit_per_minute
    if limit <= 0:
        return None
    if _llm_rate_limiter is None:
        _llm_rate_limiter = RateLimiter(max_calls=limit, window_seconds=60.0)
    return _llm_rate_limiter


def _client_id(request: Request) -> str:
    """Best-effort client identifier for rate limiting.

    The rate limiter must NOT be keyed by the user-supplied ``session_id``
    (which an attacker can rotate on every request to bypass the limit).
    Instead we derive a stable identifier from the request's real source:
    prefer ``X-Forwarded-For`` / ``X-Real-IP`` (set by the gateway/proxy),
    falling back to the direct peer address.
    """
    fwd = request.headers.get("X-Forwarded-For")
    if fwd:
        return fwd.split(",")[0].strip()
    real = request.headers.get("X-Real-IP")
    if real:
        return real.strip()
    return request.client.host if request.client else "unknown"


# ═══════════════════════════════════════════════════════════════════════════
# Auth Middleware (Fix #5, #27)
# ═══════════════════════════════════════════════════════════════════════════

def _verify_api_key(request_or_ws) -> bool:
    """Check the X-API-Key header against the configured API key.

    SECURITY: By default, if no API key is configured, ALL requests are DENIED.
    To explicitly disable authentication (e.g. local development without
    sensitive data), set DEV_DISABLE_AUTH=1 in the environment.

    When DEV_DISABLE_AUTH=1, authentication is skipped entirely even if
    an API key is configured — this is used for local development and testing.
    """
    # Auth bypass is only permitted in explicit development mode. In any
    # deployed environment (dev_mode=False) API-key auth is ALWAYS enforced,
    # so DEV_DISABLE_AUTH can never silently disable protection in production.
    dev_disable = (
        settings.dev_mode
        and os.environ.get("DEV_DISABLE_AUTH", "").lower() in ("1", "true", "yes")
    )
    if dev_disable:
        logging.getLogger(__name__).warning(
            "DEV_DISABLE_AUTH is active: AI service API-key authentication is "
            "DISABLED. This must never be enabled outside local development."
        )
        return True  # Dev/test mode: allow all requests

    api_key = settings.api_key
    if not api_key:
        return False  # DENY by default; allow only with explicit opt-in

    # For HTTP requests
    if hasattr(request_or_ws, "headers"):
        supplied = request_or_ws.headers.get("X-API-Key", "")
        return hmac.compare_digest(supplied, api_key)

    # For WebSocket connections
    if hasattr(request_or_ws, "headers"):
        supplied = request_or_ws.headers.get("x-api-key", "")
        return hmac.compare_digest(supplied, api_key)

    return False


class AuthMiddleware(BaseHTTPMiddleware):
    """Middleware that enforces API key authentication on protected routes."""

    _PROTECTED_PREFIXES = (
        "/api/ml",
        "/api/flights",
        "/api/weather",
        "/api/recommend",
        "/api/search",
        "/api/optimize",
        "/api/mcp",       # MCP tool call endpoints (Task 12.1)
        "/api/pricing",   # Pricing endpoints (Task 12.1)
        # NOTE: /api/rag is intentionally NOT protected here — customer-service
        # chat endpoints (query/stream) must remain public. Management endpoints
        # under /api/rag are protected individually via _require_admin (Task 12.2).
    )

    async def dispatch(self, request: Request, call_next):
        path = request.url.path
        # Only check protected routes
        if path.startswith(self._PROTECTED_PREFIXES):
            if not _verify_api_key(request):
                return self._auth_error()
        return await call_next(request)

    def _auth_error(self):
        from fastapi.responses import JSONResponse
        return JSONResponse(
            status_code=401,
            content={"detail": "Missing or invalid X-API-Key header"},
        )


# ── Module-level log record factory (set once, used by all requests) ─────────
# Capture the original factory BEFORE any middleware runs to avoid recursion.
# Each request's record_factory closure references this module-level variable.
_orig_log_record_factory = logging.getLogRecordFactory()


class RequestIdMiddleware(BaseHTTPMiddleware):
    """Middleware that ensures every request has an X-Request-ID.

    Reads X-Request-ID from the incoming request header. If not present,
    generates a UUID. Sets it in the response header and in the request
    state for use by log formatters and downstream callers.
    """

    async def dispatch(self, request: Request, call_next):
        request_id = request.headers.get("X-Request-ID")
        if not request_id:
            request_id = str(uuid.uuid4())

        request.state.request_id = request_id

        # Inject request_id into logging context so the JSON formatter can pick it up.
        # Uses the module-level _orig_log_record_factory to avoid infinite recursion
        # that would occur if we chained the factory set by the previous request.
        def record_factory(*args, **kwargs):
            record = _orig_log_record_factory(*args, **kwargs)
            record.request_id = request_id
            return record

        prior_factory = logging.getLogRecordFactory()
        logging.setLogRecordFactory(record_factory)
        try:
            response = await call_next(request)
        finally:
            # Always restore the prior factory so we don't keep stacking factories
            logging.setLogRecordFactory(prior_factory)

        response.headers["X-Request-ID"] = request_id
        return response


class RequestSizeLimitMiddleware(BaseHTTPMiddleware):
    """Middleware that rejects requests exceeding the configured body size limit."""

    async def dispatch(self, request: Request, call_next):
        max_bytes = settings.max_request_body_bytes
        if max_bytes > 0:
            content_length = request.headers.get("content-length")
            if content_length and int(content_length) > max_bytes:
                from fastapi.responses import JSONResponse
                return JSONResponse(
                    status_code=413,
                    content={"detail": f"Request body too large. Maximum is {max_bytes} bytes."},
                )
        return await call_next(request)


class SecurityHeadersMiddleware(BaseHTTPMiddleware):
    """Add security headers to all responses (V8.7)."""

    # Paths that should not have security headers (internal/health)
    _EXCLUDED_PATHS = ("/health", "/metrics", "/docs", "/openapi.json", "/redoc")

    async def dispatch(self, request: Request, call_next):
        response = await call_next(request)

        # Skip security headers for internal endpoints
        if request.url.path.startswith(self._EXCLUDED_PATHS):
            return response

        # Security headers
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["X-XSS-Protection"] = "1; mode=block"
        response.headers["Referrer-Policy"] = "strict-origin-when-cross-origin"
        response.headers["Permissions-Policy"] = "geolocation=(), microphone=(), camera=()"

        return response


# ═══════════════════════════════════════════════════════════════════════════
# App Lifecycle
# ═══════════════════════════════════════════════════════════════════════════

async def _train_forecast_models_in_background(forecast) -> None:
    """Train demand forecast models in a background thread and persist them."""
    import app.routers.optimize as optimize_module

    t0 = time.time()
    try:
        logger.info(
            "Starting background demand forecast training for configured routes: %s",
            _DEMAND_FORECAST_ROUTES,
        )
        result = await asyncio.to_thread(
            forecast.train_routes, _DEMAND_FORECAST_ROUTES
        )
        elapsed = round(time.time() - t0, 2)
        routes_trained = result.get("n_trained", 0) if isinstance(result, dict) else 0
        evaluation = result.get("evaluation", {}) if isinstance(result, dict) else {}

        # ``_build_evaluation_summary()`` carries demand statistics only — it
        # never computes an error metric, so there is no ``avg_mape`` here.
        # Reporting 0.0 made the warm-up path advertise a perfect model; use
        # ``None`` ("not measured") instead. The real hold-out MAPE costs a
        # further ~23s of CPU, which is too much for startup — it is measured
        # on demand by POST /api/optimize/train-all.
        avg_mape = evaluation.get("avg_mape") if isinstance(evaluation, dict) else None

        optimize_module._training_stats = {
            "routes_trained": routes_trained,
            "avg_mape": avg_mape,
            "training_time_seconds": elapsed,
        }
        optimize_module._last_trained = now_cst_iso()

        logger.info(
            "Background demand forecast training complete: %d routes, MAPE=%s, %.1fs",
            routes_trained,
            f"{avg_mape:.1f}%" if isinstance(avg_mape, (int, float)) else "not measured",
            elapsed,
        )

        try:
            saved = await asyncio.to_thread(forecast.save_models)
            logger.info("Demand forecast models saved: %s", saved)
        except Exception as exc:
            logger.warning("Failed to save demand forecast models after background training: %s", exc)
    except Exception:
        logger.exception("Background demand forecast training failed")


@asynccontextmanager
async def lifespan(app: FastAPI):
    # Startup: log only the provider name.  Never log API key values.
    if not any([settings.kimi_api_key, settings.openai_api_key, settings.anthropic_api_key]):
        logger.warning("No LLM API key configured. AI features will use fallback data.")
    else:
        logger.info("LLM provider: %s", settings.llm_provider)

    dev_disable = os.environ.get("DEV_DISABLE_AUTH", "").lower() in ("1", "true", "yes")
    if dev_disable:
        logger.warning("DEV_DISABLE_AUTH=1 — API authentication DISABLED. NOT for production!")
    elif not settings.api_key:
        logger.warning("No API key configured and DEV_DISABLE_AUTH not set — ALL /api/* requests will be DENIED.")
    else:
        logger.info("API key authentication enabled for protected routes")

    if settings.ml_allow_pickle_load:
        logger.warning("ML pickle loading enabled — ensure ml_hmac_secret is configured for integrity checks")

    # ── Tool schema-executor alignment check (non-fatal) ────────────────
    try:
        from app.agents.registry import validate_tool_schema_executor_alignment, TOOL_EXECUTORS
        mismatches = validate_tool_schema_executor_alignment()
        if mismatches:
            logger.error("Tool schema-executor alignment check failed for: %s", mismatches)
        else:
            logger.info("Tool schema-executor alignment check passed (%d tools)", len(TOOL_EXECUTORS))
    except Exception:
        logger.exception("Tool schema-executor alignment check raised an unexpected error")

    # ── Auto-load ML models on startup (non-fatal) ───────────────────────
    try:
        from app.routers.ml import try_auto_load_models
        loaded = try_auto_load_models()
        if loaded:
            logger.info("ML models auto-loaded from disk")
        else:
            logger.info("No saved ML models found — train via POST /api/ml/train")
    except Exception:
        logger.warning("ML model auto-load skipped (module may be unavailable)")

    # ── Probe demand-forecast / capacity-optimizer availability (non-fatal) ─
    try:
        from app.routers.optimize import _get_forecast
        forecast = _get_forecast()
        logger.info("DemandForecastService is available")
        try:
            loaded = forecast.load_models()
            if loaded:
                logger.info("Demand forecast models loaded from disk")
            else:
                logger.info("No saved demand forecast models found; training configured routes in background")
                asyncio.create_task(_train_forecast_models_in_background(forecast))
        except FileNotFoundError:
            logger.info("No saved demand forecast models found; training configured routes in background")
            asyncio.create_task(_train_forecast_models_in_background(forecast))
        except Exception as exc:
            logger.warning("Could not load demand forecast models (%s); training configured routes in background", exc)
            asyncio.create_task(_train_forecast_models_in_background(forecast))
    except Exception:
        logger.warning("DemandForecastService not available (Agent A not ready)")

    try:
        from app.services.capacity_optimizer import CapacityOptimizer
        _ = CapacityOptimizer()
        logger.info("CapacityOptimizer is available")
    except Exception:
        logger.warning("CapacityOptimizer not available (Agent B not ready)")

    # ── Pre-warm LangGraph (compile + checkpointer init) ────────────────
    # Eliminates the ~8s first-request compilation latency (graph compile +
    # checkpointer init). Non-fatal: if this fails, lazy compile on the first
    # request remains the fallback (streaming still works, just slower once).
    try:
        from app.rag.langgraph_integration import get_rag_enhanced_graph
        get_rag_enhanced_graph()
        # 在 uvicorn 事件循环内初始化 AsyncRedisSaver：asetup 创建 RediSearch 索引
        # 并把 redis async 客户端绑定到长期运行的请求 loop。旧实现在临时 loop 里
        # asetup 导致 "Event loop is closed"、记忆无法持久化。
        from app.rag.persistence import get_checkpointer
        _cp = get_checkpointer()
        if hasattr(_cp, "asetup"):
            await _cp.asetup()
        if hasattr(_cp, "aset_client_info"):
            await _cp.aset_client_info()
        logger.info("LangGraph pre-warmed (graph compiled + checkpointer setup)")
    except Exception:
        logger.warning("LangGraph pre-warm skipped — will lazy-compile on first request", exc_info=True)

    # ── Pre-warm LLM provider SDKs (background) ─────────────────────────
    # `openai` import costs ~7-10s on a cold interpreter (pydantic builds every
    # response model eagerly), and `app.agents.metrics` drags in the whole agent
    # package (~5s). Both used to land on the first request, which then exceeded
    # the api-gateway 30s timeout. Warm them on a daemon thread so startup is not
    # delayed; uvicorn does not accept traffic until startup finishes, so this is
    # always done well before the first request.
    def _warm_llm_sdks() -> None:
        try:
            from app.utils.llm_client import prewarm_providers
            logger.info("LLM provider SDKs pre-warmed: %s", prewarm_providers())
        except Exception:
            logger.warning("LLM provider pre-warm skipped — lazy import on first call", exc_info=True)

    threading.Thread(target=_warm_llm_sdks, name="llm-sdk-prewarm", daemon=True).start()

    # Start periodic rate limiter cleanup
    cleanup_task = asyncio.create_task(_periodic_cleanup())

    yield
    # Shutdown
    cleanup_task.cancel()
    try:
        await cleanup_task
    except asyncio.CancelledError:
        pass

    # Release the pooled backend HTTP client (see recommend_service._http_client).
    try:
        from app.services.recommend_service import _close_http_client
        _close_http_client()
    except Exception:
        pass


async def _periodic_cleanup():
    """Periodically clean up expired rate limiter entries."""
    while True:
        await asyncio.sleep(300)  # every 5 minutes
        limiter = _get_rate_limiter()
        if limiter:
            limiter.cleanup()


def create_app() -> FastAPI:
    # Initialise OpenTelemetry *before* creating the FastAPI app so the
    # instrumentor can pick up the global TracerProvider.
    init_otel()

    app = FastAPI(title="Flight AI Service", lifespan=lifespan)

    # ── Request ID propagation ──
    app.add_middleware(RequestIdMiddleware)

    # ── CORS (Fix #6) ──
    cors_origins = [o.strip() for o in settings.cors_origins.split(",") if o.strip()]
    if not cors_origins:
        cors_origins = ["http://localhost:3000"]  # safe default
    app.add_middleware(
        CORSMiddleware,
        allow_origins=cors_origins,
        allow_methods=["GET", "POST", "DELETE"],  # restrict to needed methods
        allow_headers=["Content-Type", "X-API-Key"],  # restrict to needed headers
    )

    # ── Request size limiting (Fix #28) ──
    app.add_middleware(RequestSizeLimitMiddleware)

    # ── Security headers (V8.7) ──
    app.add_middleware(SecurityHeadersMiddleware)

    # ── API key authentication (Fix #5) ──
    app.add_middleware(AuthMiddleware)

    # ── HTTP request metrics (Prometheus) ──
    @app.middleware("http")
    async def http_metrics_middleware(request: Request, call_next):
        start_time = time.time()
        response = await call_next(request)
        duration = time.time() - start_time
        path = request.url.path
        method = request.method
        status = str(response.status_code)
        http_requests_total.labels(method=method, path=path, status=status).inc()
        http_request_duration_seconds.labels(method=method, path=path).observe(duration)
        return response

    # ── REST routers ──
    app.include_router(health.router)
    app.include_router(health.root_router)  # also register /health (without /api prefix)
    app.include_router(flight.router)
    app.include_router(weather.router)
    app.include_router(recommend.router)
    app.include_router(search.router)
    app.include_router(ml.router)
    app.include_router(optimize.router)
    app.include_router(pricing_router.router)
    app.include_router(rag_router)  # RAG Knowledge Base
    app.include_router(rag_langgraph_router)  # RAG-LangGraph Integration
    app.include_router(metrics.router)  # Prometheus /metrics endpoint
    app.include_router(mcp_router)  # MCP tool exposure (HTTP)

    # ── WebSocket routers ──
    app.include_router(flight_ws_router)
    app.include_router(waitlist_ws_router)
    app.include_router(payment_ws_router)

    # Workaround for OpenTelemetry bug: _IncludedRouter from
    # app.include_router() has no .path attribute, only .prefix.
    # Monkey-patch _get_route_details to handle this gracefully.
    if _OTEL_FASTAPI_OK:
        try:
            _original_get_route = otel_fastapi._get_route_details
            def _patched_get_route(scope):
                from starlette.routing import Mount
                starlette_route = scope.get("route")
                if starlette_route is not None:
                    if hasattr(starlette_route, "path"):
                        return starlette_route.path
                    if hasattr(starlette_route, "prefix"):
                        return starlette_route.prefix
                    if hasattr(starlette_route, "app") and hasattr(starlette_route.app, "routes"):
                        return scope.get("path", "/")
                return scope.get("path", "/")
            otel_fastapi._get_route_details = _patched_get_route

            # Auto-instrument FastAPI so every incoming HTTP request gets a span
            # (request/response lifecycle, path parameters, status codes, etc.).
            FastAPIInstrumentor.instrument_app(app)
        except Exception:
            logger.warning("Failed to instrument FastAPI with OpenTelemetry – continuing without instrumentation", exc_info=True)
    else:
        logger.warning("OpenTelemetry FastAPI instrumentation skipped: import failed (%s)", _OTEL_FASTAPI_ERROR)

    # Expose key-presence status so the admin backend can report which
    # providers are configured *without* ever returning the actual key values.
    @app.get("/health/keys")
    def health_keys():
        return {
            "hasOpenAI": bool(settings.openai_api_key),
            "hasAnthropic": bool(settings.anthropic_api_key),
            "hasKimi": bool(settings.kimi_api_key),
        }

    return app


app = create_app()
