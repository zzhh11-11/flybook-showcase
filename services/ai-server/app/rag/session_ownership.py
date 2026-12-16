"""Session ownership checks for the chat-history endpoints.

Background
----------
``GET``/``DELETE`` ``/api/rag/langgraph/history/{session_id}`` used to rely
solely on the session id being an unguessable UUID ("capability token" model).
That reasoning is unsound once a session can hold private data: the chat agent
fetches orders and member tier through the caller's forwarded JWT, so the
checkpoint ends up containing real order numbers and mileage balances.

Measured before this fix: a session written by the silver test account was
readable verbatim — including order numbers, member tier and mileage — by a
*different* logged-in user and by an anonymous caller who merely knew the id.

Fix
---
The owner (the JWT ``sub`` publicId) is recorded inside the checkpoint when the
conversation starts, and verified on read.

Ownership is only trusted when the token signature actually checks out.
``langgraph_router._extract_caller_credentials`` decodes the JWT payload
*without* verifying it, which is fine for best-effort logging and for forwarding
the token to the backend (which re-checks it), but it must never gate access:
anyone can craft a payload claiming to be another user.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import time
from typing import Any, Optional

from app.config import settings

logger = logging.getLogger(__name__)

# Mirrors com.flight.util.JwtUtil (the only issuer of these tokens).
ISSUER = "flight-booking-system"
AUDIENCE = "flight-booking-api"

# Tolerated clock drift when checking `exp` (the ai-service and the Java backend
# run in different containers, and the backend's clock is CST while this one is
# UTC — a strict comparison would reject tokens near their expiry boundary).
_CLOCK_SKEW_SECONDS = 60

# Marks a session that has an owner recorded in its checkpoint.
OWNER_KEY = "owner_user_id"


def _decode_segment(segment: str) -> Optional[dict[str, Any]]:
    """Decode one base64url JWT segment into a dict, or None when malformed."""
    padded = segment + "=" * (-len(segment) % 4)
    try:
        raw = base64.urlsafe_b64decode(padded)
        data = json.loads(raw)
    except Exception:
        return None
    return data if isinstance(data, dict) else None


def _decode_signature(segment: str) -> Optional[bytes]:
    padded = segment + "=" * (-len(segment) % 4)
    try:
        return base64.urlsafe_b64decode(padded)
    except Exception:
        return None


def verify_access_token(token: Optional[str]) -> Optional[str]:
    """Return the token's ``sub`` (publicId) if the signature and claims are valid.

    Returns None for anything we cannot fully trust: missing/blank secret,
    malformed token, unsupported algorithm, bad signature, wrong issuer or
    audience, refresh tokens, and expired tokens.
    """
    if not token:
        return None

    secret = (getattr(settings, "jwt_secret", "") or "").strip()
    if not secret:
        # Without the shared secret we cannot tell a forged payload from a real
        # one, so ownership is unverifiable and callers must fail closed.
        logger.warning(
            "JWT_SECRET is not configured; chat-history ownership cannot be verified"
        )
        return None

    try:
        header_b64, payload_b64, signature_b64 = token.split(".")
    except ValueError:
        return None

    header = _decode_segment(header_b64)
    if not header or str(header.get("alg", "")).upper() != "HS256":
        return None

    expected = hmac.new(
        secret.encode("utf-8"),
        f"{header_b64}.{payload_b64}".encode("ascii"),
        hashlib.sha256,
    ).digest()
    actual = _decode_signature(signature_b64)
    if actual is None or not hmac.compare_digest(expected, actual):
        return None

    claims = _decode_segment(payload_b64)
    if not claims:
        return None

    # Mirror JwtUtil.validateToken: never accept a refresh token as access.
    if claims.get("type") == "refresh":
        return None
    if claims.get("iss") != ISSUER:
        return None

    audience = claims.get("aud")
    if isinstance(audience, list):
        if AUDIENCE not in audience:
            return None
    elif audience != AUDIENCE:
        return None

    exp = claims.get("exp")
    if not isinstance(exp, (int, float)):
        return None
    if float(exp) + _CLOCK_SKEW_SECONDS < time.time():
        return None

    sub = claims.get("sub")
    return str(sub) if sub else None


def session_owner(channel_values: Any) -> Optional[str]:
    """Read the recorded owner out of checkpoint ``channel_values``.

    Three shapes matter, and they must stay distinguishable:

    * key absent            -> ``None``  (session created before this fix)
    * key present but empty -> ``""``    (session started without a valid token)
    * key present with id   -> the publicId of the owner
    """
    if not isinstance(channel_values, dict):
        return None
    if OWNER_KEY not in channel_values:
        return None
    value = channel_values.get(OWNER_KEY)
    return str(value) if value else ""


def check_read_access(
    channel_values: Any, caller_owner: Optional[str]
) -> tuple[bool, str]:
    """Decide whether the caller may read this session's messages.

    Fails closed for sessions that predate ownership tracking: we cannot tell a
    legacy private session from a legacy anonymous one, and the demonstrated
    leak was of *private* data, so guessing "anonymous" is not acceptable.
    """
    owner = session_owner(channel_values)

    if owner is None:
        return False, (
            "This conversation was started before per-user chat history was "
            "introduced and can no longer be opened. Please start a new chat."
        )
    if not owner:
        # Started without a valid token, so it never held private data: the
        # chat tools ran anonymously and the backend refused every private
        # lookup. The capability-token model remains sound here.
        return True, ""
    if caller_owner and caller_owner == owner:
        return True, ""
    return False, "This conversation belongs to another account."


def check_delete_access(
    channel_values: Any, caller_owner: Optional[str]
) -> tuple[bool, str]:
    """Decide whether the caller may delete this session.

    Deliberately more permissive than read access: deleting a session cannot
    disclose its contents, and a caller can only name an id they already hold.
    Allowing unowned sessions to be deleted lets users purge conversations whose
    owner was never recorded instead of leaving them in Redis forever.
    """
    owner = session_owner(channel_values)

    if owner is None or not owner:
        return True, ""
    if caller_owner and caller_owner == owner:
        return True, ""
    return False, "This conversation belongs to another account."


def check_write_access(
    channel_values: Any, caller_owner: Optional[str]
) -> tuple[bool, str]:
    """Decide whether the caller may append to an existing session.

    Without this check the owner recorded on the first turn can be *overwritten*
    by a later anonymous turn: ``initial_state`` always carries the current
    caller's owner, so an anonymous POST to a known session id would rewrite
    ``owner_user_id`` to ``""`` — and the read check treats ``""`` as "anonymous
    session, safe to show". Anyone holding the id could then take over the
    thread and read the previous user's private messages. Verified against the
    running service: silver wrote a session, an anonymous POST to the same id
    made it readable by anonymous callers.

    Rules (``channel_values`` must describe an existing session):

    * owner recorded and equals the caller   -> allow (normal continuation)
    * owner recorded as ``""`` (anonymous)   -> allow, the caller may *claim* it.
      Such a thread never held private data (its tools ran without a token, so
      the backend refused every private lookup), and letting a user who logged
      in mid-conversation keep their thread is the intended UX.
    * owner recorded but different           -> deny (cross-account write)
    * owner key missing (pre-fix session)    -> deny, same reasoning as reads:
      ownership is unknowable, so the thread must not be claimable either.
    """
    owner = session_owner(channel_values)

    if owner is None:
        return False, (
            "This conversation was started before per-user chat history was "
            "introduced and can no longer be continued. Please start a new chat."
        )
    if not owner:
        return True, ""
    if caller_owner and caller_owner == owner:
        return True, ""
    return False, "This conversation belongs to another account."
