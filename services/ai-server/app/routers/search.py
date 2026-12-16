"""
Natural Language Search API Router.

Endpoint classification:
  INTERNAL (called by backend services or admin tooling; frontend does NOT call these directly):
    POST /api/search/natural-language  — full NL flight search
    POST /api/search/parse             — parse query without search (for pre-filling forms)
"""

from __future__ import annotations

import logging
from typing import Optional

from fastapi import APIRouter
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.services.backend_flight_client import BackendFlightSearchError, BackendUnavailableError
from app.services.nl_search_service import NLQueryParseError, nl_search_service
from app.utils.llm_client import _redact_pii

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/search", tags=["search"])


class NLSearchRequest(BaseModel):
    """Natural language search request body."""
    query: str = Field(..., description="Free-form natural language search text", min_length=1)
    userId: Optional[str] = Field(None, description="Optional authenticated user ID")
    language: Optional[str] = Field(
        None,
        description="Preferred output language for the summary (e.g. 'en' or 'zh-CN'); defaults to Chinese",
    )


class NLSearchResponse(BaseModel):
    """Natural language search response."""
    parsed: dict = Field(..., description="Structured parameters extracted from the query")
    results: list = Field(default_factory=list, description="Matching flight results")
    summary: str = Field(..., description="Human-readable natural language summary")
    source: str = Field(default="nl-search", description="Data source indicator")


class NLParseRequest(BaseModel):
    """Request to only parse a query without executing a search."""
    query: str = Field(..., description="Free-form natural language search text", min_length=1)


class NLParseResponse(BaseModel):
    """Response for parse-only endpoint."""
    parsed: dict = Field(..., description="Structured parameters extracted from the query")


@router.post("/natural-language", response_model=NLSearchResponse)
async def natural_language_search(req: NLSearchRequest):
    """Execute a full natural language flight search.

    Accepts free-form text like:
    - "周五下午北京飞上海，1500以内"
    - "下周三从成都出发去三亚度假"
    - "明天去广州，2个人，直飞"
    - "找个暖和的地方，预算2000"

    Returns structured parameters, flight results, and a readable summary.
    """
    try:
        logger.info("NL search query: %s (userId=%s)", _redact_pii(req.query), req.userId)

        result = nl_search_service.search_and_summarize(req.query, language=req.language)

        return NLSearchResponse(
            parsed=result["parsed"],
            results=result["results"],
            summary=result["summary"],
            source=result.get("source", "nl-search"),
        )
    except NLQueryParseError as e:
        logger.info("NL query parse failed for query='%s': %s", _redact_pii(req.query), e)
        return JSONResponse(
            status_code=422,
            content={"detail": e.message},
        )
    except BackendUnavailableError as e:
        logger.warning("Backend unavailable for query='%s': %s", _redact_pii(req.query), e)
        return JSONResponse(
            status_code=503,
            content={"detail": "航班数据服务暂不可用，请稍后重试"},
        )
    except BackendFlightSearchError as e:
        logger.error("Backend flight search error for query='%s': %s", _redact_pii(req.query), e)
        return JSONResponse(
            status_code=502,
            content={"detail": str(e)},
        )
    except Exception as e:
        logger.error("NL search error for query='%s': %s", _redact_pii(req.query), e, exc_info=True)
        return JSONResponse(
            status_code=500,
            content={
                "error": "nl_search_failed",
                "detail": "Natural language search encountered an error. Please try again with a different query.",
                "code": 500,
            },
        )


@router.post("/parse", response_model=NLParseResponse)
async def parse_only(req: NLParseRequest):
    """Parse a natural language query into structured parameters without executing a search.

    Useful for pre-filling the advanced search form with parsed values.
    """
    try:
        parsed = nl_search_service.parse_query(req.query)
        return NLParseResponse(parsed=parsed)
    except NLQueryParseError as e:
        logger.info("NL query parse failed for query='%s': %s", _redact_pii(req.query), e)
        return JSONResponse(
            status_code=422,
            content={"detail": e.message},
        )
    except Exception as e:
        logger.error("NL parse error for query='%s': %s", _redact_pii(req.query), e, exc_info=True)
        return JSONResponse(
            status_code=500,
            content={
                "error": "parse_failed",
                "detail": "Query parsing failed. Please try a simpler query.",
                "code": 500,
            },
        )
