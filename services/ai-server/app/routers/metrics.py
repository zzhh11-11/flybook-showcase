"""Prometheus metrics endpoint for AI service."""
import logging

from fastapi import APIRouter, Response
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest

from app.config import settings
# Eagerly import agent metrics module so its Counters/Histograms are
# registered with the global prometheus_client registry and exported via
# /metrics even before any agent is invoked.
from app.agents import metrics as _agent_metrics  # noqa: F401

logger = logging.getLogger(__name__)

router = APIRouter(tags=["metrics"])


@router.get("/metrics")
def metrics():
    """Prometheus metrics endpoint.

    Returns metrics in Prometheus exposition format.
    Disabled when settings.metrics_enabled is False (returns 404).
    """
    if not settings.metrics_enabled:
        from fastapi import HTTPException
        raise HTTPException(status_code=404, detail="Metrics endpoint disabled")
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
