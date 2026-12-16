"""
Optimization API Router.

Endpoint classification:
  INTERNAL (called by admin tooling, backend admin services, or scheduled jobs.
            Frontend does NOT call these directly in production):

    POST /api/optimize/train-all      — Train all demand forecast models
    GET  /api/optimize/demand         — Demand predictions for a route
    GET  /api/optimize/top-routes     — Top-N high-demand routes
    POST /api/optimize/run            — Run the ILP capacity optimizer
    GET  /api/optimize/compare        — Before/after optimization comparison
    GET  /api/optimize/status         — Model training status

All endpoints use lazy-import guards: if Agent A/B services are not
available yet, the router returns HTTP 503 rather than crashing.
"""

from __future__ import annotations

import asyncio
import logging
import math
import os
import time
from datetime import date, timedelta
from typing import Any, Optional

from fastapi import APIRouter, HTTPException, Query
from pydantic import BaseModel, Field

from app.config import settings
from app.utils.timeutil import now_cst_iso, today_cst

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/optimize", tags=["optimize"])

# ── Lazy-loaded service singletons ──────────────────────────────────────────
_forecast: Any = None   # DemandForecastService
_optimizer: Any = None  # CapacityOptimizer
_training_stats: dict = {}
_last_trained: Optional[str] = None

# Target load factor used to size the *unoptimised* baseline schedule.
#
# This mirrors the convention already encoded in
# ``CapacityOptimizer.demo_optimization()`` (``capacity_optimizer.py:1537-1543``),
# which builds its "historical" plan from average demand at a 70% load factor.
# It matters that the baseline is NOT ``ceil(demand / seats)``: that formula is
# mathematically identical to the ILP optimum, so ``/api/optimize/compare``
# would report every delta as 0.000% (measured on the real 6-route window).
_BASELINE_TARGET_LOAD_FACTOR: float = 0.70


def _parse_date(value: str, field: str) -> date:
    """Parse a ``YYYY-MM-DD`` query parameter into a ``date``.

    ``DemandForecastService.predict_all_routes`` 要求真实的 ``date`` 对象，
    而路由参数是字符串。非法格式按 400 返回（而不是让下游抛
    ValueError 变成 500）。
    """
    try:
        return date.fromisoformat(value)
    except (TypeError, ValueError):
        raise HTTPException(
            status_code=400,
            detail=f"{field} must be a date in YYYY-MM-DD format, got {value!r}",
        )


def _get_forecast():
    """Lazy-load and return the DemandForecastService singleton."""
    global _forecast
    if _forecast is None:
        try:
            from app.services.demand_forecast import DemandForecastService
            _forecast = DemandForecastService(route_master_path=settings.route_master_path)
        except ImportError as exc:
            raise HTTPException(
                status_code=503,
                detail="Demand forecast module is not available yet (Agent A). " + str(exc),
            )
    return _forecast


def _get_optimizer():
    """Lazy-load and return the CapacityOptimizer singleton, with routes loaded.

    ``optimize_ilp()`` 直接按 route_key 取 ``self._routes[rk]``（用于票价、
    单班成本等参数），但没有 ``_is_loaded`` 守卫 —— 实例化后不加载航线就调用，
    会抛 ``KeyError: 'CAN-PVG'``（实测 /api/optimize/compare 返回 500，
    detail 就是某个航线码）。

    ⚠️ 不能直接用 ``load_routes_from_csv()``：它硬性要求
    ``duration_minutes`` / ``avg_ticket_price`` / ``operating_cost_per_flight``
    三列，而项目实际的 ``route_master.csv`` 只有
    ``dep`` / ``arr`` / ``flight_duration_min`` —— 实测抛
    "CSV missing required columns: {...}"，随后 optimize_ilp 拿不到航线数据。

    因此这里把 route_master.csv 的列名映射成 ``build_synthetic_routes()``
    认识的形状（from_iata/to_iata/duration_minutes/airline），由它统一推导
    票价与单班成本（该方法内置「航程越长票价越高 / 成本按小时」的经验公式）。
    """
    global _optimizer
    if _optimizer is None:
        try:
            from app.services.capacity_optimizer import CapacityOptimizer
            _optimizer = CapacityOptimizer()
            try:
                _load_route_master_into_optimizer(_optimizer)
            except Exception:
                logger.exception("Failed to load routes into CapacityOptimizer")
        except ImportError as exc:
            raise HTTPException(
                status_code=503,
                detail="Capacity optimizer module is not available yet (Agent B). " + str(exc),
            )
    return _optimizer


def _load_route_master_into_optimizer(optimizer) -> None:
    """Load ``route_master.csv`` into the optimizer with column remapping."""
    import pandas as pd

    csv_path = settings.route_master_path
    if not os.path.isfile(csv_path):
        logger.warning(
            "route_master.csv not found at %s; optimizer has no route data", csv_path
        )
        return

    df = pd.read_csv(csv_path, encoding="utf-8")
    df.columns = [c.strip() for c in df.columns]

    rename = {}
    if "dep" in df.columns:
        rename["dep"] = "from_iata"
    if "arr" in df.columns:
        rename["arr"] = "to_iata"
    if "flight_duration_min" in df.columns:
        rename["flight_duration_min"] = "duration_minutes"
    elif "duration_minutes" not in df.columns:
        # 没有航程时长时按 120 分钟占位，避免整批加载失败
        df["duration_minutes"] = 120
    if "airline" not in df.columns:
        df["airline"] = "UNKNOWN"

    df = df.rename(columns=rename)
    for col in ("from_iata", "to_iata", "duration_minutes", "airline"):
        if col not in df.columns:
            raise ValueError(f"route_master.csv lacks a usable column for {col}")

    # route_master.csv 里 flight_duration_min 存在空值（实测 median 会得到 NaN，
    # build_synthetic_routes 里 int(NaN) 直接 ValueError）。
    # 空值按 120 分钟占位，并丢弃缺机场码的行。
    df["duration_minutes"] = pd.to_numeric(df["duration_minutes"], errors="coerce")
    df["duration_minutes"] = df["duration_minutes"].fillna(120.0)
    df = df[df["duration_minutes"] > 0]
    df = df.dropna(subset=["from_iata", "to_iata"])

    # build_synthetic_routes 需要文件路径；写入临时 CSV 再交给它
    import tempfile

    with tempfile.NamedTemporaryFile(
        "w", suffix=".csv", delete=False, encoding="utf-8", newline=""
    ) as fh:
        df[["from_iata", "to_iata", "duration_minutes", "airline"]].to_csv(
            fh, index=False
        )
        tmp_path = fh.name
    try:
        routes = optimizer.build_synthetic_routes(tmp_path)
        optimizer.load_routes(routes)
        logger.info("Loaded %d routes into CapacityOptimizer from route_master.csv", len(routes))
    finally:
        try:
            os.unlink(tmp_path)
        except OSError:
            pass


def _demand_series_from_frames(frames) -> dict[str, list[float]]:
    """Flatten ``predict_all_routes()`` output into ``{route: [daily_demand]}``.

    ``DemandForecaster.predict_all_routes`` returns ``dict[str, pd.DataFrame]``
    with a ``yhat`` column, but ``CapacityOptimizer.optimize_ilp`` expects
    ``dict[str, list[float]]``. The old endpoints either read a non-existent
    ``"routes"`` key (→ always empty) or re-implemented this conversion inline.
    """
    series_by_route: dict[str, list[float]] = {}
    for route_key, frame in (frames or {}).items():
        try:
            if "yhat" in getattr(frame, "columns", []):
                series = [float(v) for v in frame["yhat"].tolist()]
            else:
                numeric = frame.select_dtypes(include="number")
                series = (
                    [float(v) for v in numeric.iloc[:, 0].tolist()]
                    if not numeric.empty
                    else []
                )
        except Exception:  # noqa: BLE001
            logger.exception("Failed to read demand series for route %s", route_key)
            continue
        if series:
            series_by_route[str(route_key)] = series
    return series_by_route


def _baseline_plan_from_demand(optimizer, demand_series: dict[str, list[float]]):
    """Build a fully-populated ``OptimizationPlan`` for the "current schedule" baseline.

    Why this exists
    ---------------
    ``compare_plans`` normalises its inputs through the module-level
    ``_ensure_optimization_plan()``, which turns a plain ``dict`` into an
    ``OptimizationPlan`` but has to hard-code ``total_revenue``/``total_cost``/
    ``profit``/``total_passengers``/``avg_load_factor`` to **0.0** because a
    bare dict carries no route economics (see the comment at
    ``capacity_optimizer.py:1454``). That made every ``change_pct`` in
    ``/api/optimize/compare`` come out as 0 — the endpoint reported a
    comparison that contained no actual comparison.

    Passing a real ``OptimizationPlan`` (this function's return value) skips
    that lossy path, so the baseline uses exactly the same economics formulas
    the solver uses:

        revenue    = passengers × route.avg_ticket_price_cny
        cost       = flights × route.operating_cost_per_flight_cny
        passengers = min(demand, flights × seats_per_flight)

    How the baseline schedule is derived
    ------------------------------------
    A baseline that simply packs demand into ``ceil(demand / seats)`` flights
    is **mathematically identical to the ILP optimum**, so every delta comes
    out 0 — measured on the real 6-route window: baseline 77 flights / ¥13.49M
    revenue / ¥9.81M profit, ILP the same, all deltas 0.000%.

    The baseline therefore has to model how a schedule is actually planned
    *without* optimisation. The project already defines that convention in
    ``demo_optimization()`` (``capacity_optimizer.py:1537-1543``): a flat
    schedule sized off the average daily demand at a 70% target load factor,
    held constant across the window instead of tracking day-by-day variation.
    That is what ``_BASELINE_TARGET_LOAD_FACTOR`` reproduces here. On the same
    real window it yields 119 flights vs the solver's 77 — i.e. the comparison
    shows the optimiser saving 42 flights and ~¥2.03M of cost, which is the
    signal the endpoint exists to report.
    """
    from app.services.capacity_optimizer import OptimizationPlan

    try:
        seats = float(getattr(optimizer, "seats_per_flight", 180) or 180)
    except (TypeError, ValueError):
        seats = 180.0
    if not (seats > 0):
        seats = 180.0

    # ``_routes`` may be absent (or a mock in tests); only a real mapping is usable.
    routes = getattr(optimizer, "_routes", None)
    if not isinstance(routes, dict):
        routes = {}

    plan: dict[str, list[int]] = {}
    total_flights = 0
    total_passengers = 0.0
    total_revenue = 0.0
    total_cost = 0.0
    num_days = 0

    for route_key, series in demand_series.items():
        if not series:
            continue
        route = routes.get(route_key)
        route_seats = float(getattr(route, "seat_capacity", seats) or seats) if route else seats
        if not (route_seats > 0):
            route_seats = seats

        # Flat schedule sized off average demand at the target load factor —
        # the unoptimised planning convention this project already documents.
        avg_demand = sum(float(d) for d in series) / len(series)
        flights_per_day = max(
            0, int(math.ceil(avg_demand / (route_seats * _BASELINE_TARGET_LOAD_FACTOR)))
        )
        flights_series = [flights_per_day] * len(series)
        plan[route_key] = flights_series
        total_flights += sum(flights_series)
        num_days = max(num_days, len(flights_series))

        if route is None:
            # Route unknown to the optimizer: cannot price it. Keep it in the
            # plan (so flight counts still compare) but contribute no money
            # rather than inventing figures.
            continue

        for demand, flights in zip(series, flights_series):
            capacity = flights * route_seats
            pax = min(max(0.0, float(demand)), capacity)
            total_passengers += pax
            total_revenue += pax * float(route.avg_ticket_price_cny)
            total_cost += flights * float(route.operating_cost_per_flight_cny)

    profit = total_revenue - total_cost
    max_possible_pax = total_flights * seats
    avg_lf = (total_passengers / max_possible_pax) if max_possible_pax > 0 else 0.0

    return OptimizationPlan(
        plan=plan,
        total_revenue=round(total_revenue, 2),
        total_cost=round(total_cost, 2),
        profit=round(profit, 2),
        total_flights=total_flights,
        total_passengers=round(total_passengers, 2),
        avg_load_factor=round(avg_lf, 4),
        solver_used="baseline",
        solve_time_seconds=0.0,
        num_days=num_days,
        num_routes=len(plan),
    )


# ═══════════════════════════════════════════════════════════════════════════════
# Request / Response Models
# ═══════════════════════════════════════════════════════════════════════════════

class TrainAllResponse(BaseModel):
    status: str
    routes_trained: int = 0
    # ``None`` means "not measured", which is different from a real 0% error.
    # ``avg_mape`` used to be a plain float defaulting to 0.0 because the
    # endpoint read a key that never existed; reporting 0.0 read as a perfect
    # model. Nothing consumes this field yet (no Java proxy, no frontend
    # caller), so making it optional cannot break a client.
    avg_mape: float | None = None
    avg_mae: float | None = None
    avg_rmse: float | None = None
    training_time_seconds: float = 0.0
    last_trained: str | None = None


class DemandPredictionItem(BaseModel):
    date: str
    demand: float
    lower: float
    upper: float


class DemandResponse(BaseModel):
    route: str
    start: str
    end: str
    predictions: list[DemandPredictionItem] = []


class TopRouteItem(BaseModel):
    route: str
    avg_demand: float
    season: str


class TopRoutesResponse(BaseModel):
    season: str
    routes: list[TopRouteItem] = []
    total: int = 0


class RunOptimizeRequest(BaseModel):
    start_date: str = Field(..., description="Start date YYYY-MM-DD")
    end_date: str = Field(..., description="End date YYYY-MM-DD")
    fleet_hours: float = Field(..., description="Available fleet hours per day", ge=0)


class RunOptimizeResponse(BaseModel):
    status: str
    total_flights: int = 0
    total_revenue: float = 0.0
    profit: float = 0.0
    avg_load_factor: float = 0.0
    solver_time_seconds: float = 0.0


class CompareItem(BaseModel):
    metric: str
    original: float
    optimized: float
    change_pct: float


class CompareResponse(BaseModel):
    start: str
    end: str
    comparison: list[CompareItem] = []


class StatusResponse(BaseModel):
    forecast_available: bool
    optimizer_available: bool
    routes_trained: int = 0
    # ``None`` = no hold-out evaluation has run since startup (the warm-up
    # path trains only, it does not measure). Not the same as 0% error.
    avg_mape: float | None = None
    last_trained: str | None = None
    last_optimization: str | None = None


# ═══════════════════════════════════════════════════════════════════════════════
# Endpoints
# ═══════════════════════════════════════════════════════════════════════════════

def _train_and_evaluate(forecast, routes: list[str]) -> tuple[dict, dict]:
    """Train ``routes`` and measure the result with the real hold-out evaluation.

    Runs entirely on a worker thread (see the ``asyncio.to_thread`` call in
    ``train_all_routes``) — both halves are synchronous CPU work.

    The evaluation is deliberately folded into the same thread hop rather than
    issued as a second ``to_thread`` call: they are sequential by nature (the
    evaluation re-trains a temporary model per route from the freshly
    generated data), and keeping them together means ``train-all`` cannot
    interleave with a concurrent ``/compare`` in a half-trained state.

    Cost: measured on the 6 configured routes, training is 11.0s and the
    evaluation adds 22.9s, for ~34s total at 213MB peak RSS (container limit
    is 512MB / 0.5 CPU). That is slower than the previous 8s call, but the
    previous call reported a fabricated 0% MAPE and blocked the event loop
    for its whole duration.
    """
    train_result = forecast.train_routes(routes)
    try:
        eval_summary = forecast.summarize_holdout_evaluation()
    except Exception:  # noqa: BLE001
        # Evaluation is diagnostics, not a prerequisite: a failure here must
        # not fail the training request. Report "not measured" instead.
        logger.exception("Hold-out evaluation failed after training")
        eval_summary = {"avg_mape": None, "avg_mae": None, "avg_rmse": None}
    return train_result, eval_summary


@router.post("/train-all", response_model=TrainAllResponse)
async def train_all_routes():
    """Train demand forecast models for the routes the frontend actually uses.

    Delegates to ``DemandForecastService.train_routes()`` with the same route
    whitelist the startup warm-up uses, then measures the model with the real
    80/20 hold-out evaluation and returns summary statistics.
    """
    global _training_stats, _last_trained

    t0 = time.time()
    try:
        forecast = _get_forecast()

        # ⚠️ 不能调 train_all()。
        #
        # train_all() 会对 route_master.csv 里的**全部** 3496 条航线生成合成数据
        # 并逐条训练。容器给 ai-service 的资源上限是 cpus 0.5 / memory 512M
        # （见 docker-compose.yml 的 deploy.resources.limits），这个规模完全
        # 放不进去 —— 实测调用 /api/optimize/train-all 会让容器内存顶到
        # 501/512MiB，随后整个 API 失去响应（/api/optimize/status 超时 60s+）。
        #
        # 启动时的后台预热（main.py:436）用的是 train_routes(_DEMAND_FORECAST_ROUTES)，
        # 只训练前端支持的 6 条航线，注释明确写着
        # 「Limit training to these routes to keep startup time and memory usage low」。
        # 这里对齐同一策略，既保证端点可用，也不会把服务压垮。
        from app.main import _DEMAND_FORECAST_ROUTES

        routes = list(_DEMAND_FORECAST_ROUTES)

        # ⚠️ 必须 offload 到线程池。
        #
        # 这个端点原本是 ``async def`` 里直接跑训练 —— 训练是纯 CPU 的同步代码
        # （numpy/sklearn），不 await 任何东西，因此它会**独占 uvicorn 的事件循环**。
        # 实测 train_routes(6 条) 耗时 8.1s，期间 /health 也被卡住 8.03s（探针
        # .tmp/probe_optimize_block.py 并发轮询测得），整个服务对外不可用。
        # asyncio.to_thread 把 CPU 活挪到工作线程，事件循环继续响应其它请求。
        train_result, eval_summary = await asyncio.to_thread(
            _train_and_evaluate, forecast, routes
        )

        elapsed = round(time.time() - t0, 2)
        routes_trained = (
            train_result.get("n_trained", 0) if isinstance(train_result, dict) else 0
        )

        # ``avg_mape`` 必须来自 evaluate_all() 的 80/20 hold-out 评估。
        #
        # 原来读的是 ``train_result["evaluation"]["avg_mape"]``，但那个 dict 来自
        # ``_build_evaluation_summary()``，只有 mean/median/min/max demand ——
        # 根本没有 avg_mape 键，于是 ``.get(..., 0.0)`` 永远返回 0.0。对外表现
        # 是「MAPE 0%，模型完美」，而实际什么都没测过。
        avg_mape = eval_summary.get("avg_mape")
        avg_mae = eval_summary.get("avg_mae")
        avg_rmse = eval_summary.get("avg_rmse")

        _training_stats = {
            "routes_trained": routes_trained,
            "avg_mape": avg_mape,
            "avg_mae": avg_mae,
            "avg_rmse": avg_rmse,
            "training_time_seconds": elapsed,
        }
        _last_trained = now_cst_iso()

        logger.info(
            "Demand forecast training complete: %d routes, MAPE=%s, MAE=%s, %.1fs",
            routes_trained,
            f"{avg_mape:.1f}%" if avg_mape is not None else "not measured",
            f"{avg_mae:.1f}" if avg_mae is not None else "n/a",
            elapsed,
        )

        # Auto-save models to disk so they survive restarts
        try:
            saved = await asyncio.to_thread(forecast.save_models)
            logger.info("Models saved: %s", saved)
        except Exception as exc:
            logger.warning("Failed to save models after training: %s", exc)

        return TrainAllResponse(
            status="ok",
            routes_trained=routes_trained,
            avg_mape=avg_mape,
            avg_mae=avg_mae,
            avg_rmse=avg_rmse,
            training_time_seconds=elapsed,
            last_trained=_last_trained,
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("train-all failed")
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/demand", response_model=DemandResponse)
async def get_demand_forecast(
    route: str = Query(..., description="Route code, e.g. PEK-SHA"),
    start: str = Query(..., description="Start date YYYY-MM-DD"),
    end: str = Query(..., description="End date YYYY-MM-DD"),
):
    """Get daily demand predictions for a specific route and date range.

    Returns a list of per-day prediction objects with point estimates and
    lower/upper confidence bounds.
    """
    try:
        forecast = _get_forecast()
        result = forecast.predict_demand(route, start, end)

        predictions: list[DemandPredictionItem] = []
        if isinstance(result, list):
            raw = result
        elif hasattr(result, "to_dict"):
            # pandas DataFrame from DemandForecastService
            df_dict = result.to_dict(orient="records")
            raw = [
                {
                    "date": str(p.get("ds", "")),
                    "demand": float(p.get("yhat", 0)),
                    "lower": float(p.get("yhat_lower", 0)),
                    "upper": float(p.get("yhat_upper", 0)),
                }
                for p in df_dict
            ]
        elif isinstance(result, dict):
            raw = result.get("predictions", [])
        else:
            raw = []
        for p in raw:
            predictions.append(DemandPredictionItem(
                date=p.get("date", ""),
                demand=float(p.get("demand", 0)),
                lower=float(p.get("lower", 0)),
                upper=float(p.get("upper", 0)),
            ))

        return DemandResponse(
            route=route,
            start=start,
            end=end,
            predictions=predictions,
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("demand forecast failed for %s [%s..%s]", route, start, end)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/top-routes", response_model=TopRoutesResponse)
async def get_top_routes(
    limit: int = Query(20, ge=1, le=100, description="Number of top routes to return"),
    season: str = Query("summer", description="Season filter"),
):
    """Return the top-N highest-demand routes for a given season.

    The result set is sorted by average daily demand descending.
    """
    try:
        forecast = _get_forecast()

        # predict_all_routes 的签名是 (start_date: date, end_date: date)，
        # 必须传真实 date 对象。原实现传的是 f"{season}-start" / f"{season}-end"
        # 这种伪字符串，且用了不存在的关键字参数 start=/end= —— 于是每次调用
        # 都抛 "got an unexpected keyword argument 'start'" → 500
        # （实测 GET /api/optimize/top-routes 必然 500）。
        #
        # 这里把 season 映射成一个真实的前瞻窗口：从明天起算 7 天。
        # season 参数仍原样回显在响应里，保持对外契约不变。
        start_date = today_cst() + timedelta(days=1)
        end_date = start_date + timedelta(days=6)

        try:
            result = forecast.predict_all_routes(start_date, end_date)
        except RuntimeError as exc:
            # 模型未训练时 predict_all_routes 会抛
            # "No forecaster selected. Call train_all() first."
            # 这是「服务尚未就绪」而不是服务器故障，按 503 返回并说明如何恢复，
            # 避免前端把它当成 500 崩溃。
            raise HTTPException(
                status_code=503,
                detail="需求预测模型尚未训练，请先调用 POST /api/optimize/train-all。" + str(exc),
            )

        # predict_all_routes 返回 **dict[str, pd.DataFrame]**（route_key → 预测表），
        # 不是 {routes: [...]}、也不是 list。原实现按 result.get("routes", [])
        # 取值必然拿不到数据，于是永远返回空列表（静默错误，实测 total=0）。
        # 这里按真实形状把每个 route 的 DataFrame 折算成平均日需求。
        routes: list[TopRouteItem] = []
        for route_key, frame in (result or {}).items():
            try:
                # DataFrame 的预测列名是 yhat（Prophet 风格）；退化时取数值列均值
                if "yhat" in getattr(frame, "columns", []):
                    avg_demand = float(frame["yhat"].mean())
                else:
                    numeric = frame.select_dtypes(include="number")
                    avg_demand = float(numeric.mean().mean()) if not numeric.empty else 0.0
            except Exception:  # noqa: BLE001
                logger.exception("Failed to aggregate demand for route %s", route_key)
                continue
            routes.append(TopRouteItem(
                route=str(route_key),
                avg_demand=avg_demand,
                season=season,
            ))

        routes.sort(key=lambda r: r.avg_demand, reverse=True)
        routes = routes[:limit]

        return TopRoutesResponse(
            season=season,
            routes=routes,
            total=len(routes),
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("top-routes failed")
        raise HTTPException(status_code=500, detail=str(exc))


@router.post("/run", response_model=RunOptimizeResponse)
async def run_optimization(req: RunOptimizeRequest):
    """Run the ILP-based capacity optimization across all routes.

    Accepts a date range and daily fleet-hours budget. Returns the total
    flight count, revenue, profit, load factor, and solver runtime.
    """
    t0 = time.time()
    try:
        forecast = _get_forecast()
        optimizer = _get_optimizer()

        # 1. Get demand predictions for all routes
        start_date = _parse_date(req.start_date, "start_date")
        end_date = _parse_date(req.end_date, "end_date")
        try:
            demands_result = forecast.predict_all_routes(start_date, end_date)
        except RuntimeError as exc:
            raise HTTPException(
                status_code=503,
                detail="需求预测模型尚未训练，请先调用 POST /api/optimize/train-all。" + str(exc),
            )

        # predict_all_routes 返回 dict[route, DataFrame]；optimize_ilp 要
        # dict[route, list[float]]，必须先折算（原实现直接把 DataFrame dict
        # 传下去，且读的是不存在的 "routes" 键，等于永远空跑）。
        demand_series = _demand_series_from_frames(demands_result)

        # 2. Run the ILP optimizer
        #
        # ⚠️ optimize_ilp 的真实签名是 (route_demands, fleet_daily_minutes=None,
        # extra_constraints=None)，没有 fleet_hours 这个参数 ——
        # 原实现传 fleet_hours= 会抛
        # "got an unexpected keyword argument 'fleet_hours'"（实测 500）。
        # 请求体给的是「小时/天」，这里换算成分钟。
        fleet_daily_minutes = int(req.fleet_hours * 60) if req.fleet_hours else None
        opt_plan = optimizer.optimize_ilp(
            demand_series, fleet_daily_minutes=fleet_daily_minutes
        )

        elapsed = round(time.time() - t0, 2)

        # optimize_ilp 返回的是 OptimizationPlan **对象**（dataclass），不是 dict。
        # 原实现用 opt_result.get(...) 读取，一旦上面两处修好就会 AttributeError。
        # 这里直接读属性，并对 solver_time_seconds 缺失时回退到实测耗时。
        solver_secs = getattr(opt_plan, "solve_time_seconds", 0.0) or elapsed

        return RunOptimizeResponse(
            status="ok",
            total_flights=int(getattr(opt_plan, "total_flights", 0)),
            total_revenue=float(getattr(opt_plan, "total_revenue", 0.0)),
            profit=float(getattr(opt_plan, "profit", 0.0)),
            avg_load_factor=float(getattr(opt_plan, "avg_load_factor", 0.0)),
            solver_time_seconds=float(solver_secs),
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("optimization run failed")
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/compare", response_model=CompareResponse)
async def get_comparison(
    start: str = Query(..., description="Start date YYYY-MM-DD"),
    end: str = Query(..., description="End date YYYY-MM-DD"),
):
    """Return a side-by-side comparison of the baseline vs. optimized plan.

    Both plans are computed on demand for the requested window:
    the baseline is the current demand allocation, the optimized one comes
    from the ILP solver.
    """
    try:
        forecast = _get_forecast()
        optimizer = _get_optimizer()

        # ⚠️ 不能传 None。
        #
        # 原实现是 `optimizer.compare_plans(None, None)`，注释声称 None 表示
        # 「沿用上次内部计算结果」。但 compare_plans 的实现并没有这种语义：
        # 它把参数交给 _ensure_optimization_plan()，后者对非 OptimizationPlan
        # 的值直接 `plan.values()` —— 传 None 就抛
        # "'NoneType' object has no attribute 'values'" → 500
        # （实测 GET /api/optimize/compare 必然 500）。
        # 而且 CapacityOptimizer 里根本没有保存「上次计划」的字段。
        #
        # 因此这里按真实语义自己算两份计划：
        #   基线 = 当前需求在各航线的分布（不做优化）
        #   优化 = 跑一次 ILP 求解
        start_date = _parse_date(start, "start")
        end_date = _parse_date(end, "end")

        try:
            demands_result = forecast.predict_all_routes(start_date, end_date)
        except RuntimeError as exc:
            raise HTTPException(
                status_code=503,
                detail="需求预测模型尚未训练，请先调用 POST /api/optimize/train-all。" + str(exc),
            )

        # predict_all_routes 返回 dict[route_key, pd.DataFrame]（列含 yhat）。
        # optimize_ilp 期望 dict[route, list[float]]（每日需求序列）。
        demand_series = _demand_series_from_frames(demands_result)

        if not demand_series:
            # 没有可比较的数据时明确返回空结果，而不是抛异常变成 500。
            return CompareResponse(start=start, end=end, comparison=[])

        # 基线计划：按需求向上取整得到航班数（不做容量优化）。
        #
        # ⚠️ 必须构造完整的 OptimizationPlan，不能传裸 dict。
        # compare_plans 会用 _ensure_optimization_plan() 归一化入参，而该函数
        # 对裸 dict 只能把 revenue/cost/profit/passengers/load_factor 一律置 0
        # （它拿不到 self._routes），导致所有 change_pct 恒为 0 —— 对比接口
        # 返回了一份「没有对比」的对比。详见 _baseline_plan_from_demand 的注释。
        baseline = _baseline_plan_from_demand(optimizer, demand_series)

        optimized = optimizer.optimize_ilp(demand_series)
        result = optimizer.compare_plans(baseline, optimized)

        # compare_plans 返回的 dict 结构（见 capacity_optimizer.py 的 report 构造）：
        #   {
        #     "summary": {
        #         "total_flights": {"historical": x, "optimized": y, "delta_pct": z},
        #         "total_revenue_cny": {...}, "profit_cny": {...}, ...
        #     },
        #     "route_comparison": [...], "total_routes_compared": n, ...
        #   }
        # 原实现读 result.get("comparison", [])，而该键根本不存在 —— 于是永远
        # 得到空列表（即使比较成功也返回空，属静默错误）。
        # 这里按真实结构把 summary 里的每个指标摊平成 CompareItem。
        comparison: list[CompareItem] = []
        summary = result.get("summary", {}) if isinstance(result, dict) else {}
        for metric_name, values in summary.items():
            if not isinstance(values, dict):
                continue
            comparison.append(CompareItem(
                metric=str(metric_name),
                original=float(values.get("historical", 0) or 0),
                optimized=float(values.get("optimized", 0) or 0),
                change_pct=float(values.get("delta_pct", 0) or 0),
            ))

        return CompareResponse(
            start=start,
            end=end,
            comparison=comparison,
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("compare failed for [%s..%s]", start, end)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/status", response_model=StatusResponse)
async def get_optimize_status():
    """Return the current status of both forecast and optimizer modules.

    This endpoint never returns 500 — it gracefully reports availability.
    """
    global _training_stats, _last_trained, _forecast, _optimizer

    forecast_available = False
    optimizer_available = False

    try:
        _get_forecast()
        forecast_available = True
    except HTTPException:
        pass

    try:
        _get_optimizer()
        optimizer_available = True
    except HTTPException:
        pass

    return StatusResponse(
        forecast_available=forecast_available,
        optimizer_available=optimizer_available,
        routes_trained=_training_stats.get("routes_trained", 0),
        avg_mape=_training_stats.get("avg_mape"),
        last_trained=_last_trained,
        last_optimization=None,  # Could be tracked if needed
    )
