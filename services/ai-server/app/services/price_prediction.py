"""
Flight price prediction ML model using XGBoost.

Features:
- Airline code (encoded)
- Aircraft type (encoded)
- Distance (km)
- Season factor
- Time factor
- Day of week factor
- Advance booking days
- Seat availability percentage
- Route popularity

Target: Ticket price (yuan)
"""

from __future__ import annotations

import json
import logging
import os
import pickle

from app.config import load_pickle_verified
from datetime import date, timedelta
from pathlib import Path
from typing import Optional

import numpy as np
import pandas as pd

logger = logging.getLogger(__name__)

# ── Constants ───────────────────────────────────────────────────────────────

MODEL_DIR = Path("app/ml_models")
PRICE_MODEL_PATH = MODEL_DIR / "price_predictor.pkl"

# ── Feature encoding maps ────────────────────────────────────────────────────

AIRLINE_ENCODE = {
    "CA": 1, "MU": 2, "CZ": 3, "HU": 4, "FM": 5, "ZH": 6, "SC": 7,
    "3U": 8, "MF": 9, "9C": 10, "HO": 11, "G5": 12, "KY": 13, "GS": 14,
    "OTHER": 0
}

AIRCRAFT_ENCODE = {
    # Wide-body
    "A350": 1, "A359": 1, "A35K": 1, "A330": 2, "A332": 2, "A333": 2,
    "B777": 3, "B77W": 3, "B773": 3, "B787": 4, "B788": 4, "B789": 4, "B747": 5,
    # Narrow-body
    "A320": 6, "A320N": 6, "A321": 7, "A321N": 7,
    "B737": 8, "B738": 8, "B739": 8, "B737M": 8,
    # Regional
    "CRJ": 9, "CR9": 9, "CRJ2": 9, "E190": 10, "E195": 10, "ARJ21": 11,
    "OTHER": 0
}


# ═══════════════════════════════════════════════════════════════════════════════
# Price Prediction Model
# ═══════════════════════════════════════════════════════════════════════════════

class PricePredictionModel:
    """XGBoost-based flight price prediction model."""

    def __init__(self):
        self.model = None
        self.is_trained = False
        self.feature_names = [
            "airline", "aircraft", "distance", "season", "time",
            "day_of_week", "advance_days", "availability_pct", "route_popularity"
        ]

    # ── Training ───────────────────────────────────────────────────────────

    def train(
        self,
        training_data: pd.DataFrame | None = None,
        n_samples: int = 5000,
    ) -> dict:
        """Train the price prediction model.

        Args:
            training_data: DataFrame with features and target price.
                          If None, generates synthetic training data.
            n_samples: Number of synthetic samples to generate.

        Returns:
            Training metrics (MAE, RMSE, R²).
        """
        try:
            import xgboost as xgb
        except ImportError:
            logger.warning("XGBoost not installed, using fallback linear model")
            return self._train_linear_fallback(training_data, n_samples)

        if training_data is None:
            training_data = self._generate_training_data(n_samples)

        # Prepare features
        X = training_data[self.feature_names].values
        y = training_data["price"].values

        # Train XGBoost regressor
        self.model = xgb.XGBRegressor(
            n_estimators=100,
            max_depth=6,
            learning_rate=0.1,
            objective="reg:squarederror",
            random_state=42,
        )
        self.model.fit(X, y)

        # Evaluate
        y_pred = self.model.predict(X)
        mae = np.mean(np.abs(y - y_pred))
        rmse = np.sqrt(np.mean((y - y_pred) ** 2))
        r2 = 1 - np.sum((y - y_pred) ** 2) / np.sum((y - np.mean(y)) ** 2)

        self.is_trained = True
        logger.info(f"Price model trained: MAE={mae:.1f}, RMSE={rmse:.1f}, R²={r2:.3f}")

        return {"mae": mae, "rmse": rmse, "r2": r2, "n_samples": n_samples}

    def _train_linear_fallback(
        self,
        training_data: pd.DataFrame | None = None,
        n_samples: int = 5000,
    ) -> dict:
        """Fallback linear regression when XGBoost is unavailable."""
        from sklearn.linear_model import LinearRegression

        if training_data is None:
            training_data = self._generate_training_data(n_samples)

        X = training_data[self.feature_names].values
        y = training_data["price"].values

        self.model = LinearRegression()
        self.model.fit(X, y)

        y_pred = self.model.predict(X)
        mae = np.mean(np.abs(y - y_pred))
        rmse = np.sqrt(np.mean((y - y_pred) ** 2))
        r2 = 1 - np.sum((y - y_pred) ** 2) / np.sum((y - np.mean(y)) ** 2)

        self.is_trained = True
        logger.info(f"Linear model trained: MAE={mae:.1f}, RMSE={rmse:.1f}, R²={r2:.3f}")

        return {"mae": mae, "rmse": rmse, "r2": r2, "n_samples": n_samples, "model": "linear"}

    def _generate_training_data(self, n_samples: int) -> pd.DataFrame:
        """Generate synthetic training data based on pricing formula."""
        from app.services.pricing import PricingEngine, AIRLINE_FACTORS, AIRCRAFT_FACTORS

        np.random.seed(42)
        engine = PricingEngine()

        # Sample parameters
        airlines = list(AIRLINE_FACTORS.keys()) + ["XX"]  # include unknown
        aircrafts = list(AIRCRAFT_FACTORS.keys()) + ["XX"]
        airports = ["PEK", "SHA", "CAN", "SZX", "PVG", "CTU", "XIY", "HGH", "NKG", "WUH"]

        data = []
        for _ in range(n_samples):
            # Random route
            dep = np.random.choice(airports)
            arr = np.random.choice([a for a in airports if a != dep])

            # Random date (future 1-60 days)
            flight_date = date.today() + timedelta(days=np.random.randint(1, 60))
            booking_date = date.today() - timedelta(days=np.random.randint(0, 30))

            # Random time
            hour = np.random.randint(0, 24)
            minute = np.random.choice([0, 30])
            from datetime import time as time_cls
            dep_time = time_cls(hour, minute)

            # Random airline and aircraft
            airline = np.random.choice(airlines)
            aircraft = np.random.choice(aircrafts)

            # Random seat availability
            total_seats = np.random.choice([120, 150, 180, 200])
            remaining_pct = np.random.uniform(0.05, 0.95)
            remaining_seats = int(total_seats * remaining_pct)

            # Calculate price using enhanced pricing engine
            price = engine.calculate_price(
                dep_code=dep,
                arr_code=arr,
                dep_time=dep_time,
                flight_date=flight_date,
                airline_code=airline,
                aircraft_type=aircraft,
                booking_date=booking_date,
                remaining_seats=remaining_seats,
                total_seats=total_seats,
            )

            # Extract features
            distance = engine._get_distance(dep, arr)
            season_f = engine._season_factor(flight_date)
            time_f = engine._time_factor(dep_time)
            day_f = engine._day_factor(flight_date)
            airline_f = engine._airline_factor(airline)
            aircraft_f = engine._aircraft_factor(aircraft)
            advance_f = engine._advance_factor(booking_date, flight_date)
            avail_f = engine._availability_factor(remaining_seats, total_seats)

            data.append({
                "airline": AIRLINE_ENCODE.get(airline, 0),
                "aircraft": AIRCRAFT_ENCODE.get(aircraft, 0),
                "distance": distance,
                "season": season_f,
                "time": time_f,
                "day_of_week": day_f,
                "advance_days": (flight_date - booking_date).days,
                "availability_pct": remaining_pct,
                "route_popularity": 1.0 if dep in ["PEK", "SHA", "CAN"] else 0.8,
                "price": price,
            })

        return pd.DataFrame(data)

    # ── Prediction ───────────────────────────────────────────────────────────

    def predict(
        self,
        airline: str,
        aircraft: str,
        distance: float,
        season_factor: float,
        time_factor: float,
        day_factor: float,
        advance_days: int,
        availability_pct: float,
        route_popularity: float = 1.0,
    ) -> int:
        """Predict flight price based on features.

        Returns:
            Predicted price in yuan (rounded to nearest 10).
        """
        if not self.is_trained:
            logger.warning("Model not trained, using rule-based prediction")
            return self._rule_based_prediction(
                distance, season_factor, time_factor, day_factor,
                advance_days, availability_pct
            )

        features = np.array([
            AIRLINE_ENCODE.get(airline.upper(), 0),
            AIRCRAFT_ENCODE.get(aircraft.upper(), 0),
            distance,
            season_factor,
            time_factor,
            day_factor,
            advance_days,
            availability_pct,
            route_popularity,
        ]).reshape(1, -1)

        pred = self.model.predict(features)[0]
        return max(100, round(pred / 10) * 10)

    def _rule_based_prediction(
        self,
        distance: float,
        season_factor: float,
        time_factor: float,
        day_factor: float,
        advance_days: int,
        availability_pct: float,
    ) -> int:
        """Fallback rule-based price calculation."""
        base_price = distance * 0.45 + 180

        # Advance factor
        if advance_days <= 0:
            advance_factor = 1.50
        elif advance_days <= 3:
            advance_factor = 1.30
        elif advance_days <= 7:
            advance_factor = 1.15
        elif advance_days <= 14:
            advance_factor = 1.00
        elif advance_days <= 30:
            advance_factor = 0.85
        else:
            advance_factor = 0.75

        # Availability factor
        if availability_pct < 0.10:
            avail_factor = 1.30
        elif availability_pct < 0.30:
            avail_factor = 1.15
        elif availability_pct < 0.50:
            avail_factor = 1.00
        else:
            avail_factor = 0.90

        price = base_price * season_factor * time_factor * day_factor * advance_factor * avail_factor
        return max(100, round(price / 10) * 10)

    # ── Persistence ───────────────────────────────────────────────────────────

    def save(self, path: Path | None = None) -> None:
        """Save trained model to disk."""
        if not self.is_trained:
            logger.warning("Cannot save untrained model")
            return

        path = path or PRICE_MODEL_PATH
        path.parent.mkdir(parents=True, exist_ok=True)

        with open(path, "wb") as f:
            pickle.dump({
                "model": self.model,
                "is_trained": self.is_trained,
                "feature_names": self.feature_names,
            }, f)

        logger.info(f"Price model saved to {path}")

    def load(self, path: Path | None = None) -> bool:
        """Load trained model from disk."""
        path = path or PRICE_MODEL_PATH
        if not path.exists():
            logger.debug(f"Model file not found: {path}")
            return False

        try:
            data = load_pickle_verified(str(path))
            self.model = data["model"]
            self.is_trained = data["is_trained"]
            self.feature_names = data["feature_names"]
            logger.info(f"Price model loaded from {path}")
            return True
        except Exception as e:
            logger.error(f"Failed to load model: {e}")
            return False


# ── Singleton ────────────────────────────────────────────────────────────────

_price_model: Optional[PricePredictionModel] = None


def get_price_model() -> PricePredictionModel:
    """Get or create the price prediction model singleton."""
    global _price_model
    if _price_model is None:
        _price_model = PricePredictionModel()
        # Try loading pre-trained model
        _price_model.load()
    return _price_model