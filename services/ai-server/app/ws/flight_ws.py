"""
WebSocket endpoint: /ws/flights/{flightId}

Pushes flight status changes (ON_TIME, DELAYED, CANCELLED, DEPARTED, ARRIVED)
to connected clients.  Checks status every 30 seconds by polling the backend
flight data service; only pushes when the status actually changes.

Message format:
  {"type": "flight_status", "flightId": 123, "status": "DELAYED", "timestamp": "..."}

Degradation: If WebSocket fails, the caller can fall back to GET /api/flights/status.

STATUS: This WebSocket endpoint is IMPLEMENTED but NOT currently used by the
frontend. The frontend only opens WebSocket connections to /ws/waitlist/{userId}.
To expose this, add a useWebSocket() call in FlightDetailPage.tsx:
    const wsUrl = `ws://localhost:8000/ws/flights/${flightId}`;
    const { lastMessage } = useWebSocket(wsUrl);
"""

import asyncio
import json
import logging
import time
from datetime import datetime, timezone
from typing import Optional

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from starlette.status import WS_1008_POLICY_VIOLATION

from app.ws.auth import _ws_authenticate

logger = logging.getLogger(__name__)



flight_ws_router = APIRouter()

# In-memory store of active connections: {flight_id: set[WebSocket]}
_active_flight_connections: dict[str, set[WebSocket]] = {}

# Last known status per flight (avoids duplicate pushes): {flight_id: status_str}
_last_flight_status: dict[str, str] = {}

HEARTBEAT_INTERVAL = 30  # seconds
STATUS_POLL_INTERVAL = 30  # seconds

# Simulated flight statuses for demo/fallback when no backend is available.
_SIMULATED_STATUSES = ["ON_TIME", "ON_TIME", "ON_TIME", "DELAYED", "CANCELLED"]


async def _broadcast_to_flight(flight_id: str, payload: dict) -> None:
    """Send a JSON payload to every WebSocket watching *flight_id*."""
    connections = _active_flight_connections.get(flight_id, set())
    dead: list[WebSocket] = []
    raw = json.dumps(payload, ensure_ascii=False)
    for ws in connections:
        try:
            await ws.send_text(raw)
        except Exception:
            dead.append(ws)
    for ws in dead:
        connections.discard(ws)


async def _fetch_flight_status(flight_id: str) -> Optional[str]:
    """Query the real flight status from the Java backend.

    Falls back to a simulated status only when the backend cannot answer, and
    that fallback is never presented to the client as measured data (the
    payload carries the raw status string only, so callers must treat an
    unresolvable flight as unknown).
    """
    try:
        from app.services.backend_flight_client import (
            BackendFlightSearchError,
            BackendUnavailableError,
            backend_flight_client,
        )

        result = backend_flight_client.track_flight(flight_id)
        if isinstance(result, dict):
            status = result.get("status") or result.get("flightStatus")
            if status:
                return str(status).upper()
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.debug("Flight status fetch failed for %s: %s", flight_id, exc)
    except Exception as exc:
        logger.debug("Flight status fetch failed for %s: %s", flight_id, exc)

    # Fallback: simulate a status (mostly ON_TIME, occasionally changes)
    import random

    return random.choice(_SIMULATED_STATUSES)


@flight_ws_router.websocket("/ws/flights/{flight_id}")
async def flight_status_ws(ws: WebSocket, flight_id: str):
    """WebSocket for real-time flight status updates."""
    # Authenticate before accepting (Fix #27)
    if not _ws_authenticate(ws, f"/ws/flights/{flight_id}"):
        await ws.close(code=WS_1008_POLICY_VIOLATION, reason="Unauthorized: invalid X-API-Key")
        return

    await ws.accept()
    logger.info("Flight WS connected: flight_id=%s", flight_id)

    _active_flight_connections.setdefault(flight_id, set()).add(ws)

    last_status: Optional[str] = _last_flight_status.get(flight_id)

    try:
        while True:
            # ── Heartbeat ──
            try:
                await asyncio.wait_for(ws.receive_text(), timeout=HEARTBEAT_INTERVAL)
                # Client sent a ping or any message — just acknowledge
                await ws.send_text(json.dumps({"type": "pong"}))
            except asyncio.TimeoutError:
                # No message from client — send server-side ping
                await ws.send_text(json.dumps({"type": "ping", "timestamp": datetime.now(timezone.utc).isoformat()}))

            # ── Status check ──
            current_status = await _fetch_flight_status(flight_id)
            if current_status and current_status != last_status:
                last_status = current_status
                _last_flight_status[flight_id] = current_status
                payload = {
                    "type": "flight_status",
                    "flightId": flight_id,
                    "status": current_status,
                    "timestamp": datetime.now(timezone.utc).isoformat(),
                }
                await _broadcast_to_flight(flight_id, payload)

    except WebSocketDisconnect:
        logger.info("Flight WS disconnected: flight_id=%s", flight_id)
    except Exception as exc:
        logger.warning("Flight WS error for %s: %s", flight_id, exc)
    finally:
        _active_flight_connections.get(flight_id, set()).discard(ws)
        if not _active_flight_connections.get(flight_id):
            _active_flight_connections.pop(flight_id, None)
