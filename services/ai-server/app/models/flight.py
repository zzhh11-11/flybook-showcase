from typing import Optional
from pydantic import BaseModel


class FlightSearchResponse(BaseModel):
    code: int = 200
    data: list = []
    source: str = "flight-ticket-mcp"


class FlightInfoResponse(BaseModel):
    code: int = 200
    data: Optional[dict] = None
    source: str = "flight-ticket-mcp"


class FlightStatusResponse(BaseModel):
    code: int = 200
    data: Optional[dict] = None
    source: str = "flight-ticket-mcp"


class TransferRequest(BaseModel):
    from_place: str = "北京"
    transfer: str = "香港"
    to: str = "纽约"
    min_time: float = 2.0
    max_time: float = 5.0
