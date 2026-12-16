"""City weather lookup backed by the free open-meteo.com API.

Why this module exists
----------------------
Weather used to be implemented twice: once in ``app/routers/weather.py`` (real
open-meteo call with a coordinate lookup) and once in
``app/routers/flight.py`` behind a ``FlightDataClient`` that was never
connected, so the flight-side route answered ``503`` forever while the
weather-side route worked. Both routers now call this single implementation.

Honesty policy
--------------
If open-meteo cannot answer, the result is explicitly marked
``source: "fallback_random"``, ``unavailable: True`` with a ``note`` telling
callers not to treat it as operational data. It is never silently presented as
a measurement.
"""

import json
import logging
import random
import urllib.error
import urllib.request
from typing import Any, Optional

logger = logging.getLogger(__name__)

# WMO weather code → 中文天气状况映射
# 参考：https://open-meteo.com/en/docs（WMO Weather interpretation codes）
WMO_CODE_TO_CN: dict[int, str] = {
    0: "晴",
    1: "多云", 2: "多云",
    3: "阴",
    45: "雾霾", 48: "雾霾",
    51: "小雨", 53: "中雨", 55: "大雨",
    56: "小雨", 57: "大雨",  # 冻毛雨/冻雨归入雨
    61: "小雨", 63: "中雨", 65: "大雨",
    66: "小雨", 67: "大雨",  # 冻雨归入雨
    71: "小雪", 73: "小雪", 75: "中雪",
    77: "小雪",  # 米雪
    80: "小雨", 81: "中雨", 82: "大雨",  # 阵雨
    85: "小雪", 86: "大雪",  # 阵雪
    95: "雷阵雨", 96: "雷阵雨", 99: "雷阵雨",
}

# 城市名 → (latitude, longitude) 缓存（懒加载自 airports_cn.csv）
_city_coords_cache: dict[str, tuple[float, float]] = {}
_coords_loaded = False


def get_city_coords(city: str) -> Optional[tuple[float, float]]:
    """从 airports_cn.csv 聚合的城市→经纬度映射中查询。

    同一城市多个机场（如北京 PEK/PKX）取第一个匹配的经纬度。
    """
    global _coords_loaded
    if not _coords_loaded:
        _load_city_coords()
    return _city_coords_cache.get(city)


def _load_city_coords() -> None:
    """从 OpenFlightsLoader 加载并聚合 city_cn → (lat, lon) 映射。"""
    global _coords_loaded
    try:
        from app.services.openflights_service import get_loader

        loader = get_loader()
        if not loader.is_loaded():
            loader.load()
        for airport in loader.get_airports().values():
            city = airport.city_cn
            if city and city not in _city_coords_cache:
                _city_coords_cache[city] = (airport.latitude, airport.longitude)
        logger.info("Loaded %d city coordinates for weather lookup", len(_city_coords_cache))
    except Exception as e:
        logger.warning("Failed to load city coordinates: %s", e)
    finally:
        _coords_loaded = True


def _fetch_open_meteo(lat: float, lon: float) -> Optional[dict]:
    """调用 open-meteo.com 免费 API 获取当前天气。

    无需 API key，使用 urllib.request（不安装新包）。
    返回 {"temperature": float, "humidity": int, "weather_code": int} 或 None。
    """
    url = (
        "https://api.open-meteo.com/v1/forecast"
        f"?latitude={lat}&longitude={lon}"
        "&current=temperature_2m,relative_humidity_2m,weather_code"
        "&timezone=Asia/Shanghai"
    )
    try:
        with urllib.request.urlopen(url, timeout=10) as resp:
            if resp.status != 200:
                logger.warning("open-meteo API returned status %d", resp.status)
                return None
            data = json.loads(resp.read().decode("utf-8"))
            current = data.get("current", {})
            if not current:
                return None
            return {
                "temperature": float(current.get("temperature_2m", 0)),
                "humidity": int(current.get("relative_humidity_2m", 0)),
                "weather_code": int(current.get("weather_code", 0)),
            }
    except (urllib.error.URLError, json.JSONDecodeError, ValueError, TypeError) as e:
        logger.warning("open-meteo API call failed for lat=%s lon=%s: %s", lat, lon, e)
        return None
    except Exception as e:
        logger.warning("open-meteo API unexpected error: %s", e)
        return None


def _fallback_random(city: str) -> dict[str, Any]:
    """Clearly-labelled placeholder used only when open-meteo cannot answer."""
    conditions = ["晴", "多云", "阴", "小雨", "中雨", "大雨"]
    return {
        "city": city,
        "temperature": random.randint(15, 35),
        "condition": random.choice(conditions),
        "humidity": random.randint(40, 90),
        "source": "fallback_random",
        "unavailable": True,
        "note": (
            "Weather data service unavailable — returned simulated/generated "
            "data. DO NOT rely on this for operational decisions."
        ),
    }


def get_weather_for_city(
    city: str,
    start_date: Optional[str] = None,
    end_date: Optional[str] = None,
) -> dict[str, Any]:
    """Return current weather for ``city``.

    ``start_date`` / ``end_date`` are accepted for callers that pass a range
    (the AI tool schema offers them), but open-meteo's ``current`` block has no
    notion of a range, so they only influence the human-readable ``period``
    field. Adding a real multi-day forecast would need a second API call per
    request and is out of scope here.

    Returns:
        A dict with at least ``city``, ``temperature``, ``condition``,
        ``humidity`` and ``source``. ``source`` is ``"open-meteo"`` on success
        and ``"fallback_random"`` (plus ``unavailable: True``) on failure.
    """
    coords = get_city_coords(city)
    if coords:
        lat, lon = coords
        data = _fetch_open_meteo(lat, lon)
        if data:
            result: dict[str, Any] = {
                "city": city,
                "temperature": round(data["temperature"]),
                "condition": WMO_CODE_TO_CN.get(data["weather_code"], "多云"),
                "humidity": data["humidity"],
                "source": "open-meteo",
            }
            if start_date or end_date:
                result["period"] = {"start_date": start_date, "end_date": end_date}
                result["note"] = (
                    "open-meteo current conditions; the requested date range is "
                    "echoed back but does not change the reading."
                )
            return result
        logger.warning("open-meteo API failed for city=%s, falling back to random", city)
    else:
        logger.warning("City '%s' not found in coords cache, falling back to random", city)

    logger.warning("Weather service returning fallback FAKE data for city=%s", city)
    return _fallback_random(city)
