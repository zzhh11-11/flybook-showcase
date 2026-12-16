"""
Intelligent flight pricing service (12306-style).

Pricing formula:
  basePrice = distance × 0.45 yuan/km + fixed cost 180
  × season factor   (Spring Festival +40%, Summer +20%, Winter -10%)
  × time factor     (prime time 8-10/17-19 +25%, red-eye -35%)
  × day factor      (weekend +10%, weekday -5%)
  × airline factor   (CA +10%, MU/CZ +5%, 9C -15%)
  × aircraft factor  (A350/B777 +15%, CRJ/E190 -10%)
  × advance factor   (当天 +50%, 15-30天 -15%)
  × availability factor (<10%剩余 +30%, >50%剩余 -10%)
  × competition     (more routes → lower price)
  × demand factor   (ML predicted demand → price elasticity)

Airport coordinates from OpenFlights data (airports.dat).
Distance computed via Haversine formula.
"""

from __future__ import annotations

import math
import random
from datetime import date, time, timedelta
from typing import Optional

from app.utils.timeutil import today_cst


# ── Constants ───────────────────────────────────────────────────────────────

EARTH_RADIUS_KM = 6371.0
RATE_PER_KM = 0.45       # yuan per km
FIXED_COST = 180.0       # yuan base operating cost

# Cabin class multipliers
CABIN_MULTIPLIERS = {
    "economy": 1.0,
    "business": 2.8,
    "first": 5.5,
}

# Airline pricing strategy factors
AIRLINE_FACTORS = {
    # Full-service carriers (brand premium)
    "CA": 1.10,  # 中国国航
    "MU": 1.05,  # 东方航空
    "CZ": 1.05,  # 南方航空
    "HU": 1.03,  # 海南航空
    # Regional carriers
    "FM": 1.02,  # 上海航空
    "ZH": 1.02,  # 深圳航空
    "SC": 1.01,  # 山东航空
    "3U": 1.00,  # 四川航空
    "MF": 1.00,  # 厦门航空
    # Low-cost carriers
    "9C": 0.85,  # 春秋航空 (低成本)
    "HO": 0.90,  # 吉祥航空
    "G5": 0.88,  # 华夏航空
    "KY": 0.92,  # 昆明航空
    "GS": 0.90,  # 天津航空
}

# Aircraft type factors (operating cost & comfort)
AIRCRAFT_FACTORS = {
    # Wide-body (high comfort, higher cost)
    "A350": 1.15, "A359": 1.15, "A35K": 1.18,
    "A330": 1.12, "A332": 1.12, "A333": 1.12,
    "B777": 1.15, "B77W": 1.15, "B773": 1.15,
    "B787": 1.13, "B788": 1.13, "B789": 1.13,
    "B747": 1.20,
    # Narrow-body (standard)
    "A320": 1.00, "A320N": 1.02, "A321": 1.02, "A321N": 1.03,
    "B737": 1.00, "B738": 1.00, "B739": 1.01, "B737M": 1.02,
    # Regional jets (lower cost)
    "CRJ": 0.90, "CR9": 0.90, "CRJ2": 0.88,
    "E190": 0.90, "E195": 0.92,
    "ARJ21": 0.88,
}


# ═══════════════════════════════════════════════════════════════════════════════
# Airport Data
# ═══════════════════════════════════════════════════════════════════════════════

class Airport:
    """Lightweight airport with coordinates."""
    __slots__ = ("code", "lat", "lng")

    def __init__(self, code: str, lat: float, lng: float):
        self.code = code
        self.lat = lat
        self.lng = lng


def load_airports(airports_dat_path: str) -> dict[str, Airport]:
    """Load airport coordinates from OpenFlights airports.dat."""
    airports: dict[str, Airport] = {}
    with open(airports_dat_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            parts = line.split(",")
            if len(parts) < 9:
                continue
            code = parts[4].strip('"').upper()
            try:
                lat = float(parts[6])
                lng = float(parts[7])
            except (ValueError, IndexError):
                continue
            if len(code) == 3:  # IATA code
                airports[code] = Airport(code, lat, lng)
    return airports


# ═══════════════════════════════════════════════════════════════════════════════
# Haversine Distance
# ═══════════════════════════════════════════════════════════════════════════════

def haversine_km(lat1: float, lng1: float, lat2: float, lng2: float) -> float:
    """Great-circle distance between two lat/lng points in km."""
    dlat = math.radians(lat2 - lat1)
    dlng = math.radians(lng2 - lng1)
    a = (math.sin(dlat / 2) ** 2 +
         math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) *
         math.sin(dlng / 2) ** 2)
    c = 2 * math.atan2(math.sqrt(a), math.sqrt(1 - a))
    return EARTH_RADIUS_KM * c


# ═══════════════════════════════════════════════════════════════════════════════
# Pricing Engine
# ═══════════════════════════════════════════════════════════════════════════════

class PricingEngine:
    """Intelligent flight pricing with distance + season + time + airline + aircraft + advance + availability + demand."""

    def __init__(self, airports_dat_path: str | None = None):
        if airports_dat_path is None:
            import os
            # Try multiple paths
            for path in [
                os.environ.get("AIRPORTS_DAT_PATH", ""),
                "data/airports.dat",
                "openflights_raw/airports.dat",
                "/app/data/airports.dat",
            ]:
                if path and os.path.exists(path):
                    airports_dat_path = path
                    break
            if airports_dat_path is None:
                # Fallback to empty airports
                self._airports = {}
                self._demand_service = None
                return
        self._airports = load_airports(airports_dat_path)
        self._demand_service = None  # lazy-loaded DemandForecastService

    # ── Public API ───────────────────────────────────────────────────────

    def calculate_price(
        self,
        dep_code: str,
        arr_code: str,
        dep_time: time | str = "12:00",
        flight_date: date | str | None = None,
        cabin: str = "economy",
        airline_code: str | None = None,
        aircraft_type: str | None = None,
        booking_date: date | str | None = None,
        remaining_seats: int | None = None,
        total_seats: int = 180,
    ) -> int:
        """Calculate ticket price in yuan for a route on a specific date.

        Args:
            dep_code: Departure airport IATA code (e.g. "PEK")
            arr_code: Arrival airport IATA code
            dep_time: Departure time (HH:MM)
            flight_date: Flight date (defaults to today + 7 days)
            cabin: Cabin class ("economy", "business", "first")
            airline_code: Airline IATA code (e.g. "CA", "MU", "9C")
            aircraft_type: Aircraft type (e.g. "A320", "B738", "A350")
            booking_date: Date of booking (for advance discount)
            remaining_seats: Number of remaining seats (for availability pricing)
            total_seats: Total seats on the flight

        Returns:
            Price in yuan, rounded to nearest 10.
        """
        if isinstance(dep_time, str):
            dep_time = time.fromisoformat(dep_time)
        if flight_date is None:
            flight_date = today_cst() + timedelta(days=7)
        elif isinstance(flight_date, str):
            flight_date = date.fromisoformat(flight_date)
        if booking_date is None:
            booking_date = today_cst()
        elif isinstance(booking_date, str):
            booking_date = date.fromisoformat(booking_date)

        multiplier = CABIN_MULTIPLIERS.get(cabin, 1.0)

        # 1. Base price from distance
        distance = self._get_distance(dep_code, arr_code)
        base = distance * RATE_PER_KM + FIXED_COST

        # 2. Season factor
        season = self._season_factor(flight_date)

        # 3. Time-of-day factor
        time_f = self._time_factor(dep_time)

        # 4. Day-of-week factor
        day_f = self._day_factor(flight_date)

        # 5. Airline factor (new)
        airline_f = self._airline_factor(airline_code)

        # 6. Aircraft factor (new)
        aircraft_f = self._aircraft_factor(aircraft_type)

        # 7. Advance booking factor (new)
        advance_f = self._advance_factor(booking_date, flight_date)

        # 8. Seat availability factor (new)
        availability_f = self._availability_factor(remaining_seats, total_seats)

        # 9. Demand factor (from ML if available)
        demand_f = self._demand_factor(dep_code, arr_code, flight_date)

        # 10. Random jitter (±3%)
        jitter = 1.0 + (random.random() - 0.5) * 0.06

        price = base * season * time_f * day_f * airline_f * aircraft_f * advance_f * availability_f * demand_f * multiplier * jitter

        return max(100, round(price / 10) * 10)  # min 100 yuan, round to 10

    def batch_prices(
        self,
        route_pairs: list[tuple[str, str, str, str]],
    ) -> list[dict]:
        """Calculate prices for multiple routes in one call.

        Args:
            route_pairs: List of (dep_code, arr_code, date, time) tuples.

        Returns:
            List of dicts with route, date, and prices for all cabin classes.
        """
        results = []
        for dep, arr, d, t in route_pairs:
            prices = {}
            for cabin in ("economy", "business", "first"):
                prices[cabin] = self.calculate_price(dep, arr, t, d, cabin)
            results.append({
                "route": f"{dep}-{arr}",
                "date": d,
                "prices": prices,
            })
        return results

    # ── Sub-factors ───────────────────────────────────────────────────────

    def _get_distance(self, dep_code: str, arr_code: str) -> float:
        dep = self._airports.get(dep_code.upper())
        arr = self._airports.get(arr_code.upper())
        if dep and arr:
            return haversine_km(dep.lat, dep.lng, arr.lat, arr.lng)
        return 1200.0  # fallback for unknown airports

    @staticmethod
    def _season_factor(d: date) -> float:
        m, day = d.month, d.day
        # Spring Festival (late Jan ~ mid Feb)
        if (m == 1 and day >= 15) or (m == 2 and day <= 20):
            return 1.40
        # Summer peak
        if m in (7, 8):
            return 1.20
        # National Day
        if m == 10 and day <= 7:
            return 1.30
        # May Day
        if m == 5 and day <= 5:
            return 1.25
        # Winter low
        if m in (11, 12, 1, 2):
            return 0.90
        return 1.0

    @staticmethod
    def _time_factor(t: time) -> float:
        h = t.hour
        if 8 <= h < 10 or 17 <= h < 19:
            return 1.25  # prime time
        if h >= 23 or h < 6:
            return 0.65  # red-eye
        if 6 <= h < 8:
            return 1.10  # early morning
        if h >= 19:
            return 0.85  # late evening
        return 1.0

    @staticmethod
    def _day_factor(d: date) -> float:
        wd = d.weekday()  # 0=Mon, 6=Sun
        if wd in (4, 6):  # Fri, Sun
            return 1.15
        if wd == 5:  # Sat
            return 1.05
        if wd in (1, 2):  # Tue, Wed
            return 0.95
        return 1.0

    def _demand_factor(self, dep_code: str, arr_code: str, d: date) -> float:
        """Query ML demand prediction and adjust price by demand elasticity."""
        route = f"{dep_code.upper()}-{arr_code.upper()}"
        try:
            forecast = self._get_forecast_service()
            if forecast:
                result = forecast.predict_demand(route, d, d)
                if result and len(result) > 0:
                    demand = result[0].get("yhat", 0)
                    if demand > 200:
                        return 1.20  # high demand → 20% surcharge
                    elif demand > 100:
                        return 1.10
                    elif demand < 30:
                        return 0.90  # low demand → 10% discount
        except Exception:
            pass
        return 1.0

    @staticmethod
    def _airline_factor(airline_code: str | None) -> float:
        """Airline pricing strategy factor.

        Full-service carriers charge premium; low-cost carriers offer discounts.
        """
        if airline_code is None:
            return 1.0
        return AIRLINE_FACTORS.get(airline_code.upper(), 1.0)

    @staticmethod
    def _aircraft_factor(aircraft_type: str | None) -> float:
        """Aircraft operating cost factor.

        Wide-body jets (A350/B777) have higher comfort and cost.
        Regional jets (CRJ/E190) have lower operating cost.
        """
        if aircraft_type is None:
            return 1.0
        # Match partial codes (e.g., "A320N" matches "A320")
        code = aircraft_type.upper()
        if code in AIRCRAFT_FACTORS:
            return AIRCRAFT_FACTORS[code]
        # Try matching prefix
        for prefix in ("A35", "A33", "A32", "A321", "B77", "B78", "B73", "B74", "CRJ", "CR9", "E19", "ARJ"):
            if code.startswith(prefix):
                for k, v in AIRCRAFT_FACTORS.items():
                    if k.startswith(prefix):
                        return v
        return 1.0

    @staticmethod
    def _advance_factor(booking_date: date, flight_date: date) -> float:
        """Advance booking discount factor.

        Earlier booking = lower price (airline industry standard).
        """
        days_before = (flight_date - booking_date).days
        if days_before <= 0:
            return 1.50  # last-minute booking: +50%
        elif days_before <= 3:
            return 1.30  # 1-3 days: +30%
        elif days_before <= 7:
            return 1.15  # 4-7 days: +15%
        elif days_before <= 14:
            return 1.00  # 8-14 days: baseline
        elif days_before <= 30:
            return 0.85  # 15-30 days: -15%
        else:
            return 0.75  # 30+ days: -25%

    @staticmethod
    def _availability_factor(remaining_seats: int | None, total_seats: int) -> float:
        """Seat availability pricing factor.

        Fewer remaining seats = higher price (dynamic pricing).
        """
        if remaining_seats is None:
            return 1.0
        if total_seats <= 0:
            return 1.0
        pct = remaining_seats / total_seats
        if pct < 0.10:
            return 1.30  # <10% remaining: +30%
        elif pct < 0.30:
            return 1.15  # 10-30%: +15%
        elif pct < 0.50:
            return 1.00  # 30-50%: baseline
        else:
            return 0.90  # >50%: -10%

    def _get_forecast_service(self):
        """Lazy-load the DemandForecastService (avoid circular import)."""
        if self._demand_service is not None:
            return self._demand_service
        try:
            from app.services.demand_forecast import DemandForecastService
            self._demand_service = DemandForecastService(
                route_master_path="data/route_master.csv"
            )
            # Try loading pre-trained models
            try:
                self._demand_service.load_models()
            except Exception:
                pass
            return self._demand_service
        except Exception:
            return None


# ── Singleton ────────────────────────────────────────────────────────────────

_pricing_engine: Optional[PricingEngine] = None


def get_pricing_engine() -> PricingEngine:
    global _pricing_engine
    if _pricing_engine is None:
        _pricing_engine = PricingEngine()
    return _pricing_engine
