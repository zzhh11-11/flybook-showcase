"""
Recommendation API Router.

Endpoint classification:
  INTERNAL (called by backend services or admin tooling; frontend does NOT call these directly):
    GET /api/recommend/for-you      — personalised flight recommendations
    GET /api/recommend/price-trend   — price trend + buy/hold suggestion
    GET /api/recommend/destination   — seasonal destination recommendations

User identity: the Java backend default-denies ``/api/**`` and resolves the
account from the JWT, so these endpoints forward the caller's credentials into
:mod:`app.agents.user_context` (same mechanism as the LangGraph chat routes).
The ``user_id`` query parameter is accepted for backwards compatibility but is
**not** used for authorisation — the token is.
"""

from typing import Optional

from fastapi import APIRouter, Query, Request

from app.agents.user_context import (
    clear_user_context,
    set_current_user_id,
    set_user_access_token,
)
from app.rag.langgraph_router import _extract_caller_credentials
from app.services.recommend_service import recommend_service, RecommendationUnavailable

router = APIRouter(prefix="/api/recommend", tags=["recommend"])


def _bind_caller(request: Request) -> None:
    """Populate the request-scoped user context from the incoming credentials."""
    token, user_id = _extract_caller_credentials(request)
    set_user_access_token(token)
    set_current_user_id(user_id)


@router.get("/for-you")
def for_you(
    request: Request,
    user_id: str = Query("", description="Ignored for authorisation — the JWT identifies the account"),
):
    """Return 3-5 personalised flight recommendations.

    Each recommendation includes:
      - flight_id, score, reason (natural language)
      - price_trend  (rising/falling/stable + buy_now/wait suggestion)
      - on_time_score (0-100, risk label)
    """
    _bind_caller(request)
    try:
        result = recommend_service.recommend_by_preference(user_id)
        return {"code": 200, "data": result}
    except RecommendationUnavailable as e:
        # Backend unavailable: return 503, do NOT fallback to user_id="1"
        return {"code": 503, "message": f"推荐服务暂时不可用，请稍后重试: {str(e)}", "data": []}
    except Exception as e:
        return {"code": 500, "message": f"Recommendation failed: {str(e)}", "data": []}
    finally:
        clear_user_context()


@router.get("/price-trend")
def price_trend(
    request: Request,
    flight_id: str = Query("CA1501", description="Flight identifier"),
):
    """Return price trend analysis for a specific flight.

    Response:
      - current_price: current economy price
      - trend: "rising" | "falling" | "stable"
      - suggestion: "buy_now" | "wait"
      - description: human-readable suggestion
      - predicted_change_pct: percentage change expected
      - confidence: 0-1 confidence score
    """
    _bind_caller(request)
    try:
        result = recommend_service.predict_price(flight_id)
        return {"code": 200, "data": result}
    except RecommendationUnavailable as e:
        return {"code": 503, "message": f"价格趋势服务暂时不可用: {str(e)}", "data": None}
    except Exception as e:
        return {"code": 500, "message": f"Price trend failed: {str(e)}", "data": None}
    finally:
        clear_user_context()


@router.get("/destination")
def destination(
    request: Request,
    season: str = Query("", description="Season: spring|summer|autumn|winter (auto-detect if empty)"),
    budget: float = Query(1500, description="Maximum budget per ticket in CNY"),
):
    """Return seasonal destination recommendations.

    Response:
      - city, airport_code, reason, avg_price
      - source/warning when no real flight price backs the entry
    """
    _bind_caller(request)
    try:
        result = recommend_service.recommend_destinations(season=season, budget=budget)
        return {"code": 200, "data": result}
    except Exception as e:
        return {"code": 500, "message": f"Destination recommendation failed: {str(e)}", "data": []}
    finally:
        clear_user_context()
