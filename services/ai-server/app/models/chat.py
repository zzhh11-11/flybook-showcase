from typing import Optional
from pydantic import BaseModel


class ChatRequest(BaseModel):
    message: str
    context: Optional[dict] = None


class ChatResponse(BaseModel):
    reply: str
    intent: str
    actions: Optional[list] = None


class RecommendRequest(BaseModel):
    from_city: Optional[str] = None
    to_city: Optional[str] = None
    limit: int = 3
