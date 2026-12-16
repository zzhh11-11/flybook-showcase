"""Per-request user credentials context for agent tool execution.

Why a ContextVar:
    Tool executors in ``app.agents.registry`` are plain synchronous callables
    invoked deep inside the LangGraph node / BaseAgent tool loop. Threading a
    JWT parameter through every executor signature would (a) break the
    schema/executor alignment contract validated by
    ``validate_tool_schema_executor_alignment()`` and (b) leak the token into
    the LLM-facing JSON Schema. A ContextVar keeps the credential out of both.

Propagation:
    The HTTP layer (``app.rag.langgraph_router``) reads the caller's
    ``access_token`` cookie / ``Authorization: Bearer`` header and sets this
    ContextVar before driving the graph. ``asyncio.create_task`` copies the
    current context, so the value reaches every node coroutine (and the
    synchronous executors they call) without being passed explicitly.

Security:
    The token is never logged. ``repr``/``str`` of this module's helper
    returns a redacted form so accidental ``logger.info("%s", ctx)`` cannot
    leak it.
"""

from __future__ import annotations

import contextvars
from typing import Optional

# The raw JWT for the current request. ``None`` when the caller is anonymous
# (e.g. the public /ai-service page) or when running outside an HTTP request.
_user_access_token: "contextvars.ContextVar[Optional[str]]" = contextvars.ContextVar(
    "user_access_token", default=None
)

# The backend user id resolved for the current request, when known. Kept
# separate from the token because some tools take an explicit user_id argument
# and the LLM may supply a stale/incorrect one; a value here is authoritative.
_user_id: "contextvars.ContextVar[Optional[str]]" = contextvars.ContextVar(
    "user_id", default=None
)


def set_user_access_token(token: Optional[str]) -> None:
    """Set the JWT for the current request context."""
    _user_access_token.set(token or None)


def get_user_access_token() -> Optional[str]:
    """Return the JWT for the current request, or None when anonymous."""
    return _user_access_token.get()


def set_current_user_id(user_id: Optional[str]) -> None:
    """Set the authoritative backend user id for the current request."""
    _user_id.set(str(user_id) if user_id is not None else None)


def get_current_user_id() -> Optional[str]:
    """Return the authoritative backend user id, or None when unknown."""
    return _user_id.get()


def clear_user_context() -> None:
    """Reset both context values (used between requests in tests / workers)."""
    _user_access_token.set(None)
    _user_id.set(None)


def auth_headers() -> dict[str, str]:
    """Build the auth headers to forward to the Java backend.

    Returns an empty dict when no token is present, preserving the previous
    anonymous-call behaviour (which the backend rejects with 401 — that is the
    correct signal for "this user is not logged in").
    """
    token = get_user_access_token()
    if not token:
        return {}
    return {"Authorization": f"Bearer {token}"}


def describe_context() -> dict[str, object]:
    """Redacted view for logging — never returns the raw token."""
    token = get_user_access_token()
    return {
        "authenticated": bool(token),
        "token_fingerprint": (f"...{token[-6:]}" if token else None),
        "user_id": get_current_user_id(),
    }
