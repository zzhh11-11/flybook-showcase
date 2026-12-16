"""
WebSocket module for real-time push notifications.

Provides WebSocket endpoints for:
- Flight status updates
- Waitlist position changes
- Payment status notifications

All connections include heartbeat ping/pong for keep-alive and automatic
cleanup on disconnect.
"""

from app.ws.flight_ws import flight_ws_router
from app.ws.waitlist_ws import waitlist_ws_router
from app.ws.payment_ws import payment_ws_router

__all__ = ["flight_ws_router", "waitlist_ws_router", "payment_ws_router"]
