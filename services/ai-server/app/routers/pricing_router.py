"""
Pricing API Router.

Endpoints:
    POST /api/pricing/single     — Price a single route
    POST /api/pricing/batch      — Price multiple routes in one call
    GET  /api/pricing/health     — Check pricing engine status
"""

from __future__ import annotations

from datetime import date, time
from typing import Optional

from fastapi import APIRouter, HTTPException, Query
from pydantic import BaseModel, Field

from app.services.pricing import get_pricing_engine, PricingEngine
from app.utils.timeutil import today_cst

router = APIRouter(prefix="/api/pricing", tags=["pricing"])

# ── Pydantic models ─────────────────────────────────────────────────────────

class SinglePriceRequest(BaseModel):
    dep: str = Field(..., description="Departure airport code (e.g. PEK)")
    arr: str = Field(..., description="Arrival airport code (e.g. SHA)")
    date: str = Field(default="", description="Flight date YYYY-MM-DD")
    time: str = Field(default="12:00", description="Departure time HH:MM")
    cabin: str = Field(default="economy", description="Cabin class")

class SinglePriceResponse(BaseModel):
    route: str
    date: str
    distance_km: float
    price_economy: int
    price_business: int
    price_first: int
    breakdown: dict = Field(default_factory=dict)

class BatchPriceRequest(BaseModel):
    routes: list[dict] = Field(..., description="List of {dep, arr, date, time}")

class BatchPriceResponse(BaseModel):
    results: list[dict]

# ── Endpoints ───────────────────────────────────────────────────────────────

@router.post("/single", response_model=SinglePriceResponse)
def price_single(req: SinglePriceRequest):
    """Calculate price for a single route with full breakdown."""
    engine = get_pricing_engine()
    d = date.fromisoformat(req.date) if req.date else None
    t = time.fromisoformat(req.time)

    economy = engine.calculate_price(req.dep, req.arr, t, d, "economy")
    business = engine.calculate_price(req.dep, req.arr, t, d, "business")
    first = engine.calculate_price(req.dep, req.arr, t, d, "first")
    distance = engine._get_distance(req.dep, req.arr)

    return SinglePriceResponse(
        route=f"{req.dep.upper()}-{req.arr.upper()}",
        date=req.date or str(today_cst()),
        distance_km=round(distance, 1),
        price_economy=economy,
        price_business=business,
        price_first=first,
        breakdown={
            "rate_per_km": 0.45,
            "fixed_cost": 180,
            "season_factor": round(engine._season_factor(d or today_cst()), 2),
            "time_factor": round(engine._time_factor(t), 2),
            "day_factor": round(engine._day_factor(d or today_cst()), 2),
        },
    )


@router.post("/batch", response_model=BatchPriceResponse)
def price_batch(req: BatchPriceRequest):
    """Calculate prices for multiple routes in one call."""
    engine = get_pricing_engine()
    route_pairs = []
    for r in req.routes:
        route_pairs.append((
            r.get("dep", ""),
            r.get("arr", ""),
            r.get("date", ""),
            r.get("time", "12:00"),
        ))
    results = engine.batch_prices(route_pairs)
    return BatchPriceResponse(results=results)


@router.get("/health")
def pricing_health():
    """Check pricing engine status."""
    engine = get_pricing_engine()
    return {
        "status": "ok",
        "airports_loaded": len(engine._airports),
        "demand_service": engine._get_forecast_service() is not None,
    }
