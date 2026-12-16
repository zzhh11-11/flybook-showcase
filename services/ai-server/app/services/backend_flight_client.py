"""Client for the Java backend flight search API.

Why this module exists
----------------------
Every flight fact the AI service needs (search results, a single flight, live
status, connecting itineraries) is already owned by the Java backend, which is
the only component that talks to MySQL. The AI service therefore reads from
here instead of inventing numbers.

Historical context
------------------
The routers in ``app/routers/flight.py`` used to gate on
``flight_data_client.flight_client._connected``, a flag that was only ever set
by ``FlightDataClient.start()`` — and that method is called from nowhere in the
codebase, and it imports ``flight_ticket_mcp_server``, a package that is not
declared in ``requirements.txt`` and is not present in the image. The result was
five endpoints that answered ``503 Flight data service not connected`` forever.
They are now backed by this client instead.
"""

import logging
from datetime import timedelta
from typing import Any, Optional

import httpx

from app.config import settings

logger = logging.getLogger(__name__)

_HTTP_TIMEOUT = 10.0  # seconds


class BackendUnavailableError(Exception):
    """Raised when the Java backend is unreachable or times out."""


class BackendFlightSearchError(Exception):
    """Raised when the Java backend returns a non-200 status or business error code."""


def _envelope_data(payload: Any, what: str) -> Any:
    """Validate a ``{code, message, data}`` envelope and return ``data``.

    The Java backend answers with ``Result<T>`` for every ``/api`` route, so a
    business failure arrives as HTTP 200 + ``code != 200``. Both shapes are
    normalised here so callers only ever see data or an exception.
    """
    if not isinstance(payload, dict):
        raise BackendFlightSearchError(
            f"Backend {what} returned unexpected payload type: {type(payload).__name__}"
        )

    code = payload.get("code")
    if code != 200:
        message = payload.get("message") or payload.get("msg") or str(payload)
        raise BackendFlightSearchError(
            f"Backend {what} returned business code {code}: {message}"
        )

    return payload.get("data")


class BackendFlightClient:
    """Synchronous client that calls the Java backend flight endpoints."""

    def __init__(self, base_url: str | None = None, timeout: float = _HTTP_TIMEOUT):
        self.base_url = (base_url or settings.backend_url).rstrip("/")
        self.timeout = timeout

    # ── low-level ────────────────────────────────────────────────────────

    def _get_json(self, path: str, params: Optional[dict[str, Any]] = None) -> Any:
        """GET ``path`` and return the unwrapped ``data`` field.

        Raises:
            BackendUnavailableError: transport-level failure (timeout, refused).
            BackendFlightSearchError: HTTP status != 200, invalid JSON, or a
                business code != 200.
        """
        url = f"{self.base_url}{path}"

        try:
            with httpx.Client(timeout=self.timeout) as client:
                resp = client.get(url, params=params)
        except httpx.TimeoutException as exc:
            raise BackendUnavailableError(f"Backend {path} timed out: {exc}") from exc
        except httpx.ConnectError as exc:
            raise BackendUnavailableError(f"Backend {path} connection failed: {exc}") from exc
        except httpx.RequestError as exc:
            raise BackendUnavailableError(f"Backend {path} request failed: {exc}") from exc

        if resp.status_code != 200:
            raise BackendFlightSearchError(
                f"Backend {path} returned HTTP {resp.status_code}: {resp.text[:200]}"
            )

        try:
            payload = resp.json()
        except Exception as exc:
            raise BackendFlightSearchError(
                f"Backend {path} returned invalid JSON: {exc}"
            ) from exc

        return _envelope_data(payload, path)

    def _page_content(self, path: str, params: dict[str, Any]) -> list[dict[str, Any]]:
        """GET a ``PageResult`` endpoint and return its ``content`` list."""
        data = self._get_json(path, params)
        if data is None:
            return []
        if not isinstance(data, dict):
            raise BackendFlightSearchError(
                f"Backend {path} returned unexpected data type: {type(data).__name__}"
            )
        content = data.get("content", [])
        if content is None:
            return []
        if not isinstance(content, list):
            raise BackendFlightSearchError(
                f"Backend {path} returned unexpected content type: {type(content).__name__}"
            )
        return list(content)

    # ── high-level ───────────────────────────────────────────────────────

    def search_flights(self, from_code: str, to_code: str, date: str) -> list[dict[str, Any]]:
        """Search flights via the Java backend.

        Args:
            from_code: Departure IATA airport code (e.g. SHA).
            to_code: Arrival IATA airport code (e.g. PEK).
            date: Departure date in YYYY-MM-DD format.

        Returns:
            A list of FlightVO dicts parsed from ``data.content``.

        Raises:
            BackendUnavailableError: If the backend cannot be reached or times out.
            BackendFlightSearchError: If the backend returns a non-2xx status or
                a business error code != 200.
        """
        return self._page_content(
            "/api/flights/search",
            {"from": from_code, "to": to_code, "date": date},
        )

    def find_flights_by_number(self, flight_number: str) -> list[dict[str, Any]]:
        """Return every future flight whose ``flight_no`` equals ``flight_number``.

        The backend search endpoint filters on ``flightNo`` when that parameter
        is present (and only keeps flights that have not departed yet), so this
        is the cheapest way to resolve a flight number to a FlightVO.

        Returns an empty list when the flight number is unknown — an empty
        result is a legitimate answer here, not an error.
        """
        return self._page_content("/api/flights/search", {"flightNo": flight_number})

    def get_flight_info(self, flight_number: str) -> Optional[dict[str, Any]]:
        """Return the FlightVO for ``flight_number``, or ``None`` when unknown.

        Resolution order matters. ``/api/flights/search?flightNo=`` only keeps
        flights that have **not departed yet**, so a perfectly real flight that
        already took off today (e.g. CA1501) is absent from that list while
        ``/api/flights/track/{no}`` still knows it. Looking only at the search
        result therefore turned "this flight exists but is not upcoming" into a
        false 404. Search is tried first because it carries pricing, seats and
        aircraft; tracking is the fallback for already-departed flights.
        """
        wanted = flight_number.strip().upper()

        flights = self.find_flights_by_number(flight_number)
        for vo in flights:
            if str(vo.get("flightNo", "")).upper() == wanted:
                return vo

        # Not in the upcoming window (or only a prefix match). The tracking
        # endpoint covers the whole schedule table, so try it before giving up.
        # Its shape is a tracking row (``departureAirport`` rather than
        # ``departureAirportCode``, no prices), which is why it is only a
        # fallback and is labelled with ``infoSource``.
        tracked = self.track_flight(flight_number)
        if tracked and str(tracked.get("flightNo", "")).upper() == wanted:
            return {**tracked, "infoSource": "tracking"}

        # The backend also matches on a prefix, so an exact hit may be missing
        # even though the list is not empty. Returning the first row would hand
        # the caller a different aircraft's schedule, so refuse instead.
        return None

    def track_flight(self, flight_number: str) -> Optional[dict[str, Any]]:
        """Return live tracking data (departure/arrival/status) for a flight.

        The backend answers an unknown flight number with HTTP 200 +
        ``{"code": 404, "message": "航班不存在"}``, so a business 404 here means
        "no such flight" rather than a failure. It is translated to ``None`` so
        the router can return a real 404 instead of a 502.
        """
        try:
            data = self._get_json(f"/api/flights/track/{flight_number}")
        except BackendFlightSearchError as exc:
            if "business code 404" in str(exc):
                return None
            raise

        if not isinstance(data, dict) or not data:
            return None
        return data

    def search_transit_flights(
        self,
        from_code: str,
        to_code: str,
        date: str,
        via: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        """Search connecting itineraries, optionally forcing a transfer airport."""
        params: dict[str, Any] = {"from": from_code, "to": to_code, "date": date}
        if via:
            params["via"] = via

        data = self._get_json("/api/flights/search-transit-v2", params)
        if data is None:
            return []
        if not isinstance(data, list):
            raise BackendFlightSearchError(
                "Backend /api/flights/search-transit-v2 returned unexpected "
                f"data type: {type(data).__name__}"
            )
        return list(data)

    def find_upcoming_transit_flights(
        self,
        from_code: str,
        to_code: str,
        via: Optional[str] = None,
    ) -> tuple[list[dict[str, Any]], str]:
        """Return connecting itineraries for the next date that has any.

        The backend filters out flights that have already departed, so asking
        for "today" returns an empty list for most of the day — which reads as
        "no such route" even though tomorrow is fully scheduled. This helper
        tries today first and falls back to tomorrow, returning the date the
        results actually belong to so callers can say so.

        Returns:
            ``(itineraries, date_used)``. The list is empty only when both days
            have no connecting itinerary for the route.
        """
        from app.utils.timeutil import today_cst, cst_date_str

        today = today_cst()
        today_str = cst_date_str(today)
        itineraries = self.search_transit_flights(from_code, to_code, today_str, via=via)
        if itineraries:
            return itineraries, today_str

        tomorrow_str = cst_date_str(today + timedelta(days=1))
        return self.search_transit_flights(from_code, to_code, tomorrow_str, via=via), tomorrow_str


# Global singleton
backend_flight_client = BackendFlightClient()
