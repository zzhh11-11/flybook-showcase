import asyncio
import contextlib
import contextvars
import logging
import os
import re
import threading
import time
from typing import Any, Callable, Dict, Optional

from app.config import settings

logger = logging.getLogger(__name__)

# NOTE: app.agents.metrics is imported lazily inside _call_openai().
# A top-level import creates a cycle: llm_client → agents.metrics →
# agents/__init__ → registry → services.flight_search → llm_client.

# ═══════════════════════════════════════════════════════════════════════════
# PII Redaction patterns
# ═══════════════════════════════════════════════════════════════════════════

_PII_PATTERNS = [
    # Chinese ID card number (18 digits) — no leading \b because Chinese
    # characters are Unicode word chars, so \b doesn't fire after them.
    (re.compile(r'(?<![0-9])[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?![0-9])'), '[ID_NUMBER]'),
    # Chinese mobile phone number (11 digits starting with 1)
    (re.compile(r'(?<![0-9])1[3-9]\d{9}(?![0-9])'), '[PHONE_NUMBER]'),
    # Chinese landline number (with area code)
    (re.compile(r'(?<![0-9])\d{3,4}-\d{7,8}(?![0-9])'), '[PHONE_NUMBER]'),
    # Email addresses
    (re.compile(r'[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Z|a-z]{2,}'), '[EMAIL]'),
    # Passport numbers (common Chinese formats)
    (re.compile(r'(?<![0-9])[EG]\d{7,8}(?![0-9])'), '[PASSPORT_NUMBER]'),
    # Chinese bank card number (16-19 digits)
    (re.compile(r'(?<![0-9])\d{16,19}(?![0-9])'), '[CARD_NUMBER]'),
]


def _redact_pii(text: str) -> str:
    """Redact personally identifiable information from text before sending to external LLMs."""
    if not text:
        return text
    for pattern, replacement in _PII_PATTERNS:
        text = pattern.sub(replacement, text)
    return text


# ═══════════════════════════════════════════════════════════════════════════
# Circuit Breaker (Fix #26)
# ═══════════════════════════════════════════════════════════════════════════

class CircuitBreakerState:
    CLOSED = "closed"      # 正常运行，请求通过
    OPEN = "open"          # 熔断开启，请求快速拒绝
    HALF_OPEN = "half_open"  # 半开状态，允许探活请求


class CircuitBreaker:
    """熔断器，防止 LLM API 故障拖垮系统。

    状态机： closed → open → half_open → closed
      - closed: 正常运行，失败次数达到阈值后进入 open
      - open: 拒绝所有请求，等待 recovery_timeout 后进入 half_open
      - half_open: 允许一个探活请求，成功则恢复 closed，失败回到 open
    """

    def __init__(self, name: str, failure_threshold: int = 5, recovery_timeout: float = 30.0):
        self.name = name
        self.failure_threshold = failure_threshold
        self.recovery_timeout = recovery_timeout
        self.state = CircuitBreakerState.CLOSED
        self.failure_count = 0
        self.last_failure_time = 0.0

    def allow_request(self) -> bool:
        """检查当前是否允许请求通过。"""
        now = time.time()
        if self.state == CircuitBreakerState.OPEN:
            if now - self.last_failure_time > self.recovery_timeout:
                logger.info("Circuit breaker '%s' half-open — allowing probe request", self.name)
                self.state = CircuitBreakerState.HALF_OPEN
                return True
            return False
        return True

    def on_success(self) -> None:
        """请求成功：重置失败计数，关闭熔断器。"""
        self.failure_count = 0
        if self.state == CircuitBreakerState.HALF_OPEN:
            logger.info("Circuit breaker '%s' closed — probe succeeded", self.name)
            self.state = CircuitBreakerState.CLOSED

    def on_failure(self) -> None:
        """请求失败：递增失败计数，达到阈值则熔断。"""
        self.failure_count += 1
        self.last_failure_time = time.time()
        if self.failure_count >= self.failure_threshold:
            logger.warning(
                "Circuit breaker '%s' OPEN — %d consecutive failures, rejecting for %.0fs",
                self.name, self.failure_count, self.recovery_timeout,
            )
            self.state = CircuitBreakerState.OPEN


# Per-provider circuit breakers — provider-level isolation so that one
# provider going down (e.g. Kimi) does not drag healthy providers (e.g.
# Anthropic) into an open-circuit window. Shared by llm_client and
# base_agent (tool-calling path) for unified protection.
_PROVIDER_BREAKERS: Dict[str, CircuitBreaker] = {
    "openai": CircuitBreaker(name="llm-openai", failure_threshold=5, recovery_timeout=30.0),
    "anthropic": CircuitBreaker(name="llm-anthropic", failure_threshold=5, recovery_timeout=30.0),
}


def get_provider_breaker(provider: str) -> CircuitBreaker:
    """Return the circuit breaker for a provider (creates one for unknown names)."""
    breaker = _PROVIDER_BREAKERS.get(provider)
    if breaker is None:
        breaker = _PROVIDER_BREAKERS.setdefault(
            provider,
            CircuitBreaker(name=f"llm-{provider}", failure_threshold=5, recovery_timeout=30.0),
        )
    return breaker


def reset_provider_breakers() -> None:
    """Reset all provider breakers to closed (test helper)."""
    for breaker in _PROVIDER_BREAKERS.values():
        breaker.state = CircuitBreakerState.CLOSED
        breaker.failure_count = 0


# ═══════════════════════════════════════════════════════════════════════════
# Call deadline (total time budget across retries and providers)
# ═══════════════════════════════════════════════════════════════════════════

class LLMDeadlineExceeded(Exception):
    """Raised internally when the caller's total time budget is exhausted."""


# The per-request timeout (``llm_timeout_seconds``) bounds a *single* HTTP
# attempt. It does not bound the whole call: ``call_llm`` retries up to
# ``llm_max_retries`` times per provider and, in ``auto`` mode, walks several
# providers — so the theoretical worst case is
#     providers (2) × retries (3) × timeout (30s) + backoff (1s + 2s) ≈ 183s.
#
# That is far beyond every hop in front of this service:
#   * api-gateway  ``response-timeout: 30s``
#   * Java RestTemplate ``read-timeout: 30000``
#   * nginx ``proxy_read_timeout 60s``
# A slow/hung provider therefore used to burn a worker for minutes and hand the
# user a 504 instead of the templated fallback. Callers that must answer within
# a known wall-clock budget wrap their work in :func:`llm_deadline`; the retry
# loops and every attempt timeout then shrink to fit what is left.
_deadline: contextvars.ContextVar[Optional[float]] = contextvars.ContextVar(
    "llm_deadline", default=None
)


def set_llm_deadline(seconds: Optional[float]) -> contextvars.Token:
    """Start a time budget of ``seconds`` for the current context.

    Returns the token needed to restore the previous budget via
    :func:`reset_llm_deadline`. Prefer the :func:`llm_deadline` context manager.
    """
    if seconds is None:
        return _deadline.set(None)
    return _deadline.set(time.monotonic() + max(0.0, float(seconds)))


def reset_llm_deadline(token: contextvars.Token) -> None:
    """Restore the deadline that was active before :func:`set_llm_deadline`."""
    _deadline.reset(token)


@contextlib.contextmanager
def llm_deadline(seconds: Optional[float]):
    """Bound the total time spent inside LLM calls made in this block.

    Nested calls inherit the *outer* deadline only if it is tighter; an inner
    budget can never extend the outer one.
    """
    if seconds is None:
        yield
        return
    candidate = time.monotonic() + max(0.0, float(seconds))
    current = _deadline.get()
    token = _deadline.set(candidate if current is None else min(current, candidate))
    try:
        yield
    finally:
        _deadline.reset(token)


def remaining_budget() -> Optional[float]:
    """Seconds left on the current deadline, or ``None`` when unrestricted."""
    deadline = _deadline.get()
    if deadline is None:
        return None
    return deadline - time.monotonic()


def _attempt_timeout() -> float:
    """Per-attempt timeout clamped to whatever the deadline leaves.

    Raises :class:`LLMDeadlineExceeded` when the budget is already spent so the
    caller stops instead of opening one more doomed socket.
    """
    configured = float(settings.llm_timeout_seconds)
    remaining = remaining_budget()
    if remaining is None:
        return configured
    if remaining <= 0.05:
        raise LLMDeadlineExceeded(
            f"LLM call budget exhausted (remaining={remaining:.2f}s)"
        )
    return min(configured, remaining)


def _deadline_exhausted() -> bool:
    remaining = remaining_budget()
    return remaining is not None and remaining <= 0.05


def _call_with_hard_deadline(fn: Callable[[], Any], label: str = "LLM call") -> Any:
    """Run a blocking SDK call, but never block past the caller's deadline.

    The SDK's own ``timeout`` is a **per-read** socket timeout: it is reset every
    time more bytes arrive. A provider that trickles the response therefore
    stays "successful" well past the budget we clamped (measured: an 8s budget
    produced a 16.25s call). Since the budget exists to protect an upstream
    request that has already given up at 30s, a soft socket timeout is not
    enough — the wall clock is what matters.

    The call runs on a daemon worker thread. If the budget expires first we
    abandon it (it keeps running until the socket times out, then dies with the
    process) and raise :class:`LLMDeadlineExceeded`, so the caller falls back to
    its templated answer instead of holding the request open.

    Without a deadline this is a plain call — no thread, no behaviour change.
    """
    remaining = remaining_budget()
    if remaining is None:
        return fn()
    if remaining <= 0.05:
        raise LLMDeadlineExceeded(f"{label} budget exhausted (remaining={remaining:.2f}s)")

    outcome: Dict[str, Any] = {}

    def _runner() -> None:
        try:
            outcome["value"] = fn()
        except BaseException as exc:  # surfaced on the calling thread
            outcome["error"] = exc

    worker = threading.Thread(target=_runner, name="llm-call", daemon=True)
    started = time.monotonic()
    worker.start()
    worker.join(remaining)

    if worker.is_alive():
        logger.warning(
            "%s abandoned after %.2fs (budget %.2fs): provider response was still "
            "arriving — per-read socket timeouts do not bound total time",
            label, time.monotonic() - started, remaining,
        )
        raise LLMDeadlineExceeded(
            f"{label} exceeded its {remaining:.2f}s wall-clock budget"
        )

    if "error" in outcome:
        raise outcome["error"]
    return outcome.get("value")


# ═══════════════════════════════════════════════════════════════════════════
# Error classification (which errors are worth retrying)
# ═══════════════════════════════════════════════════════════════════════════

# HTTP status codes that retrying can never fix.
_PERMANENT_STATUS = {400, 401, 403, 404, 405, 422}


def _error_status(exc: Exception) -> Optional[int]:
    """Extract the HTTP status code from an SDK exception.

    Both the OpenAI and Anthropic SDKs expose ``status_code`` on their
    APIStatusError exceptions; fall back to the underlying httpx response.
    """
    status = getattr(exc, "status_code", None)
    if isinstance(status, int):
        return status
    response = getattr(exc, "response", None)
    return getattr(response, "status_code", None)


def _is_permanent_error(exc: Exception) -> bool:
    """True for errors that retrying cannot fix (4xx client errors, programming bugs)."""
    if isinstance(exc, (ValueError, TypeError, KeyError)):
        return True
    return _error_status(exc) in _PERMANENT_STATUS


def _retry_after_seconds(exc: Exception) -> Optional[float]:
    """Extract Retry-After from a 429 response header, if present."""
    response = getattr(exc, "response", None)
    headers = getattr(response, "headers", None)
    if not headers:
        return None
    try:
        raw = headers.get("retry-after")
    except Exception:
        return None
    if not raw:
        return None
    try:
        return float(raw)
    except (TypeError, ValueError):
        return None


# ═══════════════════════════════════════════════════════════════════════════
# Retry wrapper with exponential backoff + error classification
# ═══════════════════════════════════════════════════════════════════════════

def call_with_retry(
    fn: Callable,
    max_retries: Optional[int] = None,
    base_delay: Optional[float] = None,
) -> Optional[str]:
    """以指数退避重试方式调用 LLM 函数（带错误分类）。

    重试策略：
      - 4xx 永久错误（认证/参数/权限等）：立即放弃，不重试
      - 429 限流：优先遵循响应头的 Retry-After，否则用加倍的退避间隔
      - 5xx / 网络错误：指数退避重试（默认 1s, 2s, 4s）
    """
    if max_retries is None:
        max_retries = settings.llm_max_retries
    if base_delay is None:
        base_delay = settings.llm_retry_base_delay

    for attempt in range(1, max_retries + 1):
        if _deadline_exhausted():
            logger.warning(
                "LLM call abandoned: time budget exhausted before attempt %d/%d",
                attempt, max_retries,
            )
            return None
        try:
            return fn()
        except LLMDeadlineExceeded as e:
            logger.warning("LLM call abandoned: %s", e)
            return None
        except Exception as e:
            if _is_permanent_error(e):
                logger.error("LLM call failed with permanent error (no retry): %s", e)
                return None
            if attempt < max_retries:
                if _error_status(e) == 429:
                    delay = _retry_after_seconds(e) or (base_delay * (2 ** (attempt - 1)) * 2)
                else:
                    delay = base_delay * (2 ** (attempt - 1))
                # Never sleep past the deadline: that converts a fast failure
                # into a slow one for no benefit.
                remaining = remaining_budget()
                if remaining is not None and delay >= remaining:
                    logger.warning(
                        "LLM call abandoned: backoff %.1fs exceeds remaining budget %.1fs",
                        delay, remaining,
                    )
                    return None
                logger.warning(
                    "LLM call failed (attempt %d/%d): %s. Retrying in %.1fs...",
                    attempt, max_retries, e, delay,
                )
                time.sleep(delay)
            else:
                logger.error(
                    "LLM call failed after %d attempts: %s", max_retries, e
                )
    return None


# ═══════════════════════════════════════════════════════════════════════════
# Provider resolution
# ═══════════════════════════════════════════════════════════════════════════

def _provider_candidates(provider: str) -> list:
    """按 provider 配置解析有序候选列表（auto 模式：openai/kimi → anthropic）。"""
    if provider in ("openai", "kimi"):
        return ["openai"]
    if provider == "anthropic":
        return ["anthropic"]
    return ["openai", "anthropic"]


def _provider_key(name: str) -> Optional[str]:
    if name == "openai":
        return settings.kimi_api_key or settings.openai_api_key
    if name == "anthropic":
        return settings.anthropic_api_key
    return None


def prewarm_providers() -> dict:
    """Import the provider SDKs ahead of the first request.

    ``_call_openai`` imports ``openai`` lazily, which costs ~10s on a cold
    interpreter (pydantic builds every response model at import time). That
    cost lands on whichever request arrives first — measurably blowing past the
    api-gateway's 30s ``response-timeout`` for ``/api/recommend/for-you``.

    Importing here at startup moves the cost off the request path. Failures are
    reported, never raised: a missing SDK only disables that provider, and the
    lazy import inside the call still works if this is skipped.
    """
    loaded: dict = {}
    for module in ("openai", "anthropic"):
        try:
            __import__(module)
            loaded[module] = True
        except Exception as exc:  # noqa: BLE001 - a missing SDK is not fatal
            logger.warning("LLM provider SDK '%s' not importable: %s", module, exc)
            loaded[module] = False

    # ``_call_openai`` also lazily imports ``app.agents.metrics``. Importing
    # that submodule first executes ``app/agents/__init__.py``, which pulls in
    # base_agent + registry (~437 modules, several seconds). Warm it here too
    # so the first LLM call does not pay for it.
    try:
        from app.agents import metrics as _agent_metrics  # noqa: F401
        loaded["app.agents.metrics"] = True
    except Exception as exc:  # noqa: BLE001
        logger.warning("Agent metrics module not importable: %s", exc)
        loaded["app.agents.metrics"] = False
    return loaded


# ═══════════════════════════════════════════════════════════════════════════
# Provider implementations
# ═══════════════════════════════════════════════════════════════════════════

def _call_openai(api_key: str, system: str, user: str) -> str:
    import openai
    # Lazy import avoids the circular chain documented at module top.
    from app.agents.metrics import llm_token_usage_total, llm_call_duration_seconds

    safe_system = _redact_pii(system)
    safe_user = _redact_pii(user)

    base_url = settings.openai_base_url
    # Clamp the SDK timeout to what the caller's budget still allows; raises
    # LLMDeadlineExceeded when the budget is already gone.
    timeout = _attempt_timeout()
    # ``max_retries=0`` disables the SDK's own retry loop. Both SDKs default to
    # 2, which multiplies our clamped timeout by 3 (observed: an 8s budget
    # produced an 18-20s call). ``call_with_retry`` above is the single place
    # that owns retry policy and the deadline.
    if base_url:
        client = openai.OpenAI(
            api_key=api_key, base_url=base_url, timeout=timeout, max_retries=0
        )
    else:
        client = openai.OpenAI(api_key=api_key, timeout=timeout, max_retries=0)
    model = settings.openai_model

    # Only use JSON response format when the prompt explicitly asks for JSON.
    # DeepSeek (and some other providers) require the word "json" in the prompt
    # when response_format=json_object is used; natural-language chat prompts
    # would be rejected with HTTP 400.
    kwargs = {
        "model": model,
        "messages": [
            {"role": "system", "content": safe_system},
            {"role": "user", "content": safe_user},
        ],
        "temperature": 0.1,
    }
    if "json" in (safe_system + safe_user).lower():
        kwargs["response_format"] = {"type": "json_object"}

    _llm_start = time.time()
    # Hard wall-clock guard: the SDK ``timeout`` above is per-read and resets
    # on every byte, so it cannot bound the total call (see helper docstring).
    resp = _call_with_hard_deadline(
        lambda: client.chat.completions.create(**kwargs), label="LLM chat completion"
    )
    _llm_duration = time.time() - _llm_start
    _model_name = resp.model if hasattr(resp, "model") and resp.model else model
    try:
        llm_call_duration_seconds.labels(model=_model_name).observe(_llm_duration)
    except Exception:
        pass
    try:
        if hasattr(resp, "usage") and resp.usage:
            llm_token_usage_total.labels(type="prompt", model=_model_name).inc(resp.usage.prompt_tokens or 0)
            llm_token_usage_total.labels(type="completion", model=_model_name).inc(resp.usage.completion_tokens or 0)
    except Exception:
        pass
    return resp.choices[0].message.content


def _call_anthropic(api_key: str, system: str, user: str) -> str:
    import anthropic

    safe_system = _redact_pii(system)
    safe_user = _redact_pii(user)

    timeout = _attempt_timeout()
    # See ``_call_openai``: the SDK's built-in retries (default 2) would
    # multiply the clamped timeout. ``call_with_retry`` owns retries here.
    client = anthropic.Anthropic(api_key=api_key, timeout=timeout, max_retries=0)
    model = os.environ.get("ANTHROPIC_MODEL", "claude-sonnet-4-6")
    resp = _call_with_hard_deadline(
        lambda: client.messages.create(
            model=model,
            system=safe_system,
            messages=[{"role": "user", "content": safe_user}],
            max_tokens=4096,
            temperature=0.1,
        ),
        label="LLM message",
    )
    return resp.content[0].text


def call_llm(system_prompt: str, user_prompt: str) -> Optional[str]:
    """调用配置的 LLM Provider，带熔断器保护 + 错误分类重试 + Provider 自动降级。

    流程：
      1. 按 provider 优先级依次尝试（openai/kimi → anthropic）
      2. 每个 provider 先检查自己的熔断器：open 时快速跳过并尝试下一家
         （供应商级隔离，一家熔断不再拖垮另一家）
      3. provider 内部最多重试 settings.llm_max_retries 次（1s/2s/4s 退避；
         4xx 永久错误不重试；429 优先遵循 Retry-After）
      4. 全部失败时返回 None，调用方降级到模板回复
    """
    provider = settings.llm_provider
    safe_system = _redact_pii(system_prompt)
    safe_user = _redact_pii(user_prompt)

    for name in _provider_candidates(provider):
        key = _provider_key(name)
        if not key:
            continue
        if _deadline_exhausted():
            logger.warning(
                "LLM provider fallback stopped: time budget exhausted before '%s'", name
            )
            break
        breaker = get_provider_breaker(name)
        if not breaker.allow_request():
            logger.warning("LLM call rejected by %s circuit breaker (state=open)", name)
            continue

        fn = _call_openai if name == "openai" else _call_anthropic
        result = call_with_retry(
            lambda: fn(key, safe_system, safe_user),
            max_retries=settings.llm_max_retries,
            base_delay=settings.llm_retry_base_delay,
        )
        if result is not None:
            breaker.on_success()
            return result
        breaker.on_failure()

    return None


# ═══════════════════════════════════════════════════════════════════════════
# Streaming provider implementations (true token-level streaming)
# ═══════════════════════════════════════════════════════════════════════════

async def _await_with_hard_deadline(awaitable: Any, label: str = "LLM stream") -> Any:
    """Await a streaming call, cancelling it if the caller's budget expires.

    Mirrors :func:`_call_with_hard_deadline` for the async path: the SDK's
    ``timeout`` applies per chunk, so a slow trickle can outlive the budget.
    Tokens already forwarded stay forwarded; ``_stream_with_retry`` refuses to
    retry once anything was emitted, so cancelling here cannot duplicate output.
    """
    remaining = remaining_budget()
    if remaining is None:
        return await awaitable
    if remaining <= 0.05:
        raise LLMDeadlineExceeded(f"{label} budget exhausted (remaining={remaining:.2f}s)")
    try:
        return await asyncio.wait_for(awaitable, timeout=remaining)
    except asyncio.TimeoutError:
        logger.warning(
            "%s cancelled after %.2fs: provider response was still arriving",
            label, remaining,
        )
        raise LLMDeadlineExceeded(
            f"{label} exceeded its {remaining:.2f}s wall-clock budget"
        ) from None


async def _call_openai_stream(
    api_key: str, system: str, user: str, on_token: Callable[[str], None]
) -> Optional[str]:
    """Stream a chat completion from OpenAI/Kimi, calling ``on_token`` per delta."""
    from openai import AsyncOpenAI

    base_url = settings.openai_base_url
    timeout = _attempt_timeout()
    # ``max_retries=0``: the SDK's retries would multiply the clamped timeout
    # and bypass the caller's deadline. ``_stream_with_retry`` owns retries.
    if base_url:
        client = AsyncOpenAI(
            api_key=api_key, base_url=base_url, timeout=timeout, max_retries=0
        )
    else:
        client = AsyncOpenAI(api_key=api_key, timeout=timeout, max_retries=0)
    model = settings.openai_model

    kwargs = {
        "model": model,
        "messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": user},
        ],
        "temperature": 0.1,
        "stream": True,
    }
    if "json" in (system + user).lower():
        kwargs["response_format"] = {"type": "json_object"}

    parts: list[str] = []

    async def _consume() -> None:
        stream = await client.chat.completions.create(**kwargs)
        async for chunk in stream:
            if not chunk.choices:
                continue
            delta = chunk.choices[0].delta
            if delta.content:
                parts.append(delta.content)
                on_token(delta.content)

    await _await_with_hard_deadline(_consume(), label="LLM chat stream")
    return "".join(parts) if parts else None


async def _call_anthropic_stream(
    api_key: str, system: str, user: str, on_token: Callable[[str], None]
) -> Optional[str]:
    """Stream a message from Anthropic, calling ``on_token`` per text delta."""
    import anthropic

    timeout = _attempt_timeout()
    client = anthropic.AsyncAnthropic(api_key=api_key, timeout=timeout, max_retries=0)
    model = os.environ.get("ANTHROPIC_MODEL", "claude-sonnet-4-6")

    parts: list[str] = []

    async def _consume() -> None:
        async with client.messages.stream(
            model=model,
            system=system,
            messages=[{"role": "user", "content": user}],
            max_tokens=4096,
            temperature=0.1,
        ) as stream:
            async for text in stream.text_stream:
                parts.append(text)
                on_token(text)

    await _await_with_hard_deadline(_consume(), label="LLM message stream")
    return "".join(parts) if parts else None


async def _stream_with_retry(
    stream_fn: Callable,
    api_key: str,
    system: str,
    user: str,
    on_token: Callable[[str], None],
) -> Optional[str]:
    """Retry an async stream call, but only BEFORE the first token is forwarded.

    Once a token has been emitted to the client, retrying is skipped — a fresh
    attempt would duplicate tokens already sent over SSE. Permanent errors
    (4xx) abort immediately; 429 respects Retry-After when present.
    """
    emitted = False

    def _tracked_on_token(token: str) -> None:
        nonlocal emitted
        emitted = True
        on_token(token)

    max_retries = settings.llm_max_retries
    for attempt in range(1, max_retries + 1):
        if _deadline_exhausted():
            logger.warning(
                "LLM stream abandoned: time budget exhausted before attempt %d/%d",
                attempt, max_retries,
            )
            return None
        try:
            result = await stream_fn(api_key, system, user, _tracked_on_token)
            if result is not None:
                return result
            exc: Optional[Exception] = None
        except LLMDeadlineExceeded as e:
            logger.warning("LLM stream abandoned: %s", e)
            return None
        except Exception as e:
            exc = e
            if _is_permanent_error(e):
                logger.error("LLM stream failed with permanent error (no retry): %s", e)
                return None
            if emitted:
                logger.warning("LLM stream failed mid-flight after tokens emitted; not retrying: %s", e)
                return None
            if attempt < max_retries:
                if _error_status(e) == 429:
                    delay = _retry_after_seconds(e) or (settings.llm_retry_base_delay * (2 ** (attempt - 1)) * 2)
                else:
                    delay = settings.llm_retry_base_delay * (2 ** (attempt - 1))
                remaining = remaining_budget()
                if remaining is not None and delay >= remaining:
                    logger.warning(
                        "LLM stream abandoned: backoff %.1fs exceeds remaining budget %.1fs",
                        delay, remaining,
                    )
                    return None
                logger.warning(
                    "LLM stream failed (attempt %d/%d): %s. Retrying in %.1fs...",
                    attempt, max_retries, e, delay,
                )
                await asyncio.sleep(delay)
                continue
            logger.error("LLM stream failed after %d attempts: %s", max_retries, e)
            return None

        # Stream completed but produced no output — retry with fresh connection.
        if emitted:
            return None
        logger.warning("LLM stream produced no output (attempt %d/%d)", attempt, max_retries)
        if attempt < max_retries:
            await asyncio.sleep(settings.llm_retry_base_delay * (2 ** (attempt - 1)))
    return None


# 流式中断提示：部分 token 已推送给客户端后流断开时使用的结束语。
# 一旦有 token 到达客户端，就不能再重试/切换供应商——新的完整回复会与
# 已显示的部分内容前后拼接错乱，只能追加中断提示后放弃本次生成。
STREAM_INTERRUPT_NOTICE = "\n\n（回复生成中断，请重新提问）"


async def call_llm_stream(
    system_prompt: str,
    user_prompt: str,
    on_token: Callable[[str], None],
) -> Optional[str]:
    """Streaming variant of :func:`call_llm`.

    Forwards each generated text delta to ``on_token`` as it arrives (enabling
    real-time SSE streaming) while preserving the per-provider circuit breaker,
    provider fallback, and PII redaction behaviour of :func:`call_llm`. A
    provider is retried only if the failure happened before the first token
    was forwarded; mid-stream failures fall through to the next provider.

    Failover is likewise disabled once any token has been forwarded: a fresh
    provider would replay the reply from the start and the client would see
    garbled concatenated text. In that case ``None`` is returned immediately
    and the caller is expected to emit a truncation notice (see
    :data:`STREAM_INTERRUPT_NOTICE`).

    Returns the full accumulated text (or ``None`` if every provider failed).
    """
    provider = settings.llm_provider
    safe_system = _redact_pii(system_prompt)
    safe_user = _redact_pii(user_prompt)

    # Track whether any token has been forwarded to the client across all
    # providers, so the outer loop can stop failover after a mid-flight loss.
    emitted_any = {"v": False}

    def _tracked_on_token(token: str) -> None:
        emitted_any["v"] = True
        on_token(token)

    for name in _provider_candidates(provider):
        key = _provider_key(name)
        if not key:
            continue
        if _deadline_exhausted():
            logger.warning(
                "LLM stream fallback stopped: time budget exhausted before '%s'", name
            )
            break
        breaker = get_provider_breaker(name)
        if not breaker.allow_request():
            logger.warning("LLM stream rejected by %s circuit breaker (state=open)", name)
            continue

        stream_fn = _call_openai_stream if name == "openai" else _call_anthropic_stream
        result = await _stream_with_retry(stream_fn, key, safe_system, safe_user, _tracked_on_token)
        if result is not None:
            breaker.on_success()
            return result
        breaker.on_failure()

        if emitted_any["v"]:
            logger.warning(
                "LLM stream lost mid-flight after tokens were forwarded; "
                "skipping provider fallback to avoid garbled concatenated output"
            )
            return None

    return None
