"""
Flight API Router.

All routes are prefixed with /api via the router prefix.

Endpoint classification:
  PUBLIC (proxied by backend ChatController):
    GET /api/flights/recommend  — flight recommendations
  INTERNAL (called by backend services, not by frontend):
    GET /api/flights/search       — flight search against the Java backend
    GET /api/flights/ai-search    — AI-powered flight search
    GET /api/flights/info         — flight detail info
    GET /api/flights/status       — flight status (backend track endpoint)
    POST /api/flights/transfer    — connecting/transfer flight search
    POST /api/flights/weather     — weather query for a city

History
-------
These endpoints used to gate on ``flight_data_client.flight_client._connected``
and answer ``503 Flight data service not connected`` on every call. That flag
was only set by ``FlightDataClient.start()``, which is invoked from nowhere and
imports ``flight_ticket_mcp_server`` — a package that is neither declared in
``requirements.txt`` nor present in the image. They are now backed by
``backend_flight_client`` (the Java backend) and ``weather_service``
(open-meteo), both of which are already in use elsewhere in the service.
"""

import logging
from typing import Optional

from fastapi import APIRouter, HTTPException

from app.models.flight import FlightInfoResponse, FlightSearchResponse, FlightStatusResponse, TransferRequest
from app.models.weather import WeatherRequest
from app.services.backend_flight_client import (
    BackendFlightSearchError,
    BackendUnavailableError,
    backend_flight_client,
)
from app.services.flight_search import CITY_TO_IATA, ai_search_flights
from app.services.weather_service import get_weather_for_city
from app.utils.timeutil import today_cst_str

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api", tags=["flights"])


def _to_iata(city: str) -> str:
    """Map a Chinese city name to its IATA code.

    Unknown values are passed through unchanged so the backend can reject them
    with its own error message rather than us inventing a code.
    """
    if not city:
        return city
    return CITY_TO_IATA.get(city.strip(), city.strip())


# ── PUBLIC: proxied by backend ChatController as GET /api/flights/recommend ──

@router.get("/flights/recommend")
def recommend(from_city: Optional[str] = None, to_city: Optional[str] = None):
    from_city = from_city or "北京"
    to_city = to_city or "上海"
    today = today_cst_str()

    # Tier 1: Real backend search (the authoritative source)
    try:
        flights = backend_flight_client.search_flights(
            _to_iata(from_city), _to_iata(to_city), today
        )
        if flights:
            ranked = sorted(
                flights,
                key=lambda f: (f.get("punctualityRate", 80), -f.get("economyPrice", 9999)),
                reverse=True,
            )[:3]
            data = [{
                "flightNo": f.get("flightNo"),
                "from": from_city,
                "to": to_city,
                "price": f.get("economyPrice"),
                "airline": f.get("airlineName", ""),
                "reason": "后端实时数据推荐",
            } for f in ranked]
            return {"code": 200, "data": data}
    except (BackendUnavailableError, BackendFlightSearchError) as exc:
        logger.debug("Backend recommend search failed: %s", exc)
    except Exception as exc:
        logger.debug("Backend recommend search failed unexpectedly: %s", exc)

    # Tier 2: Fall back to AI-powered flight search
    try:
        result = ai_search_flights(from_city, to_city, today)
        flights = result.get("flights", [])
        if flights:
            ranked = sorted(
                flights,
                key=lambda f: (f.get("punctualityRate", 80), -f.get("economyPrice", 9999)),
                reverse=True,
            )[:3]
            data = [{
                "flightNo": f.get("flightNo"),
                "from": from_city,
                "to": to_city,
                "price": f.get("economyPrice"),
                "airline": f.get("airlineName", ""),
                "reason": "AI智能推荐",
            } for f in ranked]
            return {"code": 200, "data": data}
    except Exception:
        pass

    # Tier 3: Hardcoded fallback — clearly labelled as offline sample data.
    return {
        "code": 200,
        "data": [{
            "flightNo": "CA1234",
            "from": from_city,
            "to": to_city,
            "price": 1280,
            "reason": "准点率高，价格适中（离线模式）",
        }],
        "source": "offline_sample",
        "warning": "后端与 AI 搜索均不可用，以上为离线示例数据，不代表真实航班。",
    }


# ── INTERNAL: Flight data endpoints (backed by the Java backend) ──
# These endpoints are called by backend services or admin tooling.
# The frontend does NOT call these directly.

@router.get("/flights/search", response_model=FlightSearchResponse)
def search_flights(departure: str, destination: str, date: str):
    """Search flights by departure city, destination city, and date."""
    try:
        data = backend_flight_client.search_flights(
            _to_iata(departure), _to_iata(destination), date
        )
        return FlightSearchResponse(data=data, source="backend")
    except BackendUnavailableError as e:
        raise HTTPException(status_code=503, detail=f"Flight data service unavailable: {str(e)}")
    except BackendFlightSearchError as e:
        raise HTTPException(status_code=502, detail=f"Flight search failed: {str(e)}")
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Flight search failed: {str(e)}")


@router.get("/flights/ai-search")
def ai_search(departure: str, destination: str, date: str):
    """AI-powered flight search: web search + LLM structuring."""
    try:
        result = ai_search_flights(departure, destination, date)
        return {"code": 200, "data": result["flights"], "source": result.get("source", "ai")}
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"AI search failed: {str(e)}")


@router.get("/flights/info", response_model=FlightInfoResponse)
def flight_info(flight_number: str):
    """Get detailed information about a specific flight."""
    try:
        data = backend_flight_client.get_flight_info(flight_number)
        if data is None:
            raise HTTPException(
                status_code=404,
                detail=f"Flight {flight_number} not found",
            )
        return FlightInfoResponse(data=data, source="backend")
    except HTTPException:
        raise
    except BackendUnavailableError as e:
        raise HTTPException(status_code=503, detail=f"Flight data service unavailable: {str(e)}")
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Flight info query failed: {str(e)}")


@router.get("/flights/status", response_model=FlightStatusResponse)
def flight_status(flight_number: str, date: Optional[str] = None):
    """Get flight status from the backend tracking endpoint.

    ``date`` is accepted for API compatibility but the backend track endpoint
    returns the next upcoming occurrence of the flight number, so it cannot be
    used to select a different day.
    """
    try:
        data = backend_flight_client.track_flight(flight_number)
        if data is None:
            raise HTTPException(
                status_code=404,
                detail=f"Flight {flight_number} not found",
            )
        if date:
            data = {**data, "requestedDate": date}
        return FlightStatusResponse(data=data, source="backend")
    except HTTPException:
        raise
    except BackendUnavailableError as e:
        raise HTTPException(status_code=503, detail=f"Flight data service unavailable: {str(e)}")
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Flight status query failed: {str(e)}")


@router.post("/flights/transfer")
def transfer_flights(req: TransferRequest):
    """Search connecting/transfer flights.

    ``min_time`` / ``max_time`` describe the acceptable layover window in hours.
    The backend returns every connecting itinerary for the route, so the window
    is applied here (the connection time is ``connectionMinutes`` on each row).

    The backend drops flights that have already departed, so "today" is empty
    for most of the day even when the route is fully scheduled tomorrow. The
    query therefore falls back to tomorrow and reports which date it used.
    """
    try:
        itineraries, date_used = backend_flight_client.find_upcoming_transit_flights(
            _to_iata(req.from_place), _to_iata(req.to),
            via=_to_iata(req.transfer) if req.transfer else None,
        )
    except BackendUnavailableError as e:
        raise HTTPException(status_code=503, detail=f"Flight data service unavailable: {str(e)}")
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Transfer search failed: {str(e)}")

    min_minutes = float(req.min_time) * 60
    max_minutes = float(req.max_time) * 60
    filtered = [
        it for it in itineraries
        if isinstance(it.get("connectionMinutes"), (int, float))
        and min_minutes <= float(it["connectionMinutes"]) <= max_minutes
    ]

    return {
        "code": 200,
        "data": filtered,
        "count": len(filtered),
        "date": date_used,
        "source": "backend",
        "note": (
            f"Layover window {req.min_time}-{req.max_time} hours applied to "
            f"{len(itineraries)} backend itineraries on {date_used}; "
            f"{len(filtered)} matched."
        ),
    }


@router.post("/flights/weather")
def flight_weather(req: WeatherRequest):
    """Get weather for a city."""
    try:
        data = get_weather_for_city(req.city, req.start_date, req.end_date)
        return {"code": 200, "data": data}
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Weather query failed: {str(e)}")
