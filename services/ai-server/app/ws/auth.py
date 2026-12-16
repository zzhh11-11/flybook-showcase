"""
Shared WebSocket authentication helper for the AI service.

All WebSocket endpoints (/ws/flights, /ws/waitlist, /ws/payment) must authenticate
the caller with the shared X-API-Key before accepting the connection. This helper
centralises that logic so the three WS routers stay consistent and correct.

Why a shared module (instead of inlined auth in each router):
  * Earlier versions of payment_ws.py / waitlist_ws.py referenced ``os.environ``
    without importing ``os``, raising NameError on every connection whenever
    ``api_key`` was empty (the default). That crashed the handler instead of
    cleanly denying the connection. Centralising the import here fixes it once.
  * Uses hmac.compare_digest for a constant-time API-key comparison (avoids a
    timing side-channel that a plain ``==`` / ``!=`` would introduce).
"""

from __future__ import annotations

import logging
import os
from typing import Any

import hmac

from app.config import settings

logger = logging.getLogger(__name__)


def _ws_dev_disable() -> bool:
    """True only when DEV_DISABLE_AUTH=1 is explicitly set (local dev only)."""
    return os.environ.get("DEV_DISABLE_AUTH", "").lower() in ("1", "true", "yes")


def _ws_authenticate(ws: Any, endpoint: str) -> bool:
    """Authenticate a WebSocket connection via the X-API-Key header.

    SECURITY:
      * If no API key is configured, DENY all connections unless
        DEV_DISABLE_AUTH=1 is set (local development only).
      * When an API key is configured, the supplied header must match it
        using a constant-time comparison.

    Returns True if authenticated, False otherwise.
    """
    api_key = settings.api_key
    if not api_key:
        if not _ws_dev_disable():
            logger.warning("WS auth denied for %s (no API key configured)", endpoint)
            return False
        # Dev mode with DEV_DISABLE_AUTH=1 — allow (local only).
        return True

    supplied = ws.headers.get("x-api-key", "")
    if not hmac.compare_digest(supplied, api_key):
        logger.warning("WS auth failed for %s from %s", endpoint, ws.client)
        return False
    return True
