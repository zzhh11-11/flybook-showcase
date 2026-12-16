"""
WebSocket endpoint: /ws/payment/{orderId}

Pushes payment status transitions (PENDING -> PAID -> REFUNDED) to the
client that owns the order.

Message format:
  {"type": "payment_status", "orderId": 456, "status": "PAID"}

Simulated payment processing:
After connection, a simulated payment completes after a random delay
(5-25 seconds), then pushes the PAID status.

Degradation: If WebSocket fails, the caller can fall back to polling
GET /api/orders/{orderId} (if implemented).

STATUS: This WebSocket endpoint is IMPLEMENTED but NOT currently used by the
frontend. The frontend polls GET /api/payment/status/{orderId} instead of using
this WebSocket. To expose this, add a useWebSocket() call in PaymentPage.tsx:
    const wsUrl = `ws://localhost:8000/ws/payment/${orderId}`;
    const { lastMessage } = useWebSocket(wsUrl);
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

payment_ws_router = APIRouter()

# {order_id: WebSocket}
_active_payment_connections: dict[str, WebSocket] = {}

# Track which orders have already been "paid" to avoid duplicate pushes.
_paid_orders: set[str] = set()

HEARTBEAT_INTERVAL = 30  # seconds


async def _simulate_payment_completion(order_id: str, ws: WebSocket) -> None:
    """Wait a random interval then push PAID status if not already paid."""
    delay = random.uniform(5.0, 25.0)
    await asyncio.sleep(delay)

    if order_id in _paid_orders:
        return

    _paid_orders.add(order_id)
    payload = {
        "type": "payment_status",
        "orderId": order_id,
        "status": "PAID",
        "timestamp": datetime.now(timezone.utc).isoformat(),
    }
    try:
        await ws.send_text(json.dumps(payload, ensure_ascii=False))
        logger.info("Payment completed for order %s", order_id)
    except Exception:
        logger.debug("Failed to send payment status for order %s", order_id)


@payment_ws_router.websocket("/ws/payment/{order_id}")
async def payment_ws(ws: WebSocket, order_id: str):
    """WebSocket for real-time payment status notifications."""
    # Authenticate before accepting (Fix #27).
    # Shared helper handles the no-API-key / DEV_DISABLE_AUTH branches and uses
    # a constant-time key comparison. Always returns a clean deny (WS_1008)
    # instead of raising on misconfigured environments.
    if not _ws_authenticate(ws, f"/ws/payment/{order_id}"):
        await ws.close(code=WS_1008_POLICY_VIOLATION, reason="Unauthorized: invalid X-API-Key")
        return

    await ws.accept()
    logger.info("Payment WS connected: order_id=%s", order_id)

    _active_payment_connections[order_id] = ws

    # Send current status immediately (PENDING)
    try:
        await ws.send_text(json.dumps({
            "type": "payment_status",
            "orderId": order_id,
            "status": "PENDING",
            "timestamp": datetime.now(timezone.utc).isoformat(),
        }, ensure_ascii=False))
    except Exception:
        pass

    # If already paid, push PAID immediately
    if order_id in _paid_orders:
        try:
            await ws.send_text(json.dumps({
                "type": "payment_status",
                "orderId": order_id,
                "status": "PAID",
                "timestamp": datetime.now(timezone.utc).isoformat(),
            }, ensure_ascii=False))
        except Exception:
            pass

    payment_task = asyncio.create_task(_simulate_payment_completion(order_id, ws))

    try:
        while True:
            try:
                data = await asyncio.wait_for(ws.receive_text(), timeout=HEARTBEAT_INTERVAL)
                await ws.send_text(json.dumps({"type": "pong"}))
            except asyncio.TimeoutError:
                await ws.send_text(json.dumps({"type": "ping", "timestamp": datetime.now(timezone.utc).isoformat()}))

    except WebSocketDisconnect:
        logger.info("Payment WS disconnected: order_id=%s", order_id)
    except Exception as exc:
        logger.warning("Payment WS error for %s: %s", exc)
    finally:
        if not payment_task.done():
            payment_task.cancel()
        _active_payment_connections.pop(order_id, None)
