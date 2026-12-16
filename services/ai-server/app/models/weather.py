from typing import Optional
from pydantic import BaseModel


class WeatherRequest(BaseModel):
    city: str
    start_date: Optional[str] = None
    end_date: Optional[str] = None
