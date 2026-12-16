"""
Weather API Router.

Endpoint classification:
  PUBLIC (proxied by backend ChatController as GET /api/weather/{city}):
    GET /weather/{city}  — weather query for a city

The actual lookup lives in ``app.services.weather_service`` so that the flight
router's ``POST /api/flights/weather`` can share one implementation instead of
duplicating the open-meteo call.
"""

from fastapi import APIRouter

from app.services.weather_service import WMO_CODE_TO_CN, get_city_coords, get_weather_for_city

router = APIRouter(prefix="/api", tags=["weather"])

# Re-exported for backwards compatibility: tests and other modules imported
# these names from this router before the implementation moved to a service.
__all__ = ["router", "WMO_CODE_TO_CN", "get_city_coords"]


@router.get("/weather/{city}")
def weather(city: str):
    return get_weather_for_city(city)
