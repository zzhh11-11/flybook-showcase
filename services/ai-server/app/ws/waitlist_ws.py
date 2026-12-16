"""
WebSocket endpoint: /ws/waitlist/{userId}

Pushes waitlist queue position updates to connected clients.
A simulated queue tick runs every 15 seconds, adjusting positions.

Message format:
  {"type": "waitlist_update", "position": 3, "totalWaiting": 15}

Degradation: If WebSocket fails, the caller can fall back to polling
GET /api/waitlist/{userId} (if implemented).
"""

import asyncio
import json
import logging
import random
from datetime import datetime, timezone

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from starlette.status import WS_1008_POLICY_VIOLATION

from app.ws.auth import _ws_authenticate

logger = logging.getLogger(__name__)

waitlist_ws_router = APIRouter()

# {user_id: WebSocket}
_active_waitlist_connections: dict[str, WebSocket] = {}

# Simulated waitlist state: {user_id: {"position": int, "total": int}}
_waitlist_state: dict[str, dict] = {}

HEARTBEAT_INTERVAL = 30  # seconds
QUEUE_TICK_INTERVAL = 15  # seconds


def _init_waitlist_state(user_id: str) -> dict:
    """Seed a simulated waitlist entry for the given user."""
    if user_id not in _waitlist_state:
        _waitlist_state[user_id] = {
            "position": random.randint(1, 20),
            "total": random.randint(10, 50),
        }
    return _waitlist_state[user_id]


def _tick_waitlist(user_id: str) -> dict:
    """Advance the simulated waitlist position by up to 2 slots."""
    state = _init_waitlist_state(user_id)
    advance = random.randint(0, 2)
    new_pos = max(1, state["position"] - advance)
    total = state["total"] + random.randint(-1, 1)
    total = max(1, total)
    state["position"] = new_pos
    state["total"] = total
    return state


@waitlist_ws_router.websocket("/ws/waitlist/{user_id}")
async def waitlist_ws(ws: WebSocket, user_id: str):
    """WebSocket for real-time waitlist position updates."""
    # Authenticate before accepting (Fix #27).
    # Shared helper handles the no-API-key / DEV_DISABLE_AUTH branches and uses
    # a constant-time key comparison. Always returns a clean deny (WS_1008)
    # instead of raising on misconfigured environments.
    if not _ws_authenticate(ws, f"/ws/waitlist/{user_id}"):
        await ws.close(code=WS_1008_POLICY_VIOLATION, reason="Unauthorized: invalid X-API-Key")
        return

    await ws.accept()
    logger.info("Waitlist WS connected: user_id=%s", user_id)

    _active_waitlist_connections[user_id] = ws

    # Seed initial state and send the first update immediately
    state = _init_waitlist_state(user_id)
    await ws.send_text(json.dumps({
        "type": "waitlist_update",
        "position": state["position"],
        "totalWaiting": state["total"],
        "timestamp": datetime.now(timezone.utc).isoformat(),
    }, ensure_ascii=False))

    # Use a single task for the tick loop so we can cancel it cleanly.
    tick_task: asyncio.Task | None = None

    async def tick_loop():
        while True:
            await asyncio.sleep(QUEUE_TICK_INTERVAL)
            new_state = _tick_waitlist(user_id)
            payload = {
                "type": "waitlist_update",
                "position": new_state["position"],
                "totalWaiting": new_state["total"],
                "timestamp": datetime.now(timezone.utc).isoformat(),
            }
            try:
                await ws.send_text(json.dumps(payload, ensure_ascii=False))
            except Exception:
                break

    try:
        tick_task = asyncio.create_task(tick_loop())

        while True:
            try:
                data = await asyncio.wait_for(ws.receive_text(), timeout=HEARTBEAT_INTERVAL)
                # Client pong or other message
                await ws.send_text(json.dumps({"type": "pong"}))
            except asyncio.TimeoutError:
                await ws.send_text(json.dumps({"type": "ping", "timestamp": datetime.now(timezone.utc).isoformat()}))

    except WebSocketDisconnect:
        logger.info("Waitlist WS disconnected: user_id=%s", user_id)
    except Exception as exc:
        logger.warning("Waitlist WS error for %s: %s", user_id, exc)
    finally:
        if tick_task and not tick_task.done():
            tick_task.cancel()
        _active_waitlist_connections.pop(user_id, None)
