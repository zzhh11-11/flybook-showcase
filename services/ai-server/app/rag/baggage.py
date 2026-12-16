"""Keep published baggage policies distinct from each departure's allowance."""

from __future__ import annotations

import asyncio
import re
from datetime import datetime, timedelta, timezone

from app.services.backend_flight_client import (
    BackendFlightClient,
    BackendFlightSearchError,
    BackendUnavailableError,
)

_NUMBER = re.compile(r"(?<![A-Z0-9])([A-Z][A-Z0-9]|[0-9][A-Z])\s?(\d{3,4})(?![A-Z0-9])", re.I)
_DATE = re.compile(r"(?:(\d{4})[-/年])?(\d{1,2})[-/月](\d{1,2})日?")
_POLICY = "以上是通用规定，具体航班请以详情页的行李额为准。提供航班号和出发日期后，我可以帮你核对。"


def is_allowance_question(text: str) -> bool:
    if not isinstance(text, str):
        return False
    if any(w in text for w in ("随身", "手提", "登机箱", "超重", "超额", "违禁", "液体", "丢失", "延误行李")):
        return False
    return any(w in text for w in ("行李额", "行李限额", "托运额度", "免费托运", "托运行李限重")) or (
        ("行李" in text or "托运" in text)
        and any(w in text.lower() for w in ("多少斤", "几公斤", "多少公斤", "多重", "重量", "多少千克", "几件", "多少件", "带多少", "托运多少", "kg", "限重"))
    )


def has_flight_number(text: str) -> bool:
    return is_allowance_question(text) and bool(_NUMBER.search(text))


def policy_note(text: str) -> str:
    return _POLICY if is_allowance_question(text) and not has_flight_number(text) else ""


def _date_filter(text: str) -> str:
    today = datetime.now(timezone(timedelta(hours=8))).date()
    for word, offset in (("大后天", 3), ("后天", 2), ("明天", 1), ("今天", 0)):
        if word in text:
            return (today + timedelta(days=offset)).isoformat()
    match = _DATE.search(text)
    if not match:
        return ""
    year, month, day = match.groups()
    return f"{year + '-' if year else ''}{int(month):02}-{int(day):02}"


async def flight_allowance(text: str) -> str | None:
    """Resolve an exact upcoming flight. Never substitute an unrelated generic allowance."""
    if not has_flight_number(text):
        return None
    numbers = {a.upper() + n for a, n in _NUMBER.findall(text)}
    if len(numbers) != 1:
        return "请一次提供一个航班号和出发日期，我会按具体班次核对行李额。"
    number = numbers.pop()
    date = _date_filter(text)
    try:
        flights = await asyncio.to_thread(BackendFlightClient().find_flights_by_number, number)
    except (BackendUnavailableError, BackendFlightSearchError):
        return f"暂时无法读取 {number} 的行李额。请稍后重试或核对该航班详情页。"
    matches = [
        f for f in flights
        if str(f.get("flightNo", "")).upper() == number
        and f.get("departureTime")
        and str(f["departureTime"])[:10].endswith(date)
    ]
    if not matches:
        return f"未查到 {date} {number} 对应的待起飞班次，请核对航班号和出发日期。"
    if len(matches) > 1:
        return f"查到多个 {number} 班次，请补充具体出发日期，以便核对行李额。"
    flight = matches[0]
    allowance = flight.get("luggageAllowance")
    if not isinstance(allowance, (int, float)) or allowance < 0:
        return f"{number} 的详情中暂未公布行李额，请核对客票条款。"
    departure = str(flight["departureTime"])[:16].replace("T", " ")
    answer = f"根据航班详情，{departure} 起飞的 {number} 行李额为 {allowance:g} 公斤。"
    if "件" in text:
        answer += "详情未注明件数，请以客票条款为准。"
    return answer
