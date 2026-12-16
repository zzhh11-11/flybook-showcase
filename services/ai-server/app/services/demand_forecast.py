"""Demand Forecasting Service for Flight Booking System
=========================================================

Phase 3 Step A: Demand Prediction Model

Generates synthetic historical demand data from route_master.csv flight
frequencies and trains time-series forecast models (Prophet with
sklearn MLPRegressor fallback) to predict future passenger demand per
route.

Architecture
------------
1. ``DemandDataGenerator`` — standalone synthetic data generator that
   derives base demand from flight frequency, then layers on seasonal
   effects, growth trends, and noise.  Designed so that future
   integration of real booking data only requires replacing this class.
2. ``ProphetForecaster`` — wraps Meta Prophet with Chinese public-holiday
   regressors.  Falls back to ``MLPForecaster`` when the ``prophet``
   package is unavailable.
3. ``MLPForecaster`` — sklearn ``MLPRegressor`` with engineered features
   (day-of-week / month one-hot, holiday flag, lag-7/14/30).  Lightweight
   LSTM alternative — no GPU required.
4. ``DemandForecastService`` — orchestrates data generation, model
   training, prediction (single-route and batch), persistence, and
   evaluation (MAE / RMSE / MAPE).
"""

from __future__ import annotations

import logging
import os
import pickle

from app.config import load_pickle_verified
import random
from collections import defaultdict
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any

import numpy as np
import pandas as pd

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

# Persistence directory (mirrors the existing ml_models/ convention)
_MODEL_DIR = Path(__file__).resolve().parent / "ml_models"

# Random seed for reproducibility
_SEED = 42
np.random.seed(_SEED)
random.seed(_SEED)

# Years covered by the historical dataset and prediction window
_HIST_START_YEAR = 2024
_HIST_END_YEAR = 2025
_PREDICT_YEAR = 2026

# ── Shared Chinese holiday utilities ──────────────────────────────────
# Replaces the previous hardcoded holiday sets (~130 lines) with the
# centralised module that uses chinese-calendar / holidays libraries
# when available, falling back to a built-in calendar covering 2024–2027.
from app.services.holidays import (  # noqa: E402
    is_holiday,
    is_spring_festival as _is_spring_festival,
    is_national_day as _is_national_day,
    is_summer_vacation as _is_summer_vacation,
)


# ===================================================================
# Synthetic demand data generator
# ===================================================================


class DemandDataGenerator:
    """Generate synthetic daily passenger-demand data from flight frequencies.

    This class is **intentionally decoupled** from the forecasting logic so
    that when real booking data becomes available, only this class needs to
    be replaced — the downstream ``DemandForecastService`` stays unchanged.

    Data generation rules
    ---------------------
    * Base demand is derived from the maximum single-flight frequency on a
      route (not the sum across flights, to avoid double-counting capacity).
    * Daily flights (7 d/w)       → 150–300 pax/day  (high)
    * 3–5 d/w                     →  60–150 pax/day  (medium)
    * 1–2 d/w                     →  20–80  pax/day  (low)
    * Seasonal multipliers:
      - Spring Festival:  × 1.40
      - Summer vacation:  × 1.30
      - National Day:     × 1.25
    * Annual growth: 3–8 % (randomised per route).
    * Daily noise: ±15 % uniform.
    """

    # Demand-tier ranges (pax/day, uniform random within range)
    _TIER_RANGES: dict[str, tuple[int, int]] = {
        "high": (150, 300),
        "medium": (60, 150),
        "low": (20, 80),
    }

    def __init__(self, csv_path: str | Path) -> None:
        """
        Parameters
        ----------
        csv_path : str or Path
            Absolute path to ``route_master.csv``.
        """
        self._csv_path = Path(csv_path)
        self._route_configs: dict[str, dict[str, Any]] = {}
        """route_key -> {base_demand, growth_rate, frequency_days}"""

    # ------------------------------------------------------------------
    # Public API
    # ------------------------------------------------------------------

    def generate(
        self,
        start_date: date | None = None,
        end_date: date | None = None,
        routes: list[str] | None = None,
    ) -> dict[str, pd.DataFrame]:
        """Generate 2 years of synthetic daily demand for every route.

        Parameters
        ----------
        start_date : date, optional
            Start of the historical window.  Defaults to 2024-01-01.
        end_date : date, optional
            End of the historical window.  Defaults to 2025-12-31.
        routes : list[str], optional
            When given, only generate demand for these route keys
            (e.g. ``["PEK-SHA"]``). ``None`` generates every route in
            ``route_master.csv``.

            This exists because generating all 3496 routes costs hundreds of
            MB and minutes of CPU: ``train_routes()`` only needs a handful of
            routes but used to call ``generate()`` with no filter, materialising
            the full table first and discarding 99% of it. Under the container's
            0.5 CPU / 512M limit that made ``POST /api/optimize/train-all``
            exceed a 300s timeout and push memory to 501/512MiB.

        Returns
        -------
        dict[str, pd.DataFrame]
            Mapping ``route_key`` → DataFrame with columns:
            ``ds`` (date), ``y`` (float passenger demand).
        """
        if start_date is None:
            start_date = date(_HIST_START_YEAR, 1, 1)
        if end_date is None:
            end_date = date(_HIST_END_YEAR, 12, 31)

        self._load_route_configs()
        date_range = pd.date_range(start=start_date, end=end_date, freq="D")

        wanted = None if routes is None else {str(r).strip().upper() for r in routes}

        result: dict[str, pd.DataFrame] = {}
        for route_key, cfg in self._route_configs.items():
            if wanted is not None and route_key.upper() not in wanted:
                continue
            df = self._generate_one_route(route_key, cfg, date_range)
            result[route_key] = df
            logger.debug(
                "Generated demand for %s: %d days, mean=%.1f",
                route_key, len(df), df["y"].mean(),
            )

        logger.info(
            "Generated synthetic demand for %d routes from %s to %s",
            len(result), start_date, end_date,
        )
        return result

    # ------------------------------------------------------------------
    # Internal: route configuration extraction
    # ------------------------------------------------------------------

    def _load_route_configs(self) -> None:
        """Parse route_master.csv and compute per-route demand parameters."""
        df = pd.read_csv(self._csv_path, encoding="utf-8")

        # Normalize headers
        df.columns = [c.strip() for c in df.columns]
        required = {"dep", "arr", "frequency"}
        missing = required - set(df.columns)
        if missing:
            raise ValueError(
                f"route_master.csv missing required columns: {missing}"
            )

        # Group by route
        grouped = df.groupby(["dep", "arr"])

        for (dep_iata, arr_iata), group in grouped:
            route_key = f"{str(dep_iata).strip().upper()}-{str(arr_iata).strip().upper()}"
            if not dep_iata or not arr_iata:
                continue

            # Determine maximum single-flight frequency (days/week)
            max_freq_days = 0
            for _, row in group.iterrows():
                freq_str = str(row.get("frequency", "")).strip()
                days = self._parse_frequency(freq_str)
                if len(days) > max_freq_days:
                    max_freq_days = len(days)

            # Map to demand tier
            if max_freq_days >= 7:
                tier = "high"
            elif max_freq_days >= 3:
                tier = "medium"
            else:
                tier = "low"

            lo, hi = self._TIER_RANGES[tier]
            base_demand = float(random.randint(lo, hi))

            # Growth rate: 3–8 % annually, per-route random
            growth_rate = random.uniform(0.03, 0.08)

            self._route_configs[route_key] = {
                "base_demand": base_demand,
                "growth_rate": growth_rate,
                "max_freq_days": max_freq_days,
                "tier": tier,
            }

        logger.info(
            "Loaded %d route configs from %s",
            len(self._route_configs), self._csv_path.name,
        )

    @staticmethod
    def _parse_frequency(freq_str: str) -> list[int]:
        """Parse numeric frequency string into ISO weekday numbers.

        ``"1357"`` → [1, 3, 5, 7]; ``"1234567"`` → [1,2,3,4,5,6,7].
        """
        days: list[int] = []
        for ch in freq_str:
            if ch.isdigit():
                d = int(ch)
                if 1 <= d <= 7:
                    days.append(d)
        return sorted(set(days))

    # ------------------------------------------------------------------
    # Internal: per-route time-series generation
    # ------------------------------------------------------------------

    def _generate_one_route(
        self,
        route_key: str,
        cfg: dict[str, Any],
        date_range: pd.DatetimeIndex,
    ) -> pd.DataFrame:
        """Build a 2-year daily demand series for a single route."""
        base = cfg["base_demand"]
        growth = cfg["growth_rate"]

        records: list[dict[str, Any]] = []
        for ts in date_range:
            d = ts.date()
            day_of_year = d.timetuple().tm_yday
            year_progress = day_of_year / 366.0  # approx fraction through year

            # Trend component
            years_from_start = d.year - _HIST_START_YEAR + year_progress
            trend_mult = 1.0 + growth * years_from_start

            # Seasonal component
            seasonal_mult = 1.0
            if _is_spring_festival(d):
                seasonal_mult = 1.40
            elif _is_summer_vacation(d):
                seasonal_mult = 1.30
            elif _is_national_day(d):
                seasonal_mult = 1.25

            # Noise: uniform ±15 %
            noise = random.uniform(0.85, 1.15)

            demand = base * trend_mult * seasonal_mult * noise
            demand = max(0.0, round(demand, 1))

            records.append({"ds": d, "y": demand})

        df = pd.DataFrame(records)
        df["ds"] = pd.to_datetime(df["ds"])
        return df[["ds", "y"]]


# ===================================================================
# Prophet forecaster (with sklearn MLP fallback)
# ===================================================================

# Attempt import; gracefully degrade if Prophet is not installed.
try:
    from prophet import Prophet

    _PROPHET_AVAILABLE = True
    logger.info("Prophet is available — using Prophet for demand forecasting.")
except ImportError:
    _PROPHET_AVAILABLE = False
    logger.warning(
        "Prophet not installed — falling back to sklearn MLPRegressor. "
        "Install with: pip install prophet>=1.1.0"
    )


class ProphetForecaster:
    """Meta Prophet time-series model per route with Chinese holiday effects.

    When Prophet is unavailable at import time, this class becomes a
    no-op shell and ``DemandForecastService`` automatically delegates to
    :class:`MLPForecaster`.

    Prophet parameters (per route)
    ------------------------------
    * ``yearly_seasonality=True``
    * ``weekly_seasonality=True``
    * ``daily_seasonality=False``
    * Additional regressors for Spring Festival, National Day, and summer
      vacation windows.
    """

    def __init__(self) -> None:
        self._models: dict[str, Any] = {}       # route_key → Prophet model
        self._is_trained: bool = False

    @property
    def is_available(self) -> bool:
        """``True`` when Prophet is installed and usable."""
        return _PROPHET_AVAILABLE

    # ------------------------------------------------------------------
    # Training
    # ------------------------------------------------------------------

    def train(
        self,
        route_key: str,
        df: pd.DataFrame,
        **kwargs: Any,
    ) -> None:
        """Train a Prophet model for a single route.

        Parameters
        ----------
        route_key : str
            Unique route identifier (e.g. ``"PEK-CAN"``).
        df : pd.DataFrame
            Must contain columns ``ds`` (datetime) and ``y`` (float).
        **kwargs
            Passed through to the ``Prophet`` constructor.
        """
        if not _PROPHET_AVAILABLE:
            raise RuntimeError("Prophet is not installed.")

        # Ensure expected columns
        data = df[["ds", "y"]].copy()
        data["ds"] = pd.to_datetime(data["ds"])
        if len(data) < 30:
            logger.warning(
                "Route %s has only %d data points; Prophet may be unstable.",
                route_key, len(data),
            )

        # --- Build holiday regressor columns ---
        data = self._add_holiday_regressors(data)

        # --- Configure Prophet ---
        model = Prophet(
            yearly_seasonality=kwargs.pop("yearly_seasonality", True),
            weekly_seasonality=kwargs.pop("weekly_seasonality", True),
            daily_seasonality=kwargs.pop("daily_seasonality", False),
            **kwargs,
        )

        # Add holiday-window regressors
        model.add_regressor("spring_festival")
        model.add_regressor("national_day")
        model.add_regressor("summer_vacation")

        # Fit
        model.fit(data)
        self._models[route_key] = model
        self._is_trained = True
        logger.debug("Prophet trained for route %s (%d obs)", route_key, len(data))

    # ------------------------------------------------------------------
    # Prediction
    # ------------------------------------------------------------------

    def predict(
        self,
        route_key: str,
        start_date: date,
        end_date: date,
    ) -> pd.DataFrame:
        """Forecast daily demand for a date range.

        Parameters
        ----------
        route_key : str
            Trained route key.
        start_date : date
            Start of forecast window (inclusive).
        end_date : date
            End of forecast window (inclusive).

        Returns
        -------
        pd.DataFrame
            Columns: ``ds``, ``yhat``, ``yhat_lower``, ``yhat_upper``.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train() first.")

        model = self._models.get(route_key)
        if model is None:
            raise KeyError(f"No Prophet model for route {route_key}")

        future = model.make_future_dataframe(
            periods=0,
            freq="D",
            include_history=False,
        )
        future["ds"] = pd.to_datetime(future["ds"])

        # Filter to the requested window **before** adding regressors so
        # that make_future_dataframe's internal logic works correctly.
        future_dates = pd.date_range(start=start_date, end=end_date, freq="D")
        future = pd.DataFrame({"ds": future_dates})

        # Add the same holiday regressors used during training
        future = self._add_holiday_regressors(future)

        forecast = model.predict(future)
        return forecast[["ds", "yhat", "yhat_lower", "yhat_upper"]]

    # ------------------------------------------------------------------
    # Helpers
    # ------------------------------------------------------------------

    @staticmethod
    def _add_holiday_regressors(df: pd.DataFrame) -> pd.DataFrame:
        """Append ``spring_festival``, ``national_day``, ``summer_vacation`` columns."""
        df = df.copy()
        df["spring_festival"] = df["ds"].apply(
            lambda x: 1 if _is_spring_festival(x.date() if hasattr(x, "date") else x) else 0
        )
        df["national_day"] = df["ds"].apply(
            lambda x: 1 if _is_national_day(x.date() if hasattr(x, "date") else x) else 0
        )
        df["summer_vacation"] = df["ds"].apply(
            lambda x: 1 if _is_summer_vacation(x.date() if hasattr(x, "date") else x) else 0
        )
        return df

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save_models(self, path: str | Path) -> None:
        """Pickle all Prophet models to disk.

        Parameters
        ----------
        path : str or Path
            Directory to save into.  A file ``prophet_models.pkl`` is
            created inside it.
        """
        if not self._is_trained:
            raise RuntimeError("No trained models to save.")

        dir_path = Path(path)
        dir_path.mkdir(parents=True, exist_ok=True)
        file_path = dir_path / "prophet_models.pkl"

        # Prophet models are complex objects (Stan fit); use pickle.
        with open(file_path, "wb") as f:
            pickle.dump(self._models, f, protocol=pickle.HIGHEST_PROTOCOL)
        logger.info("Saved %d Prophet models to %s", len(self._models), file_path)

    def load_models(self, path: str | Path) -> None:
        """Load Prophet models from a pickle file.

        Parameters
        ----------
        path : str or Path
            Path to the ``prophet_models.pkl`` file.
        """
        file_path = Path(path)
        if not file_path.exists():
            raise FileNotFoundError(f"Prophet models file not found: {file_path}")

        self._models = load_pickle_verified(str(file_path))
        self._is_trained = True
        logger.info("Loaded %d Prophet models from %s", len(self._models), file_path)


# ===================================================================
# MLP forecaster (sklearn fallback)
# ===================================================================


class MLPForecaster:
    """Lightweight time-series forecaster using sklearn ``MLPRegressor``.

    Engineered features
    -------------------
    * ``dow_<0..6>`` : one-hot day-of-week (Mon = 0)
    * ``month_<1..12>`` : one-hot month
    * ``is_holiday`` : binary flag
    * ``lag_7``, ``lag_14``, ``lag_30`` : demand N days prior

    This serves as a CPU-only alternative to LSTM/Prophet — no GPU or
    specialised time-series library required.
    """

    # sklearn MLPRegressor defaults — tuned for convergence on route_master data
    _MLP_KWARGS: dict[str, Any] = {
        "hidden_layer_sizes": (32, 16),
        "activation": "relu",
        "solver": "adam",
        "max_iter": 200,
        "random_state": _SEED,
        "early_stopping": True,
        "validation_fraction": 0.2,
        "n_iter_no_change": 15,
    }

    def __init__(self, **kwargs: Any) -> None:
        mlp_kwargs = {**self._MLP_KWARGS, **kwargs}
        self._mlp_kwargs = mlp_kwargs
        self._models: dict[str, dict[str, Any]] = {}
        """route_key → {model, scaler_y, feature_names, last_known}"""
        self._is_trained: bool = False

    # ------------------------------------------------------------------
    # Feature engineering
    # ------------------------------------------------------------------

    @staticmethod
    def _build_features(df: pd.DataFrame) -> tuple[np.ndarray, np.ndarray, list[str]]:
        """Build feature matrix X and target vector y from a demand DataFrame.

        Parameters
        ----------
        df : pd.DataFrame
            Must have columns ``ds`` (datetime) and ``y`` (float demand).

        Returns
        -------
        X : np.ndarray, shape (n_samples, n_features)
        y : np.ndarray, shape (n_samples,)
        feature_names : list[str]
        """
        n = len(df)
        if n < 31:
            raise ValueError(f"Need at least 31 data points, got {n}")

        ds = pd.to_datetime(df["ds"])
        y_vals = df["y"].values.astype(np.float64)

        feature_rows: list[list[float]] = []
        feature_names: list[str] = []

        # Day-of-week one-hot (7 features)
        dow = ds.dt.dayofweek.values  # 0=Mon … 6=Sun
        dow_oh = np.zeros((n, 7))
        for i in range(7):
            dow_oh[:, i] = (dow == i).astype(float)
            feature_names.append(f"dow_{i}")
        feature_rows.append(dow_oh)

        # Month one-hot (12 features)
        month = ds.dt.month.values  # 1..12
        month_oh = np.zeros((n, 12))
        for i in range(1, 13):
            month_oh[:, i - 1] = (month == i).astype(float)
            feature_names.append(f"month_{i}")
        feature_rows.append(month_oh)

        # Holiday flag (1 feature)
        holiday = np.array([1.0 if is_holiday(d.date()) else 0.0 for d in ds])
        feature_rows.append(holiday.reshape(-1, 1))
        feature_names.append("is_holiday")

        # The target starts at index 30 (need 30 lag days before first prediction)
        X_parts = [np.hstack(feature_rows)[30:, :]]

        # Lag features
        for lag in (7, 14, 30):
            lagged = np.full(n, np.nan)
            lagged[lag:] = y_vals[:-lag]
            X_parts.append(lagged[30:].reshape(-1, 1))
            feature_names.append(f"lag_{lag}")

        X = np.hstack(X_parts)
        y = y_vals[30:]

        # Drop rows with NaN lag features (first 30 days have NaN for lag_30)
        valid = ~np.isnan(X).any(axis=1)
        X = X[valid]
        y = y[valid]

        return X, y, feature_names

    def _build_prediction_features(
        self,
        feature_names: list[str],
        last_known: pd.DataFrame,
        future_dates: pd.DatetimeIndex,
        predictions_so_far: list[float] | None = None,
    ) -> np.ndarray:
        """Build feature matrix for future prediction dates using historical context.

        This is used during iterative forecasting: each future day's lag
        features use a mix of historical values and previously predicted values.
        """
        n = len(future_dates)
        historical = last_known.copy()
        historical["ds"] = pd.to_datetime(historical["ds"])
        hist_y = historical["y"].values.astype(np.float64)
        hist_ds = list(historical["ds"])

        # Combine historical + predicted values for lag lookups
        all_y = list(hist_y)
        all_dates = list(hist_ds)

        rows = []
        for i, ts in enumerate(future_dates):
            d = ts.date()
            row: list[float] = []

            for name in feature_names:
                if name.startswith("dow_"):
                    dow_idx = int(name.split("_")[1])
                    row.append(1.0 if d.weekday() == dow_idx else 0.0)
                elif name.startswith("month_"):
                    month_idx = int(name.split("_")[1])
                    row.append(1.0 if d.month == month_idx else 0.0)
                elif name == "is_holiday":
                    row.append(1.0 if is_holiday(d) else 0.0)
                elif name.startswith("lag_"):
                    lag_days = int(name.split("_")[1])
                    target_date = d - timedelta(days=lag_days)

                    # Search in historical + predicted
                    value = np.nan
                    for j, ad in enumerate(all_dates):
                        if hasattr(ad, "date"):
                            ad_date = ad.date() if hasattr(ad, "date") else ad
                        else:
                            ad_date = pd.Timestamp(ad).date()
                        if ad_date == target_date:
                            value = all_y[j]
                            break

                    # Use 0 if we can't find the value (edge case for early prediction)
                    if np.isnan(value):
                        value = 0.0
                    row.append(float(value))

            rows.append(row)

            # Append this date's prediction to the history for subsequent lag lookups
            if predictions_so_far and i < len(predictions_so_far):
                all_y.append(predictions_so_far[i])
                all_dates.append(ts)

        return np.array(rows)

    # ------------------------------------------------------------------
    # Training
    # ------------------------------------------------------------------

    def train(
        self,
        route_key: str,
        df: pd.DataFrame,
        **kwargs: Any,
    ) -> None:
        """Train an MLP regressor for a single route.

        Parameters
        ----------
        route_key : str
            Unique route identifier.
        df : pd.DataFrame
            Must contain ``ds`` (datetime) and ``y`` (float).
        **kwargs
            Passed through to ``MLPRegressor`` constructor.
        """
        from sklearn.neural_network import MLPRegressor
        from sklearn.preprocessing import StandardScaler

        X, y, feature_names = self._build_features(df)

        if len(X) < 10:
            logger.warning(
                "Route %s: only %d training samples after feature engineering; "
                "consider a simpler baseline.",
                route_key, len(X),
            )

        scaler_y = StandardScaler()
        y_scaled = scaler_y.fit_transform(y.reshape(-1, 1)).ravel()

        mlp_kwargs = {**self._mlp_kwargs, **kwargs}
        model = MLPRegressor(**mlp_kwargs)
        model.fit(X, y_scaled)

        # Compute residual std on training data for confidence intervals
        y_pred_scaled = model.predict(X)
        residuals_scaled = y_scaled - y_pred_scaled
        residual_std_scaled = float(np.std(residuals_scaled))
        # Store inverse-transformed residual std (in original demand units)
        residual_std_original = float(
            scaler_y.inverse_transform(
                np.array([[residual_std_scaled]])
            )[0, 0]
        )

        # Keep the last 30 days of history for lag-feature generation
        last_known = df.tail(30).copy()

        self._models[route_key] = {
            "model": model,
            "scaler_y": scaler_y,
            "feature_names": feature_names,
            "last_known": last_known,
            "residual_std": max(residual_std_original, 1.0),  # floor at 1 pax
        }
        self._is_trained = True
        logger.debug(
            "MLP trained for route %s (%d samples, residual_std=%.1f)",
            route_key, len(X), residual_std_original,
        )

    # ------------------------------------------------------------------
    # Prediction
    # ------------------------------------------------------------------

    def predict(
        self,
        route_key: str,
        start_date: date,
        end_date: date,
    ) -> pd.DataFrame:
        """Forecast daily demand with approximate confidence intervals.

        Returns the same column schema as :class:`ProphetForecaster`:
        ``ds``, ``yhat``, ``yhat_lower``, ``yhat_upper``.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train() first.")

        entry = self._models.get(route_key)
        if entry is None:
            raise KeyError(f"No MLP model for route {route_key}")

        model = entry["model"]
        scaler_y = entry["scaler_y"]
        feature_names = entry["feature_names"]
        last_known = entry["last_known"]
        residual_std = float(entry.get("residual_std", 1.0))

        future_dates = pd.date_range(start=start_date, end=end_date, freq="D")

        # Iterative prediction: predict one day at a time, feeding predictions
        # back as lag features for subsequent days.
        yhat_scaled_list: list[float] = []
        for i in range(len(future_dates)):
            # Dates up to current index
            current_future = future_dates[: i + 1]
            X_pred = self._build_prediction_features(
                feature_names, last_known, current_future, yhat_scaled_list
            )
            # Predict the last row
            row = X_pred[-1:].astype(np.float64)
            pred_scaled = float(model.predict(row)[0])
            yhat_scaled_list.append(pred_scaled)

        yhat_scaled = np.array(yhat_scaled_list).reshape(-1, 1)
        yhat = scaler_y.inverse_transform(yhat_scaled).ravel()

        # Confidence intervals based on training residual standard deviation.
        # Uses ±2σ (~95% interval) with the per-route residual_std computed
        # during training, floored at 1 passenger.
        ci_half_width = 2.0 * residual_std
        yhat_lower = yhat - ci_half_width
        yhat_upper = yhat + ci_half_width

        result = pd.DataFrame({
            "ds": future_dates,
            "yhat": np.round(yhat, 1),
            "yhat_lower": np.round(np.maximum(0, yhat_lower), 1),
            "yhat_upper": np.round(yhat_upper, 1),
        })
        return result

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save_models(self, path: str | Path) -> None:
        """Pickle MLP models to disk.

        Parameters
        ----------
        path : str or Path
            Directory to save into (file ``mlp_models.pkl``).
        """
        if not self._is_trained:
            raise RuntimeError("No trained models to save.")

        dir_path = Path(path)
        dir_path.mkdir(parents=True, exist_ok=True)
        file_path = dir_path / "mlp_models.pkl"

        with open(file_path, "wb") as f:
            pickle.dump(self._models, f, protocol=pickle.HIGHEST_PROTOCOL)
        logger.info("Saved %d MLP models to %s", len(self._models), file_path)

    def load_models(self, path: str | Path) -> None:
        """Load MLP models from a pickle file.

        Parameters
        ----------
        path : str or Path
            Path to ``mlp_models.pkl``.
        """
        file_path = Path(path)
        if not file_path.exists():
            raise FileNotFoundError(f"MLP models file not found: {file_path}")

        self._models = load_pickle_verified(str(file_path))
        self._is_trained = True
        logger.info("Loaded %d MLP models from %s", len(self._models), file_path)


# ===================================================================
# Metric helpers
# ===================================================================


def compute_metrics(y_true: np.ndarray, y_pred: np.ndarray) -> dict[str, float]:
    """Compute MAE, RMSE, and MAPE for regression evaluation.

    Parameters
    ----------
    y_true : np.ndarray
        Ground-truth values.
    y_pred : np.ndarray
        Predicted values (same shape).

    Returns
    -------
    dict
        ``{"mae": float, "rmse": float, "mape": float}``.
    """
    y_true = np.asarray(y_true, dtype=np.float64).ravel()
    y_pred = np.asarray(y_pred, dtype=np.float64).ravel()

    mae = float(np.mean(np.abs(y_true - y_pred)))
    rmse = float(np.sqrt(np.mean((y_true - y_pred) ** 2)))

    # MAPE — guard against division by zero
    mask = y_true > 1e-9
    if mask.sum() > 0:
        mape = float(np.mean(np.abs((y_true[mask] - y_pred[mask]) / y_true[mask]))) * 100.0
    else:
        mape = float("nan")

    return {"mae": round(mae, 4), "rmse": round(rmse, 4), "mape": round(mape, 4)}


def _as_finite_float(value: Any) -> float | None:
    """Return ``value`` as a float, or ``None`` if it is missing/NaN/inf.

    ``evaluate_all()`` writes ``float("nan")`` for routes whose hold-out split
    was too small (``_evaluate_one_route`` returns NaN when ``n < 37``), and
    ``pd.DataFrame`` also yields ``NaN`` for missing cells. ``np.nan`` must be
    filtered out explicitly — ``float('nan')`` would otherwise propagate into
    the aggregate mean and make every reported metric NaN.
    """
    if value is None:
        return None
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    if not np.isfinite(number):
        return None
    return number


# ===================================================================
# Demand forecasting service (orchestrator)
# ===================================================================


class DemandForecastService:
    """Orchestrates demand data generation, model training, prediction, and evaluation.

    Typical workflow
    ----------------
    ::

        svc = DemandForecastService("route_master.csv")
        svc.train_all()                                  # train Prophet (or MLP) per route
        pred = svc.predict_demand("PEK-CAN", date(2026,7,1), date(2026,7,31))
        eval_rpt = svc.evaluate_all()
        svc.save_models()
    """

    def __init__(self, route_master_path: str | Path) -> None:
        """
        Parameters
        ----------
        route_master_path : str or Path
            Absolute path to ``route_master.csv``.
        """
        self._route_master_path = Path(route_master_path)
        self._generator = DemandDataGenerator(self._route_master_path)
        self._demand_data: dict[str, pd.DataFrame] = {}
        self._prophet_forecaster = ProphetForecaster()
        self._mlp_forecaster = MLPForecaster()
        self._active_forecaster: str = "unknown"
        """``"prophet"`` or ``"mlp"`` — set after train_all()."""
        self._evaluation_report: pd.DataFrame | None = None

    # ------------------------------------------------------------------
    # Properties
    # ------------------------------------------------------------------

    @property
    def forecaster_type(self) -> str:
        """``"prophet"`` if Prophet is being used, ``"mlp"`` otherwise."""
        if not self._prophet_forecaster.is_available:
            return "mlp"
        return "prophet"

    @property
    def route_keys(self) -> list[str]:
        """List of all route keys with generated demand data."""
        return sorted(self._demand_data.keys())

    # ------------------------------------------------------------------
    # Training
    # ------------------------------------------------------------------

    def train_all(
        self,
        use_prophet: bool | None = None,
    ) -> dict[str, Any]:
        """Generate synthetic demand data and train models for all routes.

        Parameters
        ----------
        use_prophet : bool or None
            ``True`` = force Prophet (will crash if not installed).
            ``False`` = force MLP.
            ``None`` = auto-detect (Prophet if available, else MLP).

        Returns
        -------
        dict
            Summary with keys: ``n_routes``, ``forecaster``, ``n_trained``,
            ``skipped_routes``.
        """
        # --- Step 1: generate data ---
        self._demand_data = self._generator.generate()

        # --- Step 2: choose forecaster ---
        if use_prophet is None:
            use_prophet = _PROPHET_AVAILABLE

        if use_prophet and not _PROPHET_AVAILABLE:
            raise RuntimeError(
                "Prophet requested but not installed. "
                "Install with: pip install prophet>=1.1.0"
            )

        # --- Step 3: train per route ---
        skipped: list[str] = []
        n_trained = 0

        if use_prophet:
            self._active_forecaster = "prophet"
            forecaster_obj = self._prophet_forecaster
        else:
            self._active_forecaster = "mlp"
            forecaster_obj = self._mlp_forecaster

        for route_key, df in self._demand_data.items():
            try:
                forecaster_obj.train(route_key, df)
                n_trained += 1
            except Exception:
                logger.exception("Training failed for route %s", route_key)
                skipped.append(route_key)

        logger.info(
            "Training complete: %d/%d routes trained with %s (%d skipped)",
            n_trained, len(self._demand_data), self._active_forecaster, len(skipped),
        )

        # ── Evaluate and log summary metrics ────────────────────────
        eval_report = self._build_evaluation_summary(n_trained, skipped)
        logger.info(
            "Demand forecast evaluation: %s forecaster, %d routes, "
            "mean_demand=%.1f pax/day, median_demand=%.1f",
            self._active_forecaster, n_trained,
            eval_report.get("mean_demand", 0),
            eval_report.get("median_demand", 0),
        )

        return {
            "n_routes": len(self._demand_data),
            "forecaster": self._active_forecaster,
            "n_trained": n_trained,
            "skipped_routes": skipped,
            "evaluation": eval_report,
        }

    def train_routes(
        self,
        routes: list[str],
        use_prophet: bool | None = None,
    ) -> dict[str, Any]:
        """Generate synthetic demand data and train models for specified routes only.

        Parameters
        ----------
        routes : list[str]
            Route keys to train (e.g. ``["PEK-SHA", "PVG-CAN"]``).
        use_prophet : bool or None
            ``True`` = force Prophet (will crash if not installed).
            ``False`` = force MLP.
            ``None`` = auto-detect (Prophet if available, else MLP).

        Returns
        -------
        dict
            Summary with keys: ``n_routes``, ``forecaster``, ``n_trained``,
            ``skipped_routes``, ``evaluation``.
        """
        # --- Step 1: generate data (only for the requested routes) ---
        #
        # 必须把 routes 传下去。原实现是无参 generate()，会先把 route_master.csv
        # 里全部 3496 条航线的 730 天合成数据都造出来，再过滤到请求的几条 ——
        # 99% 的计算和内存都被丢掉了。在容器 0.5 CPU / 512M 的限制下，
        # 这让 train-all 直接超时并顶到内存上限。
        generated_data = self._generator.generate(routes=list(routes))

        # --- Step 2: filter to requested routes ---
        route_set = set(routes)
        missing_routes = sorted(route_set - set(generated_data.keys()))
        if missing_routes:
            logger.warning(
                "Requested routes not found in generated data: %s",
                missing_routes,
            )

        self._demand_data = {
            route: generated_data[route]
            for route in routes
            if route in generated_data
        }

        # --- Step 3: choose forecaster ---
        if use_prophet is None:
            use_prophet = _PROPHET_AVAILABLE

        if use_prophet and not _PROPHET_AVAILABLE:
            raise RuntimeError(
                "Prophet requested but not installed. "
                "Install with: pip install prophet>=1.1.0"
            )

        # --- Step 4: train per requested route ---
        skipped: list[str] = []
        n_trained = 0

        if use_prophet:
            self._active_forecaster = "prophet"
            forecaster_obj = self._prophet_forecaster
        else:
            self._active_forecaster = "mlp"
            forecaster_obj = self._mlp_forecaster

        for route_key, df in self._demand_data.items():
            try:
                forecaster_obj.train(route_key, df)
                n_trained += 1
            except Exception:
                logger.exception("Training failed for route %s", route_key)
                skipped.append(route_key)

        # Missing requested routes count as skipped too.
        skipped = missing_routes + skipped

        logger.info(
            "Training complete for configured routes: %d/%d routes trained with %s (%d skipped)",
            n_trained, len(self._demand_data), self._active_forecaster, len(skipped),
        )

        # ── Evaluate and log summary metrics ────────────────────────
        eval_report = self._build_evaluation_summary(n_trained, skipped)
        logger.info(
            "Demand forecast evaluation: %s forecaster, %d routes, "
            "mean_demand=%.1f pax/day, median_demand=%.1f",
            self._active_forecaster, n_trained,
            eval_report.get("mean_demand", 0),
            eval_report.get("median_demand", 0),
        )

        return {
            "n_routes": len(routes),
            "forecaster": self._active_forecaster,
            "n_trained": n_trained,
            "skipped_routes": skipped,
            "evaluation": eval_report,
        }

    # ------------------------------------------------------------------
    # Prediction
    # ------------------------------------------------------------------

    def predict_demand(
        self,
        route_key: str,
        start_date: date,
        end_date: date,
    ) -> pd.DataFrame:
        """Forecast daily demand for a single route.

        Parameters
        ----------
        route_key : str
            Route identifier (e.g. ``"PEK-CAN"``).
        start_date : date
            Start of forecast window (inclusive).
        end_date : date
            End of forecast window (inclusive).

        Returns
        -------
        pd.DataFrame
            Columns: ``ds``, ``yhat``, ``yhat_lower``, ``yhat_upper``.
        """
        forecaster = self._get_active_forecaster()
        return forecaster.predict(route_key, start_date, end_date)

    def predict_all_routes(
        self,
        start_date: date,
        end_date: date,
    ) -> dict[str, pd.DataFrame]:
        """Batch-forecast demand for all trained routes.

        Parameters
        ----------
        start_date : date
            Start of forecast window.
        end_date : date
            End of forecast window.

        Returns
        -------
        dict[str, pd.DataFrame]
            Mapping ``route_key`` → forecast DataFrame.
        """
        forecaster = self._get_active_forecaster()
        results: dict[str, pd.DataFrame] = {}
        for route_key in self._demand_data:
            try:
                results[route_key] = forecaster.predict(route_key, start_date, end_date)
            except Exception:
                logger.exception("Prediction failed for route %s", route_key)
        logger.info(
            "Batch prediction done: %d/%d routes",
            len(results), len(self._demand_data),
        )
        return results

    # ------------------------------------------------------------------
    # Evaluation
    # ------------------------------------------------------------------

    def evaluate_all(self) -> pd.DataFrame:
        """Evaluate every trained route on an 80/20 hold-out split.

        Returns
        -------
        pd.DataFrame
            One row per route with ``route``, ``mae``, ``rmse``, ``mape``,
            ``n_train``, ``n_test``.
        """
        forecaster = self._get_active_forecaster()
        rows: list[dict[str, Any]] = []

        for route_key, df in self._demand_data.items():
            try:
                metrics = self._evaluate_one_route(route_key, df, forecaster)
                metrics["route"] = route_key
                rows.append(metrics)
            except Exception:
                logger.exception("Evaluation failed for route %s", route_key)
                rows.append({
                    "route": route_key,
                    "mae": float("nan"),
                    "rmse": float("nan"),
                    "mape": float("nan"),
                    "n_train": 0,
                    "n_test": 0,
                })

        self._evaluation_report = pd.DataFrame(rows)
        logger.info(
            "Evaluation complete for %d routes — avg MAE=%.2f, avg RMSE=%.2f, avg MAPE=%.1f%%",
            len(rows),
            self._evaluation_report["mae"].mean() if not self._evaluation_report.empty else 0,
            self._evaluation_report["rmse"].mean() if not self._evaluation_report.empty else 0,
            self._evaluation_report["mape"].mean() if not self._evaluation_report.empty else 0,
        )
        return self._evaluation_report

    def _evaluate_one_route(
        self,
        route_key: str,
        df: pd.DataFrame,
        forecaster: ProphetForecaster | MLPForecaster,
    ) -> dict[str, Any]:
        """Train on first 80 % of data, evaluate on last 20 %."""
        n = len(df)
        split_idx = int(n * 0.8)
        if split_idx < 30 or (n - split_idx) < 5:
            return {"mae": float("nan"), "rmse": float("nan"), "mape": float("nan"),
                    "n_train": n, "n_test": 0}

        train_df = df.iloc[:split_idx].copy()
        test_df = df.iloc[split_idx:].copy()

        # Train a fresh model on the training split
        # (we create a temporary forecaster instance to avoid polluting the
        # production model)
        if isinstance(forecaster, ProphetForecaster):
            temp = ProphetForecaster()
        else:
            temp = MLPForecaster()

        temp.train(route_key, train_df)

        start = test_df["ds"].iloc[0]
        end = test_df["ds"].iloc[-1]
        if hasattr(start, "date"):
            start = start.date()
        if hasattr(end, "date"):
            end = end.date()

        pred = temp.predict(route_key, start, end)
        pred = pred.sort_values("ds").reset_index(drop=True)
        test_sorted = test_df.sort_values("ds").reset_index(drop=True)

        # Align lengths
        min_len = min(len(pred), len(test_sorted))
        y_true = test_sorted["y"].values[:min_len]
        y_pred = pred["yhat"].values[:min_len]

        metrics = compute_metrics(y_true, y_pred)
        metrics["n_train"] = len(train_df)
        metrics["n_test"] = min_len
        return metrics

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save_models(self, path: str | Path | None = None) -> dict[str, str]:
        """Persist all trained models and the evaluation report to disk.

        Parameters
        ----------
        path : str or Path, optional
            Directory to save into.  Defaults to ``ml_models/`` relative
            to this file.

        Returns
        -------
        dict[str, str]
            Mapping ``"prophet"`` / ``"mlp"`` / ``"evaluation"`` → file path.
        """
        dir_path = Path(path) if path else _MODEL_DIR
        dir_path.mkdir(parents=True, exist_ok=True)

        saved: dict[str, str] = {}

        if self._active_forecaster == "prophet":
            self._prophet_forecaster.save_models(dir_path)
            saved["prophet"] = str((dir_path / "prophet_models.pkl").resolve())
        elif self._active_forecaster == "mlp":
            self._mlp_forecaster.save_models(dir_path)
            saved["mlp"] = str((dir_path / "mlp_models.pkl").resolve())

        if self._evaluation_report is not None:
            eval_path = dir_path / "demand_evaluation.csv"
            self._evaluation_report.to_csv(eval_path, index=False)
            saved["evaluation"] = str(eval_path.resolve())

        logger.info("Saved demand forecast models to %s", dir_path)
        return saved

    def load_models(self, path: str | Path | None = None) -> None:
        """Load previously persisted models from disk.

        Parameters
        ----------
        path : str or Path, optional
            Path to a pickle file or directory.  If a directory, looks for
            ``prophet_models.pkl`` or ``mlp_models.pkl`` inside it.
            Defaults to ``ml_models/``.
        """
        file_path = Path(path) if path else _MODEL_DIR

        if file_path.is_dir():
            prophet_path = file_path / "prophet_models.pkl"
            mlp_path = file_path / "mlp_models.pkl"
            if prophet_path.exists():
                self._prophet_forecaster.load_models(prophet_path)
                self._active_forecaster = "prophet"
                logger.info("Loaded Prophet models from %s", prophet_path)
            elif mlp_path.exists():
                self._mlp_forecaster.load_models(mlp_path)
                self._active_forecaster = "mlp"
                logger.info("Loaded MLP models from %s", mlp_path)
            else:
                raise FileNotFoundError(
                    f"No model file found in {file_path} "
                    f"(looked for prophet_models.pkl and mlp_models.pkl)"
                )
        else:
            # Assume it's a direct file path
            if "prophet" in file_path.name.lower():
                self._prophet_forecaster.load_models(file_path)
                self._active_forecaster = "prophet"
            else:
                self._mlp_forecaster.load_models(file_path)
                self._active_forecaster = "mlp"

        # Load evaluation report if present
        if file_path.is_dir():
            eval_path = file_path / "demand_evaluation.csv"
        else:
            eval_path = file_path.parent / "demand_evaluation.csv"
        if eval_path.exists():
            self._evaluation_report = pd.read_csv(eval_path)

    # ------------------------------------------------------------------
    # Helpers
    # ------------------------------------------------------------------

    def _build_evaluation_summary(
        self, n_trained: int, skipped: list[str]
    ) -> dict[str, Any]:
        """Build a lightweight evaluation summary from trained demand data.

        Computes aggregate statistics across all routes without running
        the full 80/20 hold-out evaluation (which is available via
        ``evaluate_all()``).
        """
        all_demand: list[float] = []
        route_stats: list[dict[str, Any]] = []

        for route_key, df in self._demand_data.items():
            if route_key in skipped:
                continue
            y = df["y"].values.astype(np.float64)
            if len(y) == 0:
                continue
            all_demand.extend(y.tolist())
            route_stats.append({
                "route": route_key,
                "mean": round(float(np.mean(y)), 1),
                "std": round(float(np.std(y)), 1),
                "days": len(y),
            })

        if not all_demand:
            return {
                "mean_demand": 0.0,
                "median_demand": 0.0,
                "n_routes_evaluated": 0,
            }

        return {
            "mean_demand": round(float(np.mean(all_demand)), 1),
            "median_demand": round(float(np.median(all_demand)), 1),
            "min_demand": round(float(np.min(all_demand)), 1),
            "max_demand": round(float(np.max(all_demand)), 1),
            "n_routes_evaluated": len(route_stats),
            "n_skipped": len(skipped),
        }

    def _get_active_forecaster(self) -> ProphetForecaster | MLPForecaster:
        """Return the currently active forecaster instance."""
        if self._active_forecaster == "prophet":
            return self._prophet_forecaster
        elif self._active_forecaster == "mlp":
            return self._mlp_forecaster
        raise RuntimeError(
            "No forecaster selected. Call train_all() first."
        )

    def get_evaluation_report(self) -> pd.DataFrame | None:
        """Return the cached evaluation report, or ``None``."""
        return self._evaluation_report

    def summarize_holdout_evaluation(self) -> dict[str, Any]:
        """Run the 80/20 hold-out evaluation and return aggregate metrics.

        Why this is not part of ``train_routes()``
        ------------------------------------------
        ``train_routes()`` reports ``_build_evaluation_summary()``, which only
        describes the *training* data (mean/median/min/max demand) — it never
        computes an error metric, and its docstring says so explicitly
        ("without running the full 80/20 hold-out evaluation"). Callers that
        read ``evaluation["avg_mape"]`` therefore always got the default
        ``0.0``, which reads as "0% error" — a perfect model — when in fact
        nothing had been measured.

        ``evaluate_all()`` is the only source of a real MAPE, but it re-trains
        a temporary model per route on the first 80% of the data: measured on
        the 6 configured routes it costs a further **22.9s** on top of the
        11.0s training (peak RSS unchanged at 213MB, so memory is not a
        concern). That is too much to add to every startup warm-up, which is
        why it is a separate, explicit call.

        Returns
        -------
        dict
            ``avg_mape``/``avg_mae``/``avg_rmse`` as floats (percent for
            MAPE), ``n_routes_evaluated``, and ``per_route`` rows. If the
            evaluation produced no usable rows the metric keys are ``None``
            rather than ``0.0`` so callers cannot mistake "not measured" for
            "no error".
        """
        empty: dict[str, Any] = {
            "avg_mape": None,
            "avg_mae": None,
            "avg_rmse": None,
            "n_routes_evaluated": 0,
            "per_route": [],
        }

        report = self.evaluate_all()
        if report is None or getattr(report, "empty", True):
            return empty

        per_route: list[dict[str, Any]] = []
        mapes: list[float] = []
        maes: list[float] = []
        rmses: list[float] = []
        for _, row in report.iterrows():
            route = str(row.get("route", ""))
            mape = _as_finite_float(row.get("mape"))
            mae = _as_finite_float(row.get("mae"))
            rmse = _as_finite_float(row.get("rmse"))
            if mape is None or mae is None or rmse is None:
                # A route whose hold-out split was too small yields NaN; skip it
                # instead of letting NaN poison the aggregate mean.
                continue
            mapes.append(mape)
            maes.append(mae)
            rmses.append(rmse)
            per_route.append({
                "route": route,
                "mape": round(mape, 2),
                "mae": round(mae, 2),
                "rmse": round(rmse, 2),
            })

        if not mapes:
            return empty

        return {
            "avg_mape": round(sum(mapes) / len(mapes), 2),
            "avg_mae": round(sum(maes) / len(maes), 2),
            "avg_rmse": round(sum(rmses) / len(rmses), 2),
            "n_routes_evaluated": len(mapes),
            "per_route": per_route,
        }
