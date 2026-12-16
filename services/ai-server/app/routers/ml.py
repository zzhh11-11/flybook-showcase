"""
ML Flight Prediction API Router.

Endpoint classification:
  INTERNAL (called by admin tooling, backend admin services, or scheduled jobs.
            Frontend does NOT call these directly in production):

    POST /api/ml/train                         — Train all ML models from CSV
    GET  /api/ml/template/{flight_no}          — Query flight schedule template
    GET  /api/ml/route-templates               — Query route templates
    GET  /api/ml/schedule-probability          — Predict flight probability for a date
    GET  /api/ml/generate-schedule             — Generate a monthly schedule
    GET  /api/ml/model-status                  — Get model training status
    GET  /api/ml/data-stats                    — Get training data and persisted model statistics
    POST /api/ml/models/save                   — Manually save models
    POST /api/ml/models/load                   — Manually load models
"""

from __future__ import annotations

import datetime
import hashlib
import hmac
import logging
import os
import pickle
import time
from typing import Optional

from fastapi import APIRouter, HTTPException, Query
from pydantic import BaseModel, ConfigDict, Field

from app.config import (
    settings,
    sign_file,
    verify_file_integrity,
    load_pickle_verified,
)
from app.utils.timeutil import now_cst_iso, now_cst_str

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/ml", tags=["ml"])

# ── Lazy-loaded ML service instances ──────────────────────────────────────
# Agent A creates these classes in app.services.ml_schedule_service.
# We guard imports so the router does not crash if the module is absent.

_extractor = None   # ScheduleTemplateExtractor
_prob_model = None  # ScheduleProbabilityModel


def _ensure_ml_dir() -> str:
    """Return the absolute path to the ml_models directory, creating it if needed."""
    models_dir = os.path.abspath(settings.ml_models_dir)
    os.makedirs(models_dir, exist_ok=True)
    return models_dir


def _get_extractor():
    """Lazy-load and return the ScheduleTemplateExtractor singleton."""
    global _extractor
    if _extractor is None:
        try:
            from app.services.ml_schedule_service import ScheduleTemplateExtractor
            _extractor = ScheduleTemplateExtractor()
        except ImportError as exc:
            raise HTTPException(
                status_code=503,
                detail="ML schedule service module not available: " + str(exc),
            )
    return _extractor


def _get_prob_model():
    """Lazy-load and return the ScheduleProbabilityModel singleton."""
    global _prob_model
    if _prob_model is None:
        try:
            from app.services.ml_schedule_service import ScheduleProbabilityModel
            _prob_model = ScheduleProbabilityModel()
        except ImportError as exc:
            raise HTTPException(
                status_code=503,
                detail="ML schedule service module not available: " + str(exc),
            )
    return _prob_model


# ── Pydantic models ──────────────────────────────────────────────────────

class TrainRequest(BaseModel):
    csv_path: str = Field(..., description="Absolute path to the CSV file for training")


class TrainResponse(BaseModel):
    status: str
    stats: dict | None = None


class TemplateItem(BaseModel):
    departure_time: str
    season: str = "generic"
    confidence: float = 1.0


class FlightTemplateResponse(BaseModel):
    flight_no: str
    templates: list[dict] = []
    outliers: int = 0


class RouteTemplatesResponse(BaseModel):
    route: str
    templates: list[dict] = []
    count: int = 0


class ScheduleProbResponse(BaseModel):
    route: str
    date: str
    flying_prob: float = 0.0
    threshold_exceeded: bool = False
    weekday: str = ""


class GenerateScheduleResponse(BaseModel):
    route: str
    dates: list[dict] = []
    count: int = 0


class ModelStatusResponse(BaseModel):
    trained: bool
    flight_templates: int = 0
    route_models: int = 0
    last_trained: str | None = None


class DataStatsResponse(BaseModel):
    training_data: dict
    models: dict
    errors: list[str] = []


class SaveLoadResponse(BaseModel):
    status: str
    message: str = ""


# ── In-memory training state ─────────────────────────────────────────────

_training_stats: dict = {}
_last_trained: Optional[str] = None


# ═══════════════════════════════════════════════════════════════════════════
# Training Endpoint
# ═══════════════════════════════════════════════════════════════════════════

def _validate_csv_path(csv_path: str) -> str:
    """Validate and normalize a training CSV path.

    Rejects:
      - Paths containing ".." (directory traversal)
      - Absolute paths outside allowed directories (when configured)
      - Paths that don't exist
      - Files exceeding the maximum size limit (default 50 MB)
      - Files that don't appear to be valid CSV (must start with expected content)

    Returns the normalized absolute path if valid.
    """
    # Reject path traversal attempts
    if ".." in csv_path:
        raise HTTPException(
            status_code=400,
            detail="Path traversal detected: '..' is not allowed in file paths",
        )

    # Restrict training CSVs to an allow-list of directories. When no allow-list
    # is configured, fall back to a sandboxed training directory so this
    # endpoint can never be used to read arbitrary files on the host
    # (path traversal / arbitrary absolute paths such as /etc/passwd).
    allowed_dirs = [d.strip() for d in settings.ml_allowed_train_dirs.split(",") if d.strip()]
    if not allowed_dirs:
        # Default sandbox: <project_root>/data/ml_train
        default_dir = os.path.join(
            os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))),
            "data", "ml_train",
        )
        allowed_dirs = [default_dir]

    abs_path = os.path.abspath(csv_path)
    allowed = False
    for allowed_dir in allowed_dirs:
        allowed_abs = os.path.abspath(allowed_dir)
        if abs_path == allowed_abs or abs_path.startswith(allowed_abs + os.sep):
            allowed = True
            break
    if not allowed:
        raise HTTPException(
            status_code=400,
            detail=f"File path must be within allowed directories: {', '.join(allowed_dirs)}",
        )
    csv_path = abs_path

    if not os.path.isfile(csv_path):
        raise HTTPException(status_code=400, detail=f"CSV file not found: {csv_path}")

    # SECURITY: Maximum file size check to prevent resource exhaustion (Issue #56).
    # Default 50 MB; override with ML_TRAIN_MAX_CSV_BYTES env var.
    max_bytes = getattr(settings, "ml_train_max_csv_bytes", 0) or 50 * 1024 * 1024
    file_size = os.path.getsize(csv_path)
    if file_size > max_bytes:
        raise HTTPException(
            status_code=400,
            detail=f"CSV file too large: {file_size} bytes (max {max_bytes} bytes)",
        )

    # SECURITY: Validate CSV content to reject obviously malicious/suspicious
    # files before they are passed to pandas/ML training (Issue #56).
    _validate_csv_content(csv_path)

    return csv_path


def _validate_csv_content(csv_path: str) -> None:
    """Validate CSV file content for expected structure and reject suspicious data.

    Checks:
      1. File is readable as text (not a binary blob masquerading as CSV).
      2. First line contains expected flight-related column headers.
      3. Early rows look like reasonable CSV data (not shellcode/HTML/XML).
    """
    try:
        with open(csv_path, "r", encoding="utf-8", errors="strict") as f:
            first_line = f.readline()
            if not first_line:
                raise HTTPException(status_code=400, detail="CSV file is empty")
            # Read a small sample to check for suspicious content
            sample = first_line
            for _ in range(10):
                line = f.readline()
                if not line:
                    break
                sample += line

    except UnicodeDecodeError:
        raise HTTPException(
            status_code=400,
            detail="CSV file is not valid UTF-8 text — rejected for security",
        )

    sample_lower = sample.lower()

    # Reject files that look like shell scripts, HTML, or XML
    _SUSPICIOUS_PATTERNS = [
        "#!/", "<?xml", "<html", "<script", "<!doctype",
        "import ", "def ", "class ", "exec(", "eval(",
    ]
    for pattern in _SUSPICIOUS_PATTERNS:
        if pattern in sample_lower[:1000]:
            raise HTTPException(
                status_code=400,
                detail=f"CSV file rejected: content appears to contain code (matched '{pattern}')",
            )

    # Check for expected flight-data column headers.
    # Accept any CSV that has at least one of these expected header keywords.
    _EXPECTED_HEADERS = [
        "flight", "departure", "arrival", "airline", "schedule",
        "route", "date", "time", "airport", "from", "to",
        "航班", "出发", "到达", "航空公司", "日期", "时间",
    ]
    has_expected = any(
        kw in first_line.lower() for kw in _EXPECTED_HEADERS
    )
    if not has_expected:
        raise HTTPException(
            status_code=400,
            detail=(
                "CSV file rejected: header row does not contain expected "
                "flight data columns. Expected keywords include: "
                + ", ".join(_EXPECTED_HEADERS[:8])
                + ", ..."
            ),
        )


@router.post("/train", response_model=TrainResponse)
async def train_models(req: TrainRequest):
    """Train all ML models (DBSCAN clustering + HMM) from a CSV file.

    Accepts a csv_path pointing to a domestic flight CSV.
    After training, models are automatically saved to the ml_models/ directory.
    """
    global _training_stats, _last_trained, _extractor, _prob_model

    csv_path = _validate_csv_path(req.csv_path)

    t0 = time.time()
    errors: list[str] = []

    try:
        from app.services.ml_schedule_service import (
            ScheduleTemplateExtractor,
            ScheduleProbabilityModel,
        )
    except ImportError as exc:
        raise HTTPException(
            status_code=503,
            detail="ML schedule service module not available: " + str(exc),
        )

    # ── 1. Train template extractor ──────────────────────────────────────
    try:
        _extractor = ScheduleTemplateExtractor()
        extractor_stats = _extractor.train_from_csv(csv_path, csv_format="route_master")
        logger.info("Template extractor trained: %s", extractor_stats)
    except Exception as exc:
        logger.exception("Template extractor training failed")
        errors.append(f"extractor: {exc}")
        extractor_stats = {}

    # ── 2. Train probability model ───────────────────────────────────────
    try:
        _prob_model = ScheduleProbabilityModel()
        prob_stats = _prob_model.train_from_csv(csv_path, csv_format="route_master")
        logger.info("Probability model trained: %s", prob_stats)
    except Exception as exc:
        logger.exception("Probability model training failed")
        errors.append(f"prob_model: {exc}")
        prob_stats = {}

    elapsed = round(time.time() - t0, 2)

    # Merge stats
    merged_stats = {}
    try:
        merged_stats.update(extractor_stats)
    except Exception:
        pass
    try:
        merged_stats.update(prob_stats)
    except Exception:
        pass
    merged_stats["training_time_seconds"] = elapsed
    if errors:
        merged_stats["errors"] = errors

    _training_stats = merged_stats
    _last_trained = now_cst_iso()

    # ── 3. Auto-save models ─────────────────────────────────────────────
    try:
        _save_models_internal()
        merged_stats["models_saved"] = True
    except Exception as exc:
        logger.exception("Auto-save after training failed")
        merged_stats["models_saved"] = False
        merged_stats.setdefault("errors", []).append(f"save: {exc}")

    return TrainResponse(status="ok", stats=merged_stats)


# ═══════════════════════════════════════════════════════════════════════════
# Query Endpoints
# ═══════════════════════════════════════════════════════════════════════════

@router.get("/template/{flight_no}", response_model=FlightTemplateResponse)
async def get_flight_template(flight_no: str):
    """Return the schedule template (clustered departure times) for a flight number.

    Example: GET /api/ml/template/CA1243
    """
    try:
        extractor = _get_extractor()
        result = extractor.get_template(flight_no)
        # ScheduleTemplateExtractor.get_template() 返回的是 **list[dict]**
        # （见 ml_schedule_service.py:805 的类型标注与实现：直接返回
        # self._templates.get(flight_no, [])），不是 dict。
        # 原实现按 dict 取值 result.get("templates", [])，于是任何已训练的
        # 模型都会抛 "'list' object has no attribute 'get'" → 500
        # （实测 GET /api/ml/template/CA1234 返回 500）。
        # 这里同时兼容两种形状：list 直接用，dict 才取 templates 键。
        if isinstance(result, list):
            templates = result
            outliers = 0
        else:
            templates = result.get("templates", [])
            outliers = result.get("outliers", 0)
        return FlightTemplateResponse(
            flight_no=flight_no,
            templates=templates,
            outliers=outliers,
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("Failed to get flight template for %s", flight_no)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/route-templates", response_model=RouteTemplatesResponse)
async def get_route_templates(
    from_code: str = Query(..., alias="from"),
    to_code: str = Query(..., alias="to"),
):
    """Return all schedule templates for a given route (airport codes).

    Example: GET /api/ml/route-templates?from=PEK&to=SHA
    """
    try:
        extractor = _get_extractor()
        result = extractor.get_route_templates(from_code, to_code)
        return RouteTemplatesResponse(
            route=f"{from_code}→{to_code}",
            templates=result if isinstance(result, list) else result.get("templates", []),
            count=len(result) if isinstance(result, list) else result.get("count", 0),
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("Failed to get route templates for %s→%s", from_code, to_code)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/schedule-probability", response_model=ScheduleProbResponse)
async def get_schedule_probability(
    route: str = Query(..., description="Route key, e.g. PEK-SHA"),
    date: str = Query(..., description="Date in YYYY-MM-DD format, e.g. 2026-06-15"),
):
    """Return the probability that a flight operates on the given route and date.

    Example: GET /api/ml/schedule-probability?route=PEK-SHA&date=2026-06-15
    """
    try:
        parts = route.split("-")
        if len(parts) != 2:
            raise HTTPException(status_code=400, detail="Route must be FROM-TO format, e.g. PEK-SHA")
        from_code, to_code = parts[0].strip().upper(), parts[1].strip().upper()
        model = _get_prob_model()
        result = model.predict(from_code, to_code, datetime.date.fromisoformat(date))
        return ScheduleProbResponse(
            route=route,
            date=date,
            flying_prob=result.get("flying_prob", 0.0),
            threshold_exceeded=result.get("threshold_exceeded", False),
            weekday=result.get("weekday", ""),
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("Failed to get schedule probability for %s on %s", route, date)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/generate-schedule", response_model=GenerateScheduleResponse)
async def generate_schedule(
    route: str = Query(..., description="Route key, e.g. PEK-SHA"),
    start: str = Query("", description="Start date YYYY-MM-DD"),
    end: str = Query("", description="End date YYYY-MM-DD"),
    date: str = Query("", description="Single date YYYY-MM-DD (alternative to start/end)"),
):
    """Generate a flight schedule (list of dates) for a route within a date range.

    Provide either ``start`` + ``end`` for a range, or ``date`` for a single day.

    Examples:
      GET /api/ml/generate-schedule?route=PEK-SHA&start=2026-07-01&end=2026-07-31
      GET /api/ml/generate-schedule?route=CAN-SYX&date=2026-07-03
    """
    try:
        parts = route.split("-")
        if len(parts) != 2:
            raise HTTPException(status_code=400, detail="Route must be FROM-TO format, e.g. PEK-SHA")
        from_code, to_code = parts[0].strip().upper(), parts[1].strip().upper()

        from datetime import date as date_type
        if date:
            start_date = end_date = date_type.fromisoformat(date)
        elif start and end:
            start_date = date_type.fromisoformat(start)
            end_date = date_type.fromisoformat(end)
        else:
            raise HTTPException(
                status_code=400,
                detail="Provide either 'date' or both 'start' and 'end' query parameters",
            )

        model = _get_prob_model()
        result = model.generate_schedule(from_code, to_code, start_date, end_date)
        dates = result if isinstance(result, list) else result.get("dates", [])
        return GenerateScheduleResponse(
            route=route,
            dates=dates,
            count=len(dates),
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("Failed to generate schedule for %s", route)
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/model-status", response_model=ModelStatusResponse)
async def get_model_status():
    """Return the current model training status.

    If models have not been trained or loading failed, returns trained=false.
    This endpoint never returns 500 — it always returns valid data.
    """
    global _training_stats, _last_trained, _extractor, _prob_model

    try:
        extractor = _extractor
        prob_model = _prob_model

        # Build status safely
        flight_templates = 0
        route_models = 0

        if _training_stats:
            flight_templates = _training_stats.get("flight_templates",
                                _training_stats.get("templates", 0))
            route_models = _training_stats.get("route_models",
                           _training_stats.get("models", 0))
        elif extractor is not None and prob_model is not None:
            try:
                flight_templates = getattr(extractor, "templates_count", 0)
            except Exception:
                pass
            try:
                route_models = getattr(prob_model, "route_models_count", 0)
            except Exception:
                pass

        trained = _last_trained is not None or (extractor is not None and prob_model is not None)

        return ModelStatusResponse(
            trained=trained,
            flight_templates=flight_templates,
            route_models=route_models,
            last_trained=_last_trained,
        )
    except Exception as exc:
        logger.exception("model-status check failed (non-fatal)")
        return ModelStatusResponse(trained=False)


# ═══════════════════════════════════════════════════════════════════════════
# Data Statistics Endpoint
# ═══════════════════════════════════════════════════════════════════════════

_model_stats_cache: dict | None = None
_model_stats_cache_time: float = 0.0

_training_data_cache: dict | None = None
_training_data_cache_path: str = ""
_training_data_cache_mtime: float = 0.0

MODEL_STATS_CACHE_TTL_SECONDS = 60.0


def _get_model_dir() -> str:
    """Return the absolute path to the configured ML models directory."""
    return os.path.abspath(settings.ml_models_dir)


def _load_metadata() -> dict:
    """Parse metadata.txt and return training metadata.

    Supports both the human-readable training-script format and the
    key=value format written by _save_models_internal().
    """
    meta_path = os.path.join(_get_model_dir(), "metadata.txt")
    result: dict[str, Any] = {
        "csv_path": "",
        "last_trained_at": "",
        "total_records": 0,
    }
    if not os.path.isfile(meta_path):
        return result

    try:
        with open(meta_path, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or "=" in line and ":" not in line:
                    # key=value format from _save_models_internal()
                    if line.startswith("last_trained="):
                        result["last_trained_at"] = line.split("=", 1)[1]
                    continue
                if "Training date:" in line:
                    result["last_trained_at"] = line.split(":", 1)[1].strip()
                elif "Data source:" in line:
                    result["csv_path"] = line.split(":", 1)[1].strip()
                elif "Data rows:" in line:
                    try:
                        result["total_records"] = int(line.split(":", 1)[1].strip())
                    except ValueError:
                        pass
    except Exception:
        logger.exception("Failed to parse metadata.txt")

    return result


def _resolve_csv_path(metadata: dict) -> str:
    """Resolve the training CSV path from metadata, falling back to defaults."""
    csv_path = metadata.get("csv_path", "")
    if csv_path and os.path.isfile(csv_path):
        return csv_path

    # Default locations relative to the ai-server package root.
    # ml_models/ is at app/services/ml_models, so go up three levels.
    candidates = [
        os.path.join(_get_model_dir(), "..", "..", "..", "data", "route_master_expanded.csv"),
        os.path.join(_get_model_dir(), "..", "..", "..", "data", "route_master.csv"),
    ]
    for candidate in candidates:
        candidate = os.path.abspath(candidate)
        if os.path.isfile(candidate):
            return candidate
    return ""


def _get_training_data_stats(csv_path: str) -> dict:
    """Return cached training-data stats when the CSV has not changed.

    Caches results keyed by CSV path and file mtime so repeated calls to
    /api/ml/data-stats do not re-parse the CSV on every request.
    """
    global _training_data_cache, _training_data_cache_path, _training_data_cache_mtime

    if csv_path and os.path.isfile(csv_path):
        mtime = os.path.getmtime(csv_path)
        if (
            _training_data_cache is not None
            and _training_data_cache_path == csv_path
            and _training_data_cache_mtime == mtime
        ):
            return _training_data_cache
        stats = _load_csv_stats(csv_path)
        _training_data_cache = stats
        _training_data_cache_path = csv_path
        _training_data_cache_mtime = mtime
        return stats

    # No valid CSV path — bypass cache and return empty stats.
    return _load_csv_stats(csv_path)


def _load_csv_stats(csv_path: str) -> dict:
    """Compute training-data statistics from the CSV.

    Uses pandas if available; otherwise falls back to a minimal line-based
    parser so the endpoint does not crash when pandas is absent.
    """
    result: dict[str, Any] = {
        "csv_path": csv_path,
        "total_records": 0,
        "unique_routes": 0,
        "covered_airports": 0,
        "source_quality": {},
    }
    if not csv_path or not os.path.isfile(csv_path):
        return result

    try:
        import pandas as pd
    except ImportError:
        pd = None  # type: ignore[assignment]

    if pd is not None:
        try:
            df = pd.read_csv(csv_path)
            result["total_records"] = len(df)
            df.columns = [c.strip() for c in df.columns]

            dep_col = "dep" if "dep" in df.columns else "dep_iata" if "dep_iata" in df.columns else None
            arr_col = "arr" if "arr" in df.columns else "arr_iata" if "arr_iata" in df.columns else None

            if dep_col and arr_col:
                routes = (
                    df[[dep_col, arr_col]]
                    .dropna()
                    .astype(str)
                    .apply(lambda row: f"{row[dep_col].strip().upper()}-{row[arr_col].strip().upper()}", axis=1)
                )
                result["unique_routes"] = int(routes.nunique())
                airports = pd.concat(
                    [
                        df[dep_col].dropna().astype(str).str.strip().str.upper(),
                        df[arr_col].dropna().astype(str).str.strip().str.upper(),
                    ]
                )
                result["covered_airports"] = int(airports.nunique())

            if "source_quality" in df.columns:
                counts = (
                    df["source_quality"]
                    .dropna()
                    .astype(str)
                    .str.strip()
                    .str.lower()
                    .value_counts()
                    .to_dict()
                )
                result["source_quality"] = {str(k): int(v) for k, v in counts.items()}
        except Exception:
            logger.exception("Failed to compute CSV stats with pandas")
    else:
        # Minimal fallback: count lines and source_quality values.
        try:
            with open(csv_path, "r", encoding="utf-8", errors="replace") as f:
                header = f.readline()
                if not header:
                    return result
                cols = [c.strip().lower() for c in header.split(",")]
                dep_idx = cols.index("dep") if "dep" in cols else None
                arr_idx = cols.index("arr") if "arr" in cols else None
                quality_idx = cols.index("source_quality") if "source_quality" in cols else None

                routes: set[str] = set()
                airports: set[str] = set()
                quality_counts: dict[str, int] = {}
                count = 0
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    parts = line.split(",")
                    count += 1
                    if dep_idx is not None and arr_idx is not None:
                        dep = parts[dep_idx].strip().upper() if dep_idx < len(parts) else ""
                        arr = parts[arr_idx].strip().upper() if arr_idx < len(parts) else ""
                        if dep and arr:
                            routes.add(f"{dep}-{arr}")
                            airports.add(dep)
                            airports.add(arr)
                    if quality_idx is not None and quality_idx < len(parts):
                        q = parts[quality_idx].strip().lower()
                        if q:
                            quality_counts[q] = quality_counts.get(q, 0) + 1

                result["total_records"] = count
                result["unique_routes"] = len(routes)
                result["covered_airports"] = len(airports)
                result["source_quality"] = quality_counts
        except Exception:
            logger.exception("Failed to compute CSV stats with fallback parser")

    return result


def _load_model_stats_from_disk() -> dict:
    """Load persisted pickle files and return model counts.

    Results are cached for MODEL_STATS_CACHE_TTL_SECONDS to avoid blocking
    repeated requests with disk I/O.
    """
    global _model_stats_cache, _model_stats_cache_time

    now = time.time()
    if _model_stats_cache is not None and (now - _model_stats_cache_time) < MODEL_STATS_CACHE_TTL_SECONDS:
        return _model_stats_cache

    if not settings.ml_allow_pickle_load:
        raise HTTPException(
            status_code=403,
            detail=(
                "Pickle deserialization is disabled for security. "
                "Set ML_ALLOW_PICKLE_LOAD=true in your environment to enable."
            ),
        )

    models_dir = _get_model_dir()
    result: dict[str, Any] = {
        "hmm_routes": 0,
        "template_flights": 0,
        "model_dir": models_dir,
        "last_trained_at": "",
    }
    errors: list[str] = []

    hmm_path = os.path.join(models_dir, "schedule_hmm_models.pkl")
    if os.path.isfile(hmm_path):
        try:
            payload = load_pickle_verified(hmm_path)
            models = payload.get("models", {}) if isinstance(payload, dict) else {}
            result["hmm_routes"] = len(models)
        except Exception as exc:
            errors.append(f"Failed to load schedule_hmm_models.pkl: {exc}")
    else:
        errors.append("schedule_hmm_models.pkl not found")

    templates_path = os.path.join(models_dir, "schedule_templates.pkl")
    if os.path.isfile(templates_path):
        try:
            payload = load_pickle_verified(templates_path)
            templates = payload.get("templates", {}) if isinstance(payload, dict) else {}
            result["template_flights"] = len(templates)
        except Exception as exc:
            errors.append(f"Failed to load schedule_templates.pkl: {exc}")
    else:
        errors.append("schedule_templates.pkl not found")

    # Prefer metadata timestamp; fall back to newest pickle file mtime.
    metadata = _load_metadata()
    last_trained = metadata.get("last_trained_at", "")
    if not last_trained:
        mtimes = [os.path.getmtime(p) for p in (hmm_path, templates_path) if os.path.isfile(p)]
        if mtimes:
            last_trained = datetime.datetime.fromtimestamp(
                max(mtimes), tz=datetime.timezone.utc
            ).isoformat()
    result["last_trained_at"] = last_trained

    _model_stats_cache = {"stats": result, "errors": errors}
    _model_stats_cache_time = now
    return _model_stats_cache


@router.get("/data-stats", response_model=DataStatsResponse)
async def get_data_stats():
    """Return training data and persisted model statistics.

    The response includes the CSV used for training, record/route/airport
    counts, source-quality breakdown, and counts of persisted HMM route
    models and flight templates.

    Example: GET /api/ml/data-stats
    """
    errors: list[str] = []

    metadata = _load_metadata()
    csv_path = _resolve_csv_path(metadata)
    training_data = _get_training_data_stats(csv_path)

    if not csv_path:
        errors.append("Training CSV not found")

    try:
        model_info = _load_model_stats_from_disk()
        models = model_info["stats"]
        errors.extend(model_info.get("errors", []))
    except HTTPException as exc:
        # Return partial data (training stats are still useful) with the
        # model-loading restriction recorded in errors.
        models = {
            "hmm_routes": 0,
            "template_flights": 0,
            "model_dir": _get_model_dir(),
            "last_trained_at": "",
        }
        errors.append(exc.detail)
    except Exception as exc:
        logger.exception("Failed to load model stats")
        models = {
            "hmm_routes": 0,
            "template_flights": 0,
            "model_dir": _get_model_dir(),
            "last_trained_at": "",
        }
        errors.append(f"Failed to load model stats: {exc}")

    return DataStatsResponse(training_data=training_data, models=models, errors=errors)


# ═══════════════════════════════════════════════════════════════════════════
# Model Persistence Endpoints
# ═══════════════════════════════════════════════════════════════════════════

def _save_models_internal() -> str:
    """Save current ML model instances to disk. Returns the directory path."""
    global _extractor, _prob_model

    models_dir = _ensure_ml_dir()

    if _extractor is not None and _extractor._is_trained:
        _extractor.save_models(models_dir)
        logger.info("Saved extractor to %s", models_dir)
        # Sign the pickle files for integrity verification
        for fname in os.listdir(models_dir):
            if fname.startswith("schedule_extractor") and fname.endswith(".pkl"):
                sign_file(os.path.join(models_dir, fname))

    if _prob_model is not None and _prob_model._is_trained:
        _prob_model.save_models(models_dir)
        logger.info("Saved prob model to %s", models_dir)
        for fname in os.listdir(models_dir):
            if fname.startswith("schedule_prob") and fname.endswith(".pkl"):
                sign_file(os.path.join(models_dir, fname))

    # Write metadata
    meta_path = os.path.join(models_dir, "metadata.txt")
    with open(meta_path, "w", encoding="utf-8") as f:
        f.write(f"last_trained={_last_trained or 'unknown'}\n")
        f.write(f"stats={_training_stats}\n")
    sign_file(meta_path)

    return models_dir


@router.post("/models/save", response_model=SaveLoadResponse)
async def save_models():
    """Manually persist the current models to disk."""
    global _extractor, _prob_model

    if _extractor is None and _prob_model is None:
        raise HTTPException(status_code=400, detail="No models in memory to save. Train first.")

    try:
        models_dir = _save_models_internal()
        return SaveLoadResponse(status="ok", message=f"Models saved to {models_dir}")
    except Exception as exc:
        logger.exception("Manual model save failed")
        raise HTTPException(status_code=500, detail=str(exc))


def _safe_load_pickle(file_path: str, description: str):
    """Load a pickle file with integrity verification.

    Thin HTTP-facing wrapper around ``config.load_pickle_verified`` so the
    policy (gate + HMAC + no-secret warning) stays identical to startup
    auto-load and service-layer loaders. Raises HTTPException on refusal.
    """
    try:
        return load_pickle_verified(file_path)
    except RuntimeError as exc:
        raise HTTPException(
            status_code=500,
            detail=f"Integrity check failed for {description}: {exc}. "
                   "The model file may have been tampered with.",
        )


@router.post("/models/load", response_model=SaveLoadResponse)
async def load_models():
    """Manually load previously saved models from disk."""
    global _extractor, _prob_model, _last_trained

    models_dir = _ensure_ml_dir()
    loaded_count = 0
    messages: list[str] = []

    # Load extractor
    extractor_path = os.path.join(models_dir, "schedule_extractor.pkl")
    if os.path.isfile(extractor_path):
        try:
            _extractor = _safe_load_pickle(extractor_path, "schedule_extractor")
            loaded_count += 1
            messages.append("schedule_extractor loaded")
            logger.info("Loaded extractor from %s", extractor_path)
        except HTTPException:
            raise
        except Exception as exc:
            messages.append(f"schedule_extractor failed: {exc}")
            logger.exception("Failed to load extractor")

    # Load prob model
    prob_path = os.path.join(models_dir, "schedule_prob_model.pkl")
    if os.path.isfile(prob_path):
        try:
            _prob_model = _safe_load_pickle(prob_path, "schedule_prob_model")
            loaded_count += 1
            messages.append("schedule_prob_model loaded")
            logger.info("Loaded prob model from %s", prob_path)
        except HTTPException:
            raise
        except Exception as exc:
            messages.append(f"schedule_prob_model failed: {exc}")
            logger.exception("Failed to load prob model")

    if loaded_count == 0:
        raise HTTPException(
            status_code=404,
            detail=f"No model files found in {models_dir} (looked for .pkl files)",
        )

    # Restore last_trained from metadata if available
    meta_path = os.path.join(models_dir, "metadata.txt")
    if os.path.isfile(meta_path):
        if not verify_file_integrity(meta_path):
            logger.warning("Metadata file integrity check failed — skipping")
        else:
            try:
                with open(meta_path, "r", encoding="utf-8") as f:
                    for line in f:
                        if line.startswith("last_trained="):
                            _last_trained = line.strip().split("=", 1)[1]
            except Exception:
                pass

    return SaveLoadResponse(
        status="ok",
        message=f"Loaded {loaded_count} model(s). " + "; ".join(messages),
    )


# ═══════════════════════════════════════════════════════════════════════════
# Price Prediction Endpoints
# ═══════════════════════════════════════════════════════════════════════════

_price_model = None  # PricePredictionModel singleton


def _get_price_model():
    """Lazy-load the price prediction model."""
    global _price_model
    if _price_model is None:
        try:
            from app.services.price_prediction import get_price_model
            _price_model = get_price_model()
        except Exception as exc:
            logger.warning("Price prediction model not available: %s", exc)
    return _price_model


class PricePredictRequest(BaseModel):
    """Request body for price prediction."""
    route: str = Field(..., description="Route key, e.g. PEK-SHA")
    airline: str = Field(..., description="Airline IATA code, e.g. CA")
    aircraft: str = Field(..., description="Aircraft type, e.g. A320")
    date: str = Field(..., description="Flight date YYYY-MM-DD")
    time: str = Field("12:00", description="Departure time HH:MM")
    advance_days: int = Field(7, ge=0, le=365, description="Days before flight when booking")
    availability_pct: float = Field(0.5, ge=0.0, le=1.0, description="Remaining seat percentage")


class PricePredictResponse(BaseModel):
    """Response for price prediction."""

    # Pydantic 2.9 reserves all model_ names. Use the 2.10+ prefixes for this API field.
    model_config = ConfigDict(protected_namespaces=("model_validate", "model_dump"))

    route: str
    airline: str
    aircraft: str
    date: str
    predicted_price: int = Field(description="Predicted economy price in yuan")
    factors: dict = Field(description="Price factors breakdown")
    model_used: str = Field(description="Model type: xgboost, linear, or rule-based")


class TrainPriceModelResponse(BaseModel):
    """Response for price model training."""
    status: str
    metrics: dict = Field(description="Training metrics: MAE, RMSE, R²")
    message: str


@router.post("/train-price-model", response_model=TrainPriceModelResponse)
async def train_price_model(
    n_samples: int = Query(5000, ge=1000, le=50000, description="Number of training samples"),
):
    """Train the price prediction model.

    INTERNAL endpoint — called by admin or scheduled jobs.
    """
    global _price_model, _last_trained

    try:
        from app.services.price_prediction import get_price_model
        model = get_price_model()
        metrics = model.train(n_samples=n_samples)
        model.save()
        _price_model = model
        _last_trained = now_cst_str()

        return TrainPriceModelResponse(
            status="ok",
            metrics=metrics,
            message=f"Price model trained with {n_samples} samples",
        )
    except Exception as exc:
        logger.exception("Price model training failed")
        raise HTTPException(status_code=500, detail=str(exc))


@router.get("/predict-price", response_model=PricePredictResponse)
async def predict_price(
    route: str = Query(..., description="Route key, e.g. PEK-SHA"),
    airline: str = Query(..., description="Airline IATA code, e.g. CA"),
    aircraft: str = Query(..., description="Aircraft type, e.g. A320"),
    date: str = Query(..., description="Flight date YYYY-MM-DD"),
    time: str = Query("12:00", description="Departure time HH:MM"),
    advance_days: int = Query(7, ge=0, le=365, description="Days before flight"),
    availability_pct: float = Query(0.5, ge=0.0, le=1.0, description="Seat availability"),
):
    """Predict flight price based on route, airline, aircraft, and other factors.

    Example: GET /api/ml/predict-price?route=PEK-SHA&airline=CA&aircraft=A320&date=2026-06-25
    """
    try:
        from app.services.pricing import PricingEngine
        from datetime import datetime

        engine = PricingEngine()

        # Parse route
        parts = route.split("-")
        if len(parts) != 2:
            raise HTTPException(status_code=400, detail="Route must be in format DEP-ARR, e.g. PEK-SHA")
        dep_code, arr_code = parts[0].upper(), parts[1].upper()

        # Parse date and time
        flight_date = datetime.strptime(date, "%Y-%m-%d").date()
        from datetime import time as time_cls
        dep_time = time_cls.fromisoformat(time) if isinstance(time, str) else time

        # Calculate factors
        distance = engine._get_distance(dep_code, arr_code)
        season_f = engine._season_factor(flight_date)
        time_f = engine._time_factor(dep_time)
        day_f = engine._day_factor(flight_date)
        airline_f = engine._airline_factor(airline)
        aircraft_f = engine._aircraft_factor(aircraft)

        # Get model prediction
        model = _get_price_model()
        if model and model.is_trained:
            predicted_price = model.predict(
                airline=airline,
                aircraft=aircraft,
                distance=distance,
                season_factor=season_f,
                time_factor=time_f,
                day_factor=day_f,
                advance_days=advance_days,
                availability_pct=availability_pct,
            )
            model_used = "xgboost" if hasattr(model.model, "get_booster") else "linear"
        else:
            # Use rule-based pricing
            predicted_price = engine.calculate_price(
                dep_code=dep_code,
                arr_code=arr_code,
                dep_time=dep_time,
                flight_date=flight_date,
                airline_code=airline,
                aircraft_type=aircraft,
            )
            model_used = "rule-based"

        return PricePredictResponse(
            route=route,
            airline=airline,
            aircraft=aircraft,
            date=date,
            predicted_price=predicted_price,
            factors={
                "distance_km": round(distance, 1),
                "season_factor": season_f,
                "time_factor": time_f,
                "day_factor": day_f,
                "airline_factor": airline_f,
                "aircraft_factor": aircraft_f,
                "advance_days": advance_days,
                "availability_pct": availability_pct,
            },
            model_used=model_used,
        )
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("Price prediction failed for %s", route)
        raise HTTPException(status_code=500, detail=str(exc))


def try_auto_load_models() -> bool:
    """Called on server startup. Returns True if models were loaded successfully.

    Skips loading if pickle deserialization is not explicitly enabled (security measure).
    Loads the canonical persisted model files produced by training:
    ``schedule_templates.pkl`` and ``schedule_hmm_models.pkl``.
    """
    global _extractor, _prob_model, _last_trained

    # Safety gate: do not load pickle files unless explicitly enabled
    if not settings.ml_allow_pickle_load:
        logger.info("Pickle loading disabled (ML_ALLOW_PICKLE_LOAD not set) — skipping auto-load")
        return False

    models_dir = _ensure_ml_dir()
    loaded = False

    try:
        from app.services.ml_schedule_service import (
            ScheduleTemplateExtractor,
            ScheduleProbabilityModel,
        )

        # Load schedule templates (canonical file from ScheduleTemplateExtractor.save_models)
        templates_path = os.path.join(models_dir, "schedule_templates.pkl")
        if os.path.isfile(templates_path):
            _extractor = ScheduleTemplateExtractor()
            _extractor.load_models(templates_path)
            loaded = True
            logger.info("Auto-loaded schedule templates with %d flights",
                         len(_extractor._templates))
        else:
            logger.info("No saved schedule templates found at %s", models_dir)

        # Load HMM route models (canonical file from ScheduleProbabilityModel.save_models)
        hmm_path = os.path.join(models_dir, "schedule_hmm_models.pkl")
        if os.path.isfile(hmm_path):
            _prob_model = ScheduleProbabilityModel()
            _prob_model.load_models(hmm_path)
            loaded = True
            logger.info("Auto-loaded HMM route models with %d routes",
                         len(_prob_model._models))
        else:
            logger.info("No saved HMM route models found at %s", models_dir)

    except FileNotFoundError:
        logger.info("No saved ML models found at %s", models_dir)
    except Exception:
        logger.exception("Failed to auto-load ML models")

    # Restore metadata (best-effort, no HMAC required for timestamp only)
    meta_path = os.path.join(models_dir, "metadata.txt")
    if os.path.isfile(meta_path):
        try:
            with open(meta_path, "r", encoding="utf-8") as f:
                for line in f:
                    if line.startswith("last_trained="):
                        _last_trained = line.strip().split("=", 1)[1]
        except Exception:
            pass

    return loaded
