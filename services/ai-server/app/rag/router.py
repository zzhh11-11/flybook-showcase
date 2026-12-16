"""
RAG Router — API endpoints for RAG service.
"""

from __future__ import annotations

import logging
from typing import Any, Optional

from fastapi import APIRouter, HTTPException, BackgroundTasks, Request
from pydantic import BaseModel, Field

from app.rag.service import get_rag_service
from app.rag.baggage import flight_allowance, policy_note
from app.rag.monitoring import get_rag_monitor
from app.rag.cache import get_query_cache

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/rag", tags=["RAG"])


def _require_admin(request: Request) -> None:
    """Verify API key for admin/management endpoints (Task 12.2).

    RAG chat/query endpoints remain public for customer service, but
    management endpoints (init/reset/knowledge/cache/metrics) require auth.
    Uses lazy import to avoid circular dependency with app.main.
    """
    from app.main import _verify_api_key
    if not _verify_api_key(request):
        raise HTTPException(status_code=401, detail="Missing or invalid X-API-Key header")


# Request/Response Models
class RAGQueryRequest(BaseModel):
    """RAG query request."""

    question: str = Field(..., min_length=1, max_length=500, description="用户问题")
    category: Optional[str] = Field(None, description="指定知识分类")
    top_k: Optional[int] = Field(5, ge=1, le=20, description="返回结果数量")
    include_sources: bool = Field(True, description="是否包含来源信息")


class RAGQueryResponse(BaseModel):
    """RAG query response."""

    answer: str
    used_knowledge: bool
    sources: Optional[str] = None
    chunk_count: int = 0


class RAGStatsResponse(BaseModel):
    """RAG statistics response."""

    initialized: bool
    document_count: int
    collection_name: str
    persist_directory: str
    embedding_model: str


class RAGInitResponse(BaseModel):
    """RAG initialization response."""

    status: str
    document_count: int
    message: Optional[str] = None


class AddKnowledgeRequest(BaseModel):
    """Add knowledge request."""

    content: str = Field(..., min_length=1, description="知识内容")
    metadata: Optional[dict[str, Any]] = Field(default_factory=dict, description="元数据")
    source: Optional[str] = Field(None, description="来源")


# Endpoints


@router.post("/query", response_model=RAGQueryResponse)
async def rag_query(req: RAGQueryRequest) -> RAGQueryResponse:
    """Query the RAG system with a question."""
    try:
        specific = await flight_allowance(req.question)
        if specific:
            return RAGQueryResponse(answer=specific, used_knowledge=False)
        rag_service = get_rag_service()
        result = rag_service.query(req.question)
        note = policy_note(req.question)

        return RAGQueryResponse(
            answer=result.get("answer", "") + ("\n\n" + note if note else ""),
            used_knowledge=result.get("used_knowledge", False),
            sources=result.get("sources") if req.include_sources else None,
            chunk_count=result.get("chunk_count", 0),
        )

    except Exception as e:
        logger.error(f"RAG query failed: {e}")
        raise HTTPException(status_code=500, detail=f"RAG query failed: {str(e)}")


@router.post("/query/category", response_model=RAGQueryResponse)
async def rag_query_category(req: RAGQueryRequest) -> RAGQueryResponse:
    """Query the RAG system within a specific category."""
    if not req.category:
        raise HTTPException(status_code=400, detail="Category is required")

    try:
        specific = await flight_allowance(req.question)
        if specific:
            return RAGQueryResponse(answer=specific, used_knowledge=False)
        rag_service = get_rag_service()
        result = rag_service.query_by_category(req.question, req.category)
        note = policy_note(req.question)

        return RAGQueryResponse(
            answer=result.get("answer", "") + ("\n\n" + note if note else ""),
            used_knowledge=result.get("used_knowledge", False),
            sources=result.get("sources") if req.include_sources else None,
            chunk_count=result.get("chunk_count", 0),
        )

    except Exception as e:
        logger.error(f"RAG category query failed: {e}")
        raise HTTPException(status_code=500, detail=f"RAG query failed: {str(e)}")


@router.get("/stats", response_model=RAGStatsResponse)
async def rag_stats() -> RAGStatsResponse:
    """Get RAG service statistics."""
    try:
        rag_service = get_rag_service()
        stats = rag_service.get_stats()

        vector_stats = stats.get("vector_store", {})

        return RAGStatsResponse(
            initialized=stats.get("initialized", False),
            document_count=vector_stats.get("document_count", 0),
            collection_name=vector_stats.get("collection_name", ""),
            persist_directory=vector_stats.get("persist_directory", ""),
            embedding_model=vector_stats.get("embedding_model", ""),
        )

    except Exception as e:
        logger.error(f"RAG stats failed: {e}")
        raise HTTPException(status_code=500, detail=f"Failed to get stats: {str(e)}")


@router.post("/init", response_model=RAGInitResponse)
async def rag_init(request: Request, background_tasks: BackgroundTasks, force: bool = False) -> RAGInitResponse:
    """Initialize or reload the RAG knowledge base."""
    _require_admin(request)
    try:
        rag_service = get_rag_service()

        def _init():
            rag_service.initialize(force_reload=force)

        # Run in background to avoid timeout
        background_tasks.add_task(_init)

        return RAGInitResponse(
            status="initializing",
            document_count=0,
            message="Knowledge base initialization started in background",
        )

    except Exception as e:
        logger.error(f"RAG init failed: {e}")
        raise HTTPException(status_code=500, detail="Initialization failed")


@router.post("/reset")
async def rag_reset(request: Request) -> dict[str, str]:
    """Reset the RAG service (clear all knowledge)."""
    _require_admin(request)
    try:
        rag_service = get_rag_service()
        success = rag_service.reset()

        if success:
            return {"status": "success", "message": "RAG service reset successfully"}
        else:
            raise HTTPException(status_code=500, detail="Failed to reset RAG service")

    except HTTPException:
        raise
    except Exception as e:
        logger.error(f"RAG reset failed: {e}")
        raise HTTPException(status_code=500, detail="Reset failed")


@router.post("/knowledge")
async def add_knowledge(req: AddKnowledgeRequest, request: Request) -> dict[str, str]:
    """Add a single piece of knowledge to the RAG system."""
    _require_admin(request)
    try:
        rag_service = get_rag_service()
        success = rag_service.add_knowledge(
            content=req.content,
            metadata=req.metadata,
            source=req.source,
        )

        if success:
            return {"status": "success", "message": "Knowledge added successfully"}
        else:
            raise HTTPException(status_code=500, detail="Failed to add knowledge")

    except HTTPException:
        raise
    except Exception as e:
        logger.error(f"Add knowledge failed: {e}")
        raise HTTPException(status_code=500, detail="Failed to add knowledge")


@router.get("/health")
async def rag_health() -> dict[str, Any]:
    """Check RAG service health."""
    try:
        rag_service = get_rag_service()
        stats = rag_service.get_stats()

        return {
            "status": "healthy" if stats.get("initialized") else "not_initialized",
            "initialized": stats.get("initialized", False),
            "document_count": stats.get("vector_store", {}).get("document_count", 0),
        }

    except Exception as e:
        logger.error(f"RAG health check failed: {e}")
        return {
            "status": "unhealthy",
            "error": str(e),
        }


@router.get("/metrics")
async def rag_metrics() -> dict[str, Any]:
    """Get RAG metrics."""
    try:
        monitor = get_rag_monitor()
        return monitor.get_metrics()
    except Exception as e:
        logger.error(f"RAG metrics failed: {e}")
        raise HTTPException(status_code=500, detail=f"Failed to get metrics: {str(e)}")


@router.get("/cache/stats")
async def cache_stats() -> dict[str, Any]:
    """Get cache statistics."""
    try:
        query_cache = get_query_cache()
        return query_cache.get_stats()
    except Exception as e:
        logger.error(f"Cache stats failed: {e}")
        raise HTTPException(status_code=500, detail=f"Failed to get cache stats: {str(e)}")


@router.post("/cache/clear")
async def clear_cache(request: Request) -> dict[str, str]:
    """Clear the RAG cache."""
    _require_admin(request)
    try:
        query_cache = get_query_cache()
        query_cache.clear()
        return {"status": "success", "message": "Cache cleared"}
    except Exception as e:
        logger.error(f"Clear cache failed: {e}")
        raise HTTPException(status_code=500, detail="Failed to clear cache")


@router.post("/metrics/reset")
async def reset_metrics(request: Request) -> dict[str, str]:
    """Reset RAG metrics."""
    _require_admin(request)
    try:
        monitor = get_rag_monitor()
        monitor.reset()
        return {"status": "success", "message": "Metrics reset"}
    except Exception as e:
        logger.error(f"Reset metrics failed: {e}")
        raise HTTPException(status_code=500, detail="Failed to reset metrics")
