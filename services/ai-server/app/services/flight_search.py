"""AI-powered flight search — web search + LLM structuring + smart fallback.

Flow:
  1. Search the web for flight data (DuckDuckGo, free, no API key)
  2. If web results found, feed to LLM for structuring (OpenAI / Anthropic)
  3. If no web/LLM, generate realistic flight data based on route knowledge

Environment:
  Configurable via app.config.Settings (env vars or .env file).
"""

import json
import logging
import re
from datetime import datetime
from typing import Any

from app.services.openflights_service import get_loader
from app.utils.llm_client import call_llm
from app.utils.timeutil import today_cst

logger = logging.getLogger(__name__)


# ═══════════════════════════════════════════
#  Web Search
# ═══════════════════════════════════════════

def search_web(query: str, max_results: int = 5) -> list[str]:
    try:
        from duckduckgo_search import DDGS
        results = []
        with DDGS() as ddgs:
            for r in ddgs.text(query, max_results=max_results):
                results.append(f"{r.get('title', '')}\n{r.get('body', '')}")
        return results
    except Exception as e:
        logger.debug("Web search failed: %s", e)
        return []


def search_flights_web(from_city: str, to_city: str, date_str: str) -> list[str]:
    queries = [
        f"{from_city} {to_city} flight ticket price {date_str}",
        f"{from_city}到{to_city} 航班 机票",
    ]
    all_results = []
    for q in queries:
        all_results.extend(search_web(q, max_results=3))
    return all_results


# ═══════════════════════════════════════════
#  Smart Flight Generator (fallback)
# ═══════════════════════════════════════════

# 中文城市名 → IATA 码映射（用于 OpenFlights 查询）
CITY_TO_IATA = {
    "北京": "PEK",
    "上海": "SHA",
    "广州": "CAN",
    "深圳": "SZX",
    "成都": "CTU",
    "杭州": "HGH",
    "武汉": "WUH",
    "重庆": "CKG",
    "西安": "XIY",
    "昆明": "KMG",
    "三亚": "SYX",
    "南京": "NKG",
    "长沙": "CSX",
    "郑州": "CGO",
    "青岛": "TAO",
    "大连": "DLC",
    "厦门": "XMN",
    "贵阳": "KWE",
    "兰州": "LHW",
    "沈阳": "SHE",
    "天津": "TSN",
    "海口": "HAK",
    "哈尔滨": "HRB",
    "乌鲁木齐": "URC",
    "呼和浩特": "HET",
    "济南": "TNA",
    "宁波": "NGB",
    "丽江": "LJG",
    "西双版纳": "JHG",
    "敦煌": "DNH",
    "拉萨": "LXA",
}

AIRLINES = [
    ("CA", "中国国航"), ("MU", "东方航空"), ("CZ", "南方航空"),
    ("HU", "海南航空"), ("3U", "四川航空"), ("MF", "厦门航空"),
    ("ZH", "深圳航空"), ("SC", "山东航空"),
]

ROUTE_DB = {
    ("北京", "上海"): {"dist": 1100, "dur": 135, "base": 880},
    ("上海", "北京"): {"dist": 1100, "dur": 135, "base": 880},
    ("北京", "广州"): {"dist": 1900, "dur": 180, "base": 1280},
    ("广州", "北京"): {"dist": 1900, "dur": 180, "base": 1280},
    ("北京", "深圳"): {"dist": 2000, "dur": 195, "base": 1380},
    ("深圳", "北京"): {"dist": 2000, "dur": 195, "base": 1380},
    ("北京", "成都"): {"dist": 1500, "dur": 165, "base": 1080},
    ("成都", "北京"): {"dist": 1500, "dur": 165, "base": 1080},
    ("北京", "杭州"): {"dist": 1100, "dur": 135, "base": 780},
    ("杭州", "北京"): {"dist": 1100, "dur": 135, "base": 780},
    ("北京", "三亚"): {"dist": 2500, "dur": 225, "base": 1580},
    ("三亚", "北京"): {"dist": 2500, "dur": 225, "base": 1580},
    ("北京", "西安"): {"dist": 900, "dur": 120, "base": 680},
    ("西安", "北京"): {"dist": 900, "dur": 120, "base": 680},
    ("北京", "重庆"): {"dist": 1500, "dur": 165, "base": 1080},
    ("重庆", "北京"): {"dist": 1500, "dur": 165, "base": 1080},
    ("北京", "昆明"): {"dist": 2100, "dur": 210, "base": 1480},
    ("昆明", "北京"): {"dist": 2100, "dur": 210, "base": 1480},
    ("上海", "广州"): {"dist": 1200, "dur": 150, "base": 980},
    ("广州", "上海"): {"dist": 1200, "dur": 150, "base": 980},
    ("上海", "深圳"): {"dist": 1200, "dur": 150, "base": 980},
    ("深圳", "上海"): {"dist": 1200, "dur": 150, "base": 980},
    ("上海", "成都"): {"dist": 1700, "dur": 180, "base": 1180},
    ("成都", "上海"): {"dist": 1700, "dur": 180, "base": 1180},
}


def _generate_flights(from_city: str, to_city: str, date_str: str,
                       loader=None) -> list[dict]:
    """Generate realistic flight data for a route."""
    import random
    rng = random.Random(f"{from_city}-{to_city}-{date_str}")

    # Try OpenFlights first for route data
    route = None
    if loader and loader.is_loaded():
        from_iata = CITY_TO_IATA.get(from_city)
        to_iata = CITY_TO_IATA.get(to_city)
        if from_iata and to_iata:
            duration = loader.get_duration(from_iata, to_iata)
            hardcoded_route = ROUTE_DB.get((from_city, to_city))
            if hardcoded_route:
                route = {**hardcoded_route, "dur": duration}
            else:
                route = {"dist": 1200, "dur": duration, "base": 900}

    if not route:
        route = ROUTE_DB.get((from_city, to_city))
        if not route:
            # Unknown route — estimate
            route = {"dist": 1200, "dur": 150, "base": 900}

    duration = route["dur"]
    base_price = route["base"]

    # === 日期感知定价 ===
    try:
        flight_date = datetime.strptime(date_str, "%Y-%m-%d").date()
        today = today_cst()
        days_before = (flight_date - today).days
        if days_before < 0:
            days_before = 0
    except ValueError:
        days_before = 14  # 默认按2周前算

    # 提前购票倍率：越近越贵
    if days_before <= 0:
        advance_multiplier = 1.5
    elif days_before <= 3:
        advance_multiplier = 1.3
    elif days_before <= 7:
        advance_multiplier = 1.15
    elif days_before <= 14:
        advance_multiplier = 1.0
    elif days_before <= 30:
        advance_multiplier = 0.85
    else:
        advance_multiplier = 0.7

    # 节假日倍率
    holiday_multiplier = 1.0
    try:
        month = flight_date.month
        day = flight_date.day
        # 春节（1月底-2月中）
        if (month == 1 and day >= 20) or (month == 2 and day <= 10):
            holiday_multiplier = 2.0
        # 国庆（10月1-7日）
        elif month == 10 and day <= 7:
            holiday_multiplier = 1.8
        # 暑期（7-8月）
        elif 7 <= month <= 8:
            holiday_multiplier = 1.2
    except Exception:
        pass

    # 有效票价倍率（合并）
    price_multiplier = advance_multiplier * holiday_multiplier

    num_flights = rng.randint(4, 8)

    # Generate departure times between 06:00 and 21:00
    dep_slots = sorted(rng.sample(range(360, 1260), num_flights))

    flights = []
    for i, dep_min in enumerate(dep_slots):
        dep_h, dep_m = divmod(dep_min, 60)
        arr_min = dep_min + duration
        arr_h, arr_m = divmod(arr_min, 60)

        dep_time = f"{dep_h:02d}:{dep_m:02d}"
        arr_time = f"{arr_h:02d}:{arr_m:02d}"

        # Pick airline — OpenFlights has 25 airlines, fallback to hardcoded 8
        if loader and loader.is_loaded():
            airlines_data = list(loader.get_airlines().items())
            if airlines_data:
                airline_code, airline_info = airlines_data[rng.randint(0, len(airlines_data) - 1)]
                airline_name = airline_info.name_cn
            else:
                airline_code, airline_name = AIRLINES[i % len(AIRLINES)]
        else:
            airline_code, airline_name = AIRLINES[i % len(AIRLINES)]

        # Price variation: ±15% * 日期感知倍率
        eco_price = max(400, int(base_price * rng.uniform(0.85, 1.15) * price_multiplier))

        # Status: 93% normal, 5% delayed, 2% cancelled
        status_roll = rng.random()
        if status_roll < 0.93:
            status = "NORMAL"
            punctuality = rng.randint(88, 99)
        elif status_roll < 0.98:
            status = "DELAYED"
            punctuality = rng.randint(60, 85)
        else:
            status = "CANCELLED"
            punctuality = rng.randint(40, 60)

        # 基于购票提前天数计算可用座位百分比
        if days_before <= 0:
            seat_availability = rng.randint(15, 30)    # 15-30%
        elif days_before <= 3:
            seat_availability = rng.randint(30, 50)    # 30-50%
        elif days_before <= 7:
            seat_availability = rng.randint(50, 70)
        elif days_before <= 14:
            seat_availability = rng.randint(70, 85)
        elif days_before <= 30:
            seat_availability = rng.randint(85, 95)
        else:
            seat_availability = rng.randint(90, 100)

        flight_no = f"{airline_code}{1000 + i * 10 + rng.randint(1, 9)}"

        flights.append({
            "flightNo": flight_no,
            "airlineName": airline_name,
            "airlineCode": airline_code,
            "departureCity": from_city,
            "arrivalCity": to_city,
            "departureTime": dep_time,
            "arrivalTime": arr_time,
            "durationMinutes": duration,
            "economyPrice": eco_price,
            "businessPrice": round(eco_price * 2.5),
            "firstPrice": round(eco_price * 4.0),
            "status": status,
            "punctualityRate": punctuality,
            "availableSeatsPercent": seat_availability,
            "isDirect": True,
            "luggageAllowance": 20,
        })

    return flights


# ═══════════════════════════════════════════
#  Main entry point
# ═══════════════════════════════════════════

SYSTEM_PROMPT = """You are a flight data extraction assistant. Analyze web search results about flights
and return structured JSON with this exact format:
{
  "flights": [
    {
      "flightNo": "CA1234", "airlineName": "中国国航",
      "departureCity": "北京", "arrivalCity": "上海",
      "departureTime": "07:30", "arrivalTime": "09:45",
      "durationMinutes": 135, "economyPrice": 880,
      "businessPrice": 2200, "firstPrice": 3520,
      "status": "NORMAL", "punctualityRate": 95
    }
  ],
  "currency": "CNY"
}
Only use real information from the search results. Return {"flights": []} if no data found."""


def ai_search_flights(from_city: str, to_city: str, date_str: str) -> dict[str, Any]:
    """
    AI-powered flight search with three tiers:
    1. OpenFlights route data lookup (enriches data)
    2. Web search → LLM structuring (best)
    3. Web search → keyword extraction
    4. Smart route-based generation (fallback, always works)
    """
    tier = "fallback"
    flights = []

    # Try to initialize OpenFlights loader (may fail if CSV files absent)
    loader = None
    try:
        loader = get_loader()
    except Exception:
        pass

    # Tier 1 & 2: Try web search
    web_results = search_flights_web(from_city, to_city, date_str)
    if web_results:
        tier = "keyword"
        # Try LLM
        user_prompt = (
            f"Flights from {from_city} to {to_city} on {date_str}\n\n"
            + "\n---\n".join(web_results)
        )
        llm_result = call_llm(SYSTEM_PROMPT, user_prompt)
        if llm_result:
            try:
                parsed = json.loads(llm_result)
                if parsed.get("flights"):
                    flights = parsed["flights"]
                    tier = "web + ai"
            except json.JSONDecodeError:
                pass

        # Keyword extraction fallback
        if not flights:
            flights = _extract_keyword(web_results, from_city, to_city, loader=loader)
            if flights:
                tier = "web + keyword"

    # Tier 3: Smart generator (always works)
    if not flights:
        flights = _generate_flights(from_city, to_city, date_str, loader=loader)
        tier = "smart generator"

    return {"flights": flights, "source": tier, "query": {"from": from_city, "to": to_city, "date": date_str}}


def _extract_keyword(snippets: list[str], from_city: str, to_city: str,
                     loader=None) -> list[dict]:
    """Simple keyword-based extraction from web snippets."""
    flights = []
    seen = set()
    text = " ".join(snippets)

    if loader and loader.is_loaded():
        airlines_list = [(code, info.name_cn) for code, info in loader.get_airlines().items()]
    else:
        airlines_list = [("CA", "中国国航"), ("MU", "东方航空"), ("CZ", "南方航空"),
                         ("HU", "海南航空"), ("3U", "四川航空"), ("MF", "厦门航空")]

    for code, name in airlines_list:
        fns = re.findall(rf'{code}(\d{{3,4}})', text)
        for num in fns:
            fn = f"{code}{num}"
            if fn in seen:
                continue
            seen.add(fn)
            times = re.findall(r'(\d{1,2}[:：]\d{2})', text)
            prices = re.findall(r'[¥￥](\d{3,4})', text)
            flights.append({
                "flightNo": fn, "airlineName": name, "airlineCode": code,
                "departureCity": from_city, "arrivalCity": to_city,
                "departureTime": times[0] if times else "07:00",
                "arrivalTime": times[1] if len(times) > 1 else "09:00",
                "durationMinutes": 135, "economyPrice": int(prices[0]) if prices else 880,
                "businessPrice": int(prices[0]) * 2 + 100 if prices else 2200,
                "firstPrice": int(prices[0]) * 4 if prices else 3520,
                "status": "NORMAL", "punctualityRate": 92,
                "isDirect": True, "luggageAllowance": 20,
            })
    return flights[:10]
