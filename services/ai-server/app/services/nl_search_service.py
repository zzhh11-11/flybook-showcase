"""
Natural Language Flight Search Service.

Parses free-form user queries into structured search parameters,
executes flight searches, and returns human-readable summaries.

Supports:
- Explicit queries: "周五下午北京飞上海，1500以内"
- Elastic intent: "去个暖和的地方度假" → inferred destinations
- Regex fallback when LLM is unavailable
"""

from __future__ import annotations

import json
import logging
import re
from datetime import datetime, timedelta, timezone
from typing import Any, Dict, List, Optional, Tuple

from app.services.backend_flight_client import (
    BackendFlightSearchError,
    BackendUnavailableError,
    backend_flight_client,
)
from app.utils.llm_client import call_llm, _redact_pii

logger = logging.getLogger(__name__)


class NLQueryParseError(Exception):
    """Raised when a natural language query cannot be parsed into flight search parameters."""

    def __init__(self, message: str = "无法理解您的需求，请提供出发地和目的地"):
        super().__init__(message)
        self.message = message


# ---------------------------------------------------------------------------
# City / IATA mappings
# ---------------------------------------------------------------------------

CITY_TO_IATA: Dict[str, str] = {
    "北京": "PEK", "上海": "SHA", "广州": "CAN", "深圳": "SZX",
    "成都": "CTU", "杭州": "HGH", "武汉": "WUH", "重庆": "CKG",
    "西安": "XIY", "昆明": "KMG", "三亚": "SYX", "南京": "NKG",
    "长沙": "CSX", "郑州": "CGO", "青岛": "TAO", "大连": "DLC",
    "厦门": "XMN", "贵阳": "KWE", "兰州": "LHW",
    "沈阳": "SHE", "天津": "TSN", "海口": "HAK", "哈尔滨": "HRB",
    "乌鲁木齐": "URC", "呼和浩特": "HET", "济南": "TNA", "宁波": "NGB",
    "丽江": "LJG", "西双版纳": "JHG", "敦煌": "DNH", "拉萨": "LXA",
    "台北": "TPE", "香港": "HKG",
}

IATA_TO_CITY: Dict[str, str] = {v: k for k, v in CITY_TO_IATA.items()}

# English city names for the same airports, used when the client requests
# English output (so the NL summary matches the UI language).
IATA_TO_CITY_EN: Dict[str, str] = {
    "PEK": "Beijing", "SHA": "Shanghai", "CAN": "Guangzhou", "SZX": "Shenzhen",
    "CTU": "Chengdu", "HGH": "Hangzhou", "WUH": "Wuhan", "CKG": "Chongqing",
    "XIY": "Xi'an", "KMG": "Kunming", "SYX": "Sanya", "NKG": "Nanjing",
    "CSX": "Changsha", "CGO": "Zhengzhou", "TAO": "Qingdao", "DLC": "Dalian",
    "XMN": "Xiamen", "KWE": "Guiyang", "LHW": "Lanzhou",
    "SHE": "Shenyang", "TSN": "Tianjin", "HAK": "Haikou", "HRB": "Harbin",
    "URC": "Urumqi", "HET": "Hohhot", "TNA": "Jinan", "NGB": "Ningbo",
    "LJG": "Lijiang", "JHG": "Xishuangbanna", "DNH": "Dunhuang", "LXA": "Lhasa",
    "TPE": "Taipei", "HKG": "Hong Kong",
}

# English airline names keyed by IATA code (mirrors the frontend entity dictionary),
# used so English NL summaries don't embed Chinese airline names.
AIRLINE_NAME_EN: Dict[str, str] = {
    "3U": "Sichuan Airlines", "7C": "Jeju Air", "8L": "Lucky Air", "9C": "Spring Airlines",
    "9D": "Genghis Khan Airlines", "9H": "Changan Airlines", "A6": "Hunan Airlines",
    "AK": "AirAsia", "AQ": "9 Air", "BX": "Air Busan", "CA": "Air China",
    "CZ": "China Southern Airlines", "DR": "Ruili Airlines", "DZ": "Donghai Airlines",
    "EJ": "EJ Air", "EU": "Chengdu Airlines", "FD": "Thai AirAsia", "FM": "Shanghai Airlines",
    "FU": "Fuzhou Airlines", "G5": "China Express Airlines", "GJ": "Loong Air",
    "GS": "Tianjin Airlines", "GT": "Air Guilin", "GX": "GX Airlines",
    "GY": "Colorful Guizhou Airlines", "GZ": "Guangxi Airlines", "H9": "Himalaya Airlines",
    "HB": "Greater Bay Airlines", "HO": "Juneyao Airlines", "HU": "Hainan Airlines",
    "JD": "Beijing Capital Airlines", "KN": "China United Airlines", "KY": "Kunming Airlines",
    "LT": "Longjiang Airlines", "MF": "Xiamen Airlines", "MR": "Hunnu Air",
    "MU": "China Eastern Airlines", "NS": "Hebei Airlines", "OQ": "Chongqing Airlines",
    "PN": "West Air", "QW": "Qingdao Airlines", "RS": "Air Seoul", "RY": "Jiangxi Airlines",
    "SC": "Shandong Airlines", "TV": "Tibet Airlines", "TW": "T'way Air",
    "UO": "Hong Kong Express", "UQ": "Urumqi Air", "Y8": "Suparna Airlines",
    "ZH": "Shenzhen Airlines",
}


# ---------------------------------------------------------------------------
# City extraction helpers
# ---------------------------------------------------------------------------

def _to_iata(city: Optional[str]) -> Optional[str]:
    """Convert a Chinese city name or IATA code to an IATA code."""
    if not city:
        return None
    name = str(city).strip().upper()
    if name in IATA_TO_CITY:
        return name
    return CITY_TO_IATA.get(name)


def _extract_cities(text: str) -> Tuple[Optional[str], Optional[str], bool]:
    """Extract departure and arrival cities from a message.

    Returns a tuple of (from_iata, to_iata, is_directional).  Directional
    patterns such as ``从 A 到 B``, ``A 到 B``, ``A 飞 B``, ``A 去 B`` and
    ``A 前往 B`` are recognised first.  When no direction word is present the
    first two cities in message order are returned as a fallback.
    """
    direction_words = "到|去|飞|前往"
    matches: List[Tuple[int, str, str]] = []

    for src_name, src_iata in CITY_TO_IATA.items():
        for dst_name, dst_iata in CITY_TO_IATA.items():
            if src_name == dst_name:
                continue
            pattern = rf"(?:从\s*)?{re.escape(src_name)}(?:\s*出发)?\s*(?:{direction_words})\s*{re.escape(dst_name)}"
            for match in re.finditer(pattern, text):
                matches.append((match.start(), src_iata, dst_iata))

    if matches:
        matches.sort(key=lambda x: x[0])
        return matches[0][1], matches[0][2], True

    # Fallback: cities in order of first appearance.
    found: List[Tuple[int, str]] = []
    for city_name, iata in CITY_TO_IATA.items():
        for match in re.finditer(re.escape(city_name), text):
            found.append((match.start(), iata))
    found.sort(key=lambda x: x[0])

    seen: set = set()
    ordered: List[str] = []
    for _, iata in found:
        if iata not in seen:
            seen.add(iata)
            ordered.append(iata)

    if len(ordered) >= 2:
        return ordered[0], ordered[1], False
    if len(ordered) == 1:
        return ordered[0], None, False
    return None, None, False


# ---------------------------------------------------------------------------
# Elastic intent: warm destinations, popular holiday spots, etc.
# ---------------------------------------------------------------------------

ELASTIC_TARGETS: Dict[str, List[str]] = {
    "暖和": ["三亚", "海口", "厦门", "西双版纳", "昆明"],
    "滑雪": ["哈尔滨", "乌鲁木齐"],
    "海滩": ["三亚", "厦门", "青岛", "大连", "海口"],
    "历史": ["西安", "南京", "北京", "敦煌", "拉萨"],
    "美食": ["成都", "重庆", "广州", "长沙", "西安"],
    "购物": ["上海", "北京", "深圳", "杭州"],
    "自然": ["丽江", "昆明", "敦煌", "西双版纳", "贵阳"],
    "度假": ["三亚", "厦门", "丽江", "海口", "敦煌"],
}

_CABIN_KEYWORDS: Dict[str, str] = {
    "经济舱": "economy", "商务舱": "business", "头等舱": "first",
    "economy": "economy", "business": "business", "first": "first",
}

# ---------------------------------------------------------------------------
# LLM prompt for structured parsing
# ---------------------------------------------------------------------------

PARSE_SYSTEM_PROMPT = """你是一个航班搜索参数提取助手。从用户的自然语言中提取结构化搜索参数。

## 城市到IATA代码映射
{ city_map }

## 输出格式
严格输出以下JSON格式：
{
  "from": "出发城市中文名或IATA代码",
  "to": "目的城市中文名或IATA代码",
  "date": "YYYY-MM-DD格式日期",
  "maxPrice": 最大预算整数或null,
  "cabin": "economy/business/first 或 null",
  "passengers": 乘客数量整数或null,
  "preferDirect": true/false/null,
  "intentType": "explicit" 或 "elastic",
  "elasticReason": "弹性意图推断原因（仅当intentType为elastic时填写）"
}

## 规则
1. 日期相对表达转换："今天"=当前日期，"明天"=当前日期+1天，"后天"=当前日期+2天，"周五/周五下午"=最近的下周五
2. 如果不确定from，使用"北京"作为默认出发地
3. 如果提到"暖和的地方"、"度假"、"滑雪"等模糊目的地，推断合适城市填入to字段，intentType设为"elastic"
4. "1500以内"、"不超过2000" → maxPrice
5. "直飞"、"直达" → preferDirect: true
6. "2个人"、"两人" → passengers: 2
7. 日期无法确定时，默认使用明天
8. 不要添加任何额外文本，只输出JSON"""


# ---------------------------------------------------------------------------
# NLSearchService
# ---------------------------------------------------------------------------

_CST = timezone(timedelta(hours=8))


def _now() -> datetime:
    """Current time in China Standard Time (UTC+8), evaluated on every call.

    A class-level ``TODAY = datetime.now()`` is evaluated only once at import
    time, so a long-running process serves a stale "today" and relative dates
    (``明天``/``后天``) resolve to the wrong day. The AI container also runs in
    UTC, where a naive ``datetime.now()`` is a day behind during 00:00–08:00 CST.
    """
    return datetime.now(_CST)


class NLSearchService:
    """Natural language flight search service.

    Takes free-form user text, extracts structured search parameters via LLM
    (or regex fallback), executes the search, and returns a human-readable
    summary with structured results.
    """

    @property
    def TODAY(self) -> datetime:
        """Current day in CST — recomputed on each access, never cached."""
        return _now()

    def parse_query(self, text: str) -> Dict[str, Any]:
        """Parse a natural language query into structured parameters.

        Returns a dict with keys:
          from, to, date, maxPrice, cabin, passengers, preferDirect,
          intentType, elasticReason
        """
        # Try LLM parsing first
        result = self._parse_with_llm(text)
        if result:
            logger.info("NL search parsed via LLM: from=%s to=%s date=%s",
                         _redact_pii(str(result.get("from", "?"))),
                         _redact_pii(str(result.get("to", "?"))),
                         result.get("date", "?"))
            return result

        # Fallback to regex-based parsing
        logger.info("NL search falling back to regex parsing")
        return self._parse_with_regex(text)

    def search_and_summarize(self, text: str, language: Optional[str] = None) -> Dict[str, Any]:
        """Full pipeline: parse query, search flights, generate summary.

        Returns:
            {
                "parsed": { ... structured params ... },
                "results": [ ... flight objects ... ],
                "summary": "... natural language summary ...",
                "source": "nl-search",
                "searchSource": "backend",
            }
        """
        parsed = self.parse_query(text)

        from_code = parsed.get("from", "PEK")
        to_code = parsed.get("to", "SHA")
        date = parsed.get("date", self._tomorrow_str())

        flight_vos = backend_flight_client.search_flights(from_code, to_code, date)
        flights = [self._map_flight_vo_to_nl_result(f) for f in flight_vos]

        # Apply filters from parsed params
        raw_count = len(flights)
        flights = self._apply_filters(flights, parsed)

        # Only display up to 10 flights; summary should match actual results
        displayed_flights = flights[:10]

        # Generate summary. raw_count lets the summary distinguish "no flights at all"
        # from "flights existed but were filtered out by budget / direct preference".
        summary = self._generate_summary(displayed_flights, parsed, raw_count, language)

        return {
            "parsed": parsed,
            "results": displayed_flights,
            "summary": summary,
            "source": "nl-search",
            "searchSource": "backend",
        }

    def _map_flight_vo_to_nl_result(self, flight: dict) -> dict:
        """Map a Java backend FlightVO dict to the NL search result shape."""
        return {
            "flightNo": flight.get("flightNo"),
            "airlineName": flight.get("airlineName"),
            "airlineCode": flight.get("airlineCode"),
            "departureCity": flight.get("departureCity"),
            "arrivalCity": flight.get("arrivalCity"),
            "departureTime": flight.get("departureTime"),
            "arrivalTime": flight.get("arrivalTime"),
            "durationMinutes": flight.get("durationMinutes"),
            "economyPrice": flight.get("economyPrice"),
            "businessPrice": flight.get("businessPrice"),
            "firstPrice": flight.get("firstPrice"),
            "economySeats": flight.get("economySeats"),
            "businessSeats": flight.get("businessSeats"),
            "firstSeats": flight.get("firstSeats"),
            "status": flight.get("status"),
            "punctualityRate": flight.get("punctualityRate"),
            "isDirect": flight.get("isDirect", True),
            "luggageAllowance": flight.get("luggageAllowance", 20),
        }

    # ── LLM parsing ───────────────────────────────────────────────────

    def _parse_with_llm(self, text: str) -> Optional[Dict[str, Any]]:
        """Use LLM to extract structured search parameters from text."""
        city_map_str = json.dumps(CITY_TO_IATA, ensure_ascii=False)
        system_prompt = PARSE_SYSTEM_PROMPT.replace("{ city_map }", city_map_str)

        today_str = self.TODAY.strftime("%Y-%m-%d")
        user_prompt = f"当前日期：{today_str}（周{['一','二','三','四','五','六','日'][self.TODAY.weekday()]}）\n\n用户输入：{text}"

        try:
            llm_result = call_llm(system_prompt, user_prompt)
            if not llm_result:
                return None

            # Strip markdown code fences
            cleaned = re.sub(r"^```(?:json)?\s*", "", llm_result.strip())
            cleaned = re.sub(r"\s*```$", "", cleaned)

            parsed = json.loads(cleaned)
            return self._normalize_parsed(parsed, text)
        except (json.JSONDecodeError, Exception) as e:
            logger.debug("LLM parse failed: %s", e)
            return None

    def _normalize_parsed(self, parsed: Dict[str, Any], original_text: str) -> Dict[str, Any]:
        """Normalize and validate parsed parameters."""
        result: Dict[str, Any] = {
            "from": "PEK",
            "to": "SHA",
            "date": self._tomorrow_str(),
            "maxPrice": None,
            "cabin": None,
            "passengers": 1,
            "preferDirect": None,
            "intentType": "explicit",
            "elasticReason": None,
        }

        # Merge what LLM returned (normalise city names to IATA codes)
        from_val = parsed.get("from")
        if from_val:
            result["from"] = _to_iata(from_val) or from_val

        to_val = parsed.get("to")
        if to_val:
            result["to"] = _to_iata(to_val) or to_val

        # Trust explicit directional patterns over LLM ordering to avoid
        # reversed routes such as "上海飞北京" being parsed as PEK->SHA.
        from_iata, to_iata, is_directional = _extract_cities(original_text)
        if is_directional:
            result["from"] = from_iata
            result["to"] = to_iata

        # If the original text contains no recognizable city and is not an
        # elastic intent, fail loudly instead of silently defaulting to PEK->SHA.
        is_elastic = parsed.get("intentType") == "elastic" or any(
            kw in original_text for kw in ELASTIC_TARGETS
        )
        if from_iata is None and to_iata is None and not is_elastic:
            raise NLQueryParseError()

        # If a known departure city is present but the destination could not be
        # resolved and a direction word appears after it, the user supplied an
        # unknown/invalid destination. Fail instead of falling back to a default.
        if from_iata is not None and to_iata is None and not is_elastic:
            from_city_name = IATA_TO_CITY.get(from_iata, "")
            from_pos = original_text.find(from_city_name)
            if from_pos >= 0 and re.search(
                r"\s*(?:到|去|飞|前往)\s*\S", original_text[from_pos:]
            ):
                raise NLQueryParseError()

        date_val = parsed.get("date")
        if date_val and re.match(r"\d{4}-\d{2}-\d{2}", str(date_val)):
            result["date"] = date_val

        if parsed.get("maxPrice") is not None:
            try:
                result["maxPrice"] = int(parsed["maxPrice"])
            except (ValueError, TypeError):
                pass

        cabin = parsed.get("cabin")
        if cabin and cabin.lower() in ("economy", "business", "first"):
            result["cabin"] = cabin.lower()

        if parsed.get("passengers") is not None:
            try:
                p = int(parsed["passengers"])
                result["passengers"] = max(1, min(p, 9))
            except (ValueError, TypeError):
                pass

        if parsed.get("preferDirect") is not None:
            result["preferDirect"] = bool(parsed["preferDirect"])

        intent_type = parsed.get("intentType")
        if intent_type in ("explicit", "elastic"):
            result["intentType"] = intent_type

        elastic_reason = parsed.get("elasticReason")
        if elastic_reason:
            result["elasticReason"] = elastic_reason

        return result

    # ── Regex fallback parsing ────────────────────────────────────────

    def _parse_with_regex(self, text: str) -> Dict[str, Any]:
        """Regex-based fallback for extracting search parameters."""
        result: Dict[str, Any] = {
            "from": "PEK",
            "to": "SHA",
            "date": self._tomorrow_str(),
            "maxPrice": None,
            "cabin": None,
            "passengers": 1,
            "preferDirect": None,
            "intentType": "explicit",
            "elasticReason": None,
        }

        # Extract cities with direction awareness.
        from_iata, to_iata, _is_directional = _extract_cities(text)

        # Elastic intent check
        has_elastic_keyword = False
        for keyword, targets in ELASTIC_TARGETS.items():
            if keyword in text:
                has_elastic_keyword = True
                result["intentType"] = "elastic"
                result["elasticReason"] = f"用户想找{keyword}的目的地"
                result["to"] = _to_iata(targets[0]) or targets[0]
                # If user specified a departure city, extract it
                if from_iata:
                    result["from"] = from_iata
                break

        # If the query contains no recognizable city and no elastic intent,
        # fail loudly instead of silently defaulting to PEK->SHA.
        if from_iata is None and to_iata is None and not has_elastic_keyword:
            raise NLQueryParseError()

        # If a known departure city is present but the destination could not be
        # resolved and a direction word appears after it, the user supplied an
        # unknown/invalid destination. Fail instead of falling back to a default.
        if from_iata is not None and to_iata is None and not has_elastic_keyword:
            from_city_name = IATA_TO_CITY.get(from_iata, "")
            from_pos = text.find(from_city_name)
            if from_pos >= 0 and re.search(
                r"\s*(?:到|去|飞|前往)\s*\S", text[from_pos:]
            ):
                raise NLQueryParseError()

        # Explicit routes: use directed pair if available, otherwise fallback
        if result["intentType"] != "elastic":
            if from_iata:
                result["from"] = from_iata
            if to_iata:
                result["to"] = to_iata

        # Date extraction
        result["date"] = self._extract_date(text)

        # Max price
        price_match = re.search(r"(?:不超过|低于|以内|少于|budget\s*[:：]?\s*)\s*(\d+)", text)
        if price_match:
            result["maxPrice"] = int(price_match.group(1))
        else:
            # Also match "1500以内" patterns
            price_match2 = re.search(r"(\d{3,4})\s*(?:以内|以下|之内|预算)", text)
            if price_match2:
                result["maxPrice"] = int(price_match2.group(1))

        # Cabin class
        for keyword, cabin in _CABIN_KEYWORDS.items():
            if keyword in text:
                result["cabin"] = cabin
                break

        # Passengers
        pax_match = re.search(r"(\d+)\s*人|(\d+)\s*位|(\d+)\s*名|(\d+)\s*个", text)
        if pax_match:
            count = int(pax_match.group(1) or pax_match.group(2) or pax_match.group(3) or pax_match.group(4) or 1)
            result["passengers"] = max(1, min(count, 9))

        # Direct preference
        if re.search(r"直飞|直达|直航", text):
            result["preferDirect"] = True

        return result

    def _extract_date(self, text: str) -> str:
        """Extract date from Chinese/English text expressions."""
        today = self.TODAY

        # Absolute date: YYYY-MM-DD or YYYY/MM/DD or YYYY年MM月DD日
        abs_match = re.search(r"(\d{4})[-/年](\d{1,2})[-/月](\d{1,2})日?", text)
        if abs_match:
            try:
                y, m, d = int(abs_match.group(1)), int(abs_match.group(2)), int(abs_match.group(3))
                return f"{y:04d}-{m:02d}-{d:02d}"
            except ValueError:
                pass

        # Relative dates
        if re.search(r"今天|今日", text):
            return today.strftime("%Y-%m-%d")
        if re.search(r"明天|明日", text):
            return (today + timedelta(days=1)).strftime("%Y-%m-%d")
        if re.search(r"后天|后日", text):
            return (today + timedelta(days=2)).strftime("%Y-%m-%d")
        if re.search(r"大后天", text):
            return (today + timedelta(days=3)).strftime("%Y-%m-%d")

        # Day of week (find next occurrence)
        weekday_names_cn = ["周一", "周二", "周三", "周四", "周五", "周六", "周日",
                            "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日",
                            "礼拜一", "礼拜二", "礼拜三", "礼拜四", "礼拜五", "礼拜六", "礼拜天"]
        weekday_names_en = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]

        for i, names in enumerate([
            ["周一", "星期一", "礼拜一", "monday"],
            ["周二", "星期二", "礼拜二", "tuesday"],
            ["周三", "星期三", "礼拜三", "wednesday"],
            ["周四", "星期四", "礼拜四", "thursday"],
            ["周五", "星期五", "礼拜五", "friday"],
            ["周六", "星期六", "礼拜六", "saturday"],
            ["周日", "星期天", "星期日", "礼拜天", "礼拜日", "sunday"],
        ]):
            for name in names:
                if name in text.lower():
                    delta = (i - today.weekday()) % 7
                    if delta == 0:
                        delta = 7  # "this Friday" when today is Friday → next week
                    return (today + timedelta(days=delta)).strftime("%Y-%m-%d")

        # Period of day hints
        period_hints = {
            "上午": 0, "中午": 0, "下午": 0, "傍晚": 0, "晚上": 0,
            "morning": 0, "afternoon": 0, "evening": 0,
        }
        # These don't change the date, just hint (not implemented yet)

        # Default to tomorrow if no date found
        return (today + timedelta(days=1)).strftime("%Y-%m-%d")

    # ── Filtering ──────────────────────────────────────────────────────

    def _apply_filters(self, flights: List[Dict], parsed: Dict[str, Any]) -> List[Dict]:
        """Apply parsed constraints to filter/sort flight results."""
        if not flights:
            return flights

        filtered = list(flights)

        # Filter by max price
        max_price = parsed.get("maxPrice")
        if max_price:
            filtered = [f for f in filtered if f.get("economyPrice", 999999) <= max_price]

        # Filter by direct flight preference
        if parsed.get("preferDirect"):
            direct = [f for f in filtered if f.get("isDirect")]
            if direct:
                filtered = direct

        # Filter cancelled flights (Chinese or English status values)
        cancelled_statuses = {"CANCELLED", "CANCELED", "取消"}
        filtered = [
            f
            for f in filtered
            if str(f.get("status") or "").upper() not in cancelled_statuses
        ]

        # Sort: cheapest first (unless user wanted speed prioritized)
        filtered.sort(key=lambda f: f.get("economyPrice", 99999))

        return filtered

    # ── Summary generation ────────────────────────────────────────────

    def _generate_summary(self, flights: List[Dict], parsed: Dict[str, Any],
                          raw_count: int = 0, language: Optional[str] = None) -> str:
        """Generate a natural language summary of search results.

        ``raw_count`` is the number of flights returned by the backend *before*
        filters were applied. When it is greater than zero but ``flights`` is
        empty, the flights exist for the route/date but none satisfied the user's
        constraints (e.g. a budget cap) — reporting "未找到航班" would be wrong.

        ``language`` selects the output language; anything starting with "en"
        produces an English summary (matching an English UI), otherwise Chinese.
        """
        is_en = (language or "").lower().startswith("en")

        def local_city(code: str) -> str:
            if is_en:
                return IATA_TO_CITY_EN.get(code) or code
            return IATA_TO_CITY.get(code) or code

        from_code = parsed.get("from", "unknown" if is_en else "未知")
        to_code = parsed.get("to", "unknown" if is_en else "未知")
        from_city = local_city(from_code)
        to_city = local_city(to_code)
        date = parsed.get("date", "unknown date" if is_en else "未知日期")
        intent_type = parsed.get("intentType", "explicit")

        if not flights:
            # Flights existed but were all filtered out by the parsed constraints.
            if raw_count and raw_count > 0:
                max_price = parsed.get("maxPrice")
                if max_price:
                    if is_en:
                        return (
                            f"Found {raw_count} flights from {from_city} to {to_city} on {date}, "
                            f"but none within your ¥{max_price} budget. "
                            "Try raising the budget or choosing another date."
                        )
                    return (
                        f"从{from_city}到{to_city}在{date}共找到 {raw_count} 个航班，"
                        f"但没有符合您 {max_price} 元预算的航班。"
                        "建议放宽预算或调整日期后重试。"
                    )
                if is_en:
                    return (
                        f"Found {raw_count} flights from {from_city} to {to_city} on {date}, "
                        "but none matched your filters. Try adjusting the filters."
                    )
                return (
                    f"从{from_city}到{to_city}在{date}共找到 {raw_count} 个航班，"
                    "但没有符合您筛选条件的航班。建议调整筛选条件后重试。"
                )

            reason = ""
            if intent_type == "elastic":
                reason = parsed.get("elasticReason", "")
            if is_en:
                suffix = f" (suggested destination: {reason})" if reason else ""
                return (
                    f"Sorry, no flights found from {from_city} to {to_city} on {date}.{suffix} "
                    "Try another date or departure city."
                )
            return (
                f"抱歉，未找到从{from_city}到{to_city}在{date}的航班。"
                f"{'（推荐目的地：' + reason + '）' if reason else ''}"
                "建议您调整日期或出发城市后重试。"
            )

        count = len(flights)

        # Find cheapest
        cheapest = min(flights, key=lambda f: f.get("economyPrice", 99999))
        # Find fastest
        fastest = min(flights, key=lambda f: f.get("durationMinutes", 9999))

        if is_en:
            def _en_airline(f: Dict) -> str:
                code = str(f.get("airlineCode") or "").upper()
                return AIRLINE_NAME_EN.get(code) or f.get("airlineName", "")

            cheapest_price = cheapest.get("economyPrice", "N/A")
            cheapest_fn = cheapest.get("flightNo", "N/A")
            cheapest_airline = _en_airline(cheapest)
            parts = [
                f"Found {count} flights from {from_city} to {to_city}",
                f"Cheapest is {cheapest_airline} {cheapest_fn}, economy ¥{cheapest_price}",
            ]
            fastest_dur = fastest.get("durationMinutes", 0)
            fastest_fn = fastest.get("flightNo", "N/A")
            fastest_airline = _en_airline(fastest)
            if fastest_dur:
                hours, mins = divmod(fastest_dur, 60)
                if hours and mins:
                    dur_str = f"{hours}h{mins}m"
                elif hours:
                    dur_str = f"{hours}h"
                else:
                    dur_str = f"{mins}m"
                parts.append(f"Fastest is {fastest_airline} {fastest_fn}, {dur_str}")
            prices_en = [f.get("economyPrice", 0) for f in flights if f.get("economyPrice")]
            if len(prices_en) > 1:
                parts.append(f"Price range ¥{min(prices_en)}-{max(prices_en)}")
            direct_count_en = sum(1 for f in flights if f.get("isDirect"))
            if direct_count_en > 0:
                parts.append(f"{direct_count_en} are non-stop")
            if intent_type == "elastic" and parsed.get("elasticReason"):
                parts.append(f"match for your '{parsed['elasticReason']}' request")
            return ", ".join(parts) + ".\n\nTell me your preferences (budget, timing) and I'll help you choose the best one."

        summary_parts = [f"为您找到 {count} 个从{from_city}到{to_city}的航班"]

        # Cheapest info
        cheapest_price = cheapest.get("economyPrice", "未知")
        cheapest_fn = cheapest.get("flightNo", "未知")
        cheapest_airline = cheapest.get("airlineName", "")
        summary_parts.append(f"最便宜的是{cheapest_airline}{cheapest_fn}，经济舱{cheapest_price}元")

        # Fastest info
        fastest_dur = fastest.get("durationMinutes", 0)
        fastest_fn = fastest.get("flightNo", "未知")
        fastest_airline = fastest.get("airlineName", "")
        if fastest_dur:
            hours, mins = divmod(fastest_dur, 60)
            if hours > 0:
                dur_str = f"{hours}小时{mins}分钟" if mins else f"{hours}小时"
            else:
                dur_str = f"{mins}分钟"
            summary_parts.append(f"最快的是{fastest_airline}{fastest_fn}，飞行时长{dur_str}")

        # Price range
        prices = [f.get("economyPrice", 0) for f in flights if f.get("economyPrice")]
        if len(prices) > 1:
            summary_parts.append(f"价格区间{min(prices)}-{max(prices)}元")

        # Direct flight ratio
        direct_count = sum(1 for f in flights if f.get("isDirect"))
        if direct_count > 0:
            summary_parts.append(f"其中{direct_count}个为直飞航班")

        # Elastic intent note
        if intent_type == "elastic" and parsed.get("elasticReason"):
            summary_parts.append(f"（根据您 '{parsed['elasticReason']}' 的需求匹配）")

        return "，".join(summary_parts) + "。\n\n您可以告诉我更多偏好（如价格预算、时间偏好），我来帮您筛选最优选择。"

    # ── Helpers ────────────────────────────────────────────────────────

    @staticmethod
    def _tomorrow_str() -> str:
        return (_now() + timedelta(days=1)).strftime("%Y-%m-%d")


# Singleton
nl_search_service = NLSearchService()
