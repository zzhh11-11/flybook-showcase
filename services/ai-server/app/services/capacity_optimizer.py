"""
Capacity Optimizer — ILP-based flight capacity optimization with GA fallback.

Phase 3 Step 2 (Agent B): Consumes demand forecasts from Agent A
(DemandForecastService) and produces optimal flight schedules using:

1. Integer Linear Programming (PuLP CBC) for <=1000 variables
2. Genetic Algorithm for larger problems (>1000 variables)
3. Greedy heuristic for timeout scenarios (>30s)

Architecture
------------
Route data is keyed by ``(dep_iata, arr_iata)`` tuples serialised as
``"PEK-CAN"``.  Demand forecasts are arrays of daily passenger counts.
The optimizer selects how many flights to operate per route per day.

Decision variables (ILP)
    x[r,d]  — integer flights on route r on day d  (0..8)
    s[r,d]  — passengers served on route r on day d (continuous)

Objective
    Maximise  sum(s[r,d] * price[r]) - sum(x[r,d] * cost[r])

Constraints
    - s[r,d] <= demand[r,d]                 (demand cap)
    - s[r,d] <= x[r,d] * seats_per_flight   (capacity cap)
    - s[r,d] >= 0.60 * seats * x[r,d]       (min load factor)
    - x[r,d] in {0, 1, ..., 8}             (slot limit)
    - sum(x[r,d] * block_time[r]) <= fleet_capacity  (fleet hours)
"""

from __future__ import annotations

import logging
import time
from collections import defaultdict
from copy import deepcopy
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any

import numpy as np
import pandas as pd

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

# Default fleet: 50 aircraft * 10 h/day = 500 h = 30 000 min
DEFAULT_FLEET_DAILY_MINUTES: int = 30_000

# Default aircraft seat capacity (A320 / B737 class)
DEFAULT_SEATS_PER_FLIGHT: int = 180

# Turnaround time between flights (domestic)
DEFAULT_TURNAROUND_MINUTES: int = 45

# Minimum load factor before a flight is cancelled
DEFAULT_MIN_LOAD_FACTOR: float = 0.60

# Maximum daily flights per route (airport slot constraint)
MAX_FLIGHTS_PER_ROUTE_PER_DAY: int = 8

# ILP variable count threshold — switch to GA above this
ILP_MAX_VARIABLES: int = 1000

# Optimization timeout in seconds
OPTIMIZATION_TIMEOUT: float = 30.0

# GA defaults
GA_POPULATION: int = 100
GA_GENERATIONS: int = 200
GA_CROSSOVER_RATE: float = 0.8
GA_MUTATION_RATE: float = 0.1

# Operating hours: flights depart between these minutes (06:00 .. 22:00)
DEPARTURE_WINDOW_START: int = 360   # 06:00 in minutes
DEPARTURE_WINDOW_END: int = 1320    # 22:00 in minutes


# ---------------------------------------------------------------------------
# Data structures
# ---------------------------------------------------------------------------

@dataclass
class RouteInfo:
    """Static information about a route used by the optimizer."""

    dep: str
    arr: str
    duration_minutes: int
    avg_ticket_price_cny: float
    operating_cost_per_flight_cny: float
    departure_templates: list[str] = field(default_factory=list)
    airlines: list[str] = field(default_factory=list)
    seat_capacity: int = DEFAULT_SEATS_PER_FLIGHT

    @property
    def block_time_minutes(self) -> int:
        """Gate-to-gate time including turnaround."""
        return self.duration_minutes + DEFAULT_TURNAROUND_MINUTES

    @property
    def route_key(self) -> str:
        return f"{self.dep}-{self.arr}"


@dataclass
class FlightInstance:
    """A concrete flight in the generated schedule."""

    flight_no: str
    airline: str
    dep_iata: str
    arr_iata: str
    departure_time: str   # HH:MM
    arrival_time: str     # HH:MM
    flight_date: str      # YYYY-MM-DD
    duration_minutes: int
    economy_price_cny: float


@dataclass
class OptimizationPlan:
    """Result of a single optimization run."""

    plan: dict[str, list[int]]          # route_key -> [flights_day1, ...]
    total_revenue: float
    total_cost: float
    profit: float
    total_flights: int
    total_passengers: float
    avg_load_factor: float
    solver_used: str
    solve_time_seconds: float
    num_days: int
    num_routes: int


# ---------------------------------------------------------------------------
# CapacityOptimizer
# ---------------------------------------------------------------------------

class CapacityOptimizer:
    """Optimise flight capacity given demand forecasts.

    Typical usage::

        opt = CapacityOptimizer(fleet_size=50)
        opt.load_routes_from_csv("route_master.csv")

        # Get demand from Agent A
        from app.services.demand_forecast import DemandForecastService
        forecast = DemandForecastService()
        demand = forecast.predict_all(routes, start_date, end_date)

        plan = opt.optimize(demand)
        flights = opt.generate_flight_schedule(plan)
    """

    def __init__(
        self,
        fleet_size: int = 50,
        daily_hours_per_aircraft: float = 10.0,
        seats_per_flight: int = DEFAULT_SEATS_PER_FLIGHT,
        min_load_factor: float = DEFAULT_MIN_LOAD_FACTOR,
        turnaround_minutes: int = DEFAULT_TURNAROUND_MINUTES,
        random_seed: int = 42,
    ) -> None:
        self.fleet_size = fleet_size
        self.daily_hours_per_aircraft = daily_hours_per_aircraft
        self.seats_per_flight = seats_per_flight
        self.min_load_factor = min_load_factor
        self.turnaround_minutes = turnaround_minutes

        # Derived
        self._fleet_daily_minutes: int = int(
            fleet_size * daily_hours_per_aircraft * 60
        )
        self._min_passengers_per_flight: float = (
            min_load_factor * seats_per_flight
        )

        self._rng = np.random.default_rng(random_seed)

        # Route registry: {route_key: RouteInfo}
        self._routes: dict[str, RouteInfo] = {}
        self._is_loaded: bool = False

    # ------------------------------------------------------------------
    # Route data loading
    # ------------------------------------------------------------------

    @property
    def fleet_daily_minutes(self) -> int:
        return self._fleet_daily_minutes

    def load_routes(
        self,
        routes: list[RouteInfo] | dict[str, RouteInfo],
    ) -> None:
        """Register route information for the optimizer.

        Parameters
        ----------
        routes : list[RouteInfo] or dict[str, RouteInfo]
            Route definitions.  When a list is given, route keys are
            derived from ``route.route_key``.
        """
        if isinstance(routes, list):
            self._routes = {r.route_key: r for r in routes}
        else:
            self._routes = dict(routes)
        self._is_loaded = True
        logger.info(
            "Loaded %d routes into CapacityOptimizer (fleet=%d aircraft, %d min/day)",
            len(self._routes), self.fleet_size, self._fleet_daily_minutes,
        )

    def load_routes_from_csv(self, csv_path: str | Path) -> None:
        """Load route data from a structured CSV.

        The CSV must contain columns: ``dep, arr, duration_minutes,
        avg_ticket_price, operating_cost_per_flight``.

        Optional columns: ``departure_templates`` (semicolon-separated
        HH:MM strings), ``airlines`` (semicolon-separated IATA codes),
        ``seat_capacity``.
        """
        csv_path = Path(csv_path)
        encodings = ["utf-8", "utf-8-sig", "gbk", "gb18030", "latin-1"]
        df: pd.DataFrame | None = None

        for enc in encodings:
            try:
                df = pd.read_csv(csv_path, encoding=enc)
                break
            except (UnicodeDecodeError, UnicodeError):
                continue

        if df is None:
            raise ValueError(f"Failed to read CSV: {csv_path}")

        df.columns = [c.strip() for c in df.columns]

        required = {"dep", "arr", "duration_minutes", "avg_ticket_price",
                     "operating_cost_per_flight"}
        missing = required - set(df.columns)
        if missing:
            raise ValueError(f"CSV missing required columns: {missing}")

        routes: dict[str, RouteInfo] = {}
        for _, row in df.iterrows():
            dep = str(row["dep"]).strip().upper()
            arr = str(row["arr"]).strip().upper()

            # Parse templates
            templates: list[str] = []
            if "departure_templates" in df.columns:
                raw = row.get("departure_templates", "")
                if pd.notna(raw) and str(raw).strip():
                    templates = [t.strip() for t in str(raw).split(";")]

            # Parse airlines
            airlines: list[str] = []
            if "airlines" in df.columns:
                raw = row.get("airlines", "")
                if pd.notna(raw) and str(raw).strip():
                    airlines = [a.strip().upper() for a in str(raw).split(";")]

            seat_cap = DEFAULT_SEATS_PER_FLIGHT
            if "seat_capacity" in df.columns:
                raw = row.get("seat_capacity", seat_cap)
                if pd.notna(raw):
                    seat_cap = int(raw)

            ri = RouteInfo(
                dep=dep,
                arr=arr,
                duration_minutes=int(row["duration_minutes"]),
                avg_ticket_price_cny=float(row["avg_ticket_price"]),
                operating_cost_per_flight_cny=float(row["operating_cost_per_flight"]),
                departure_templates=templates,
                airlines=airlines,
                seat_capacity=seat_cap,
            )
            routes[ri.route_key] = ri

        self.load_routes(routes)
        logger.info("Loaded %d routes from %s", len(routes), csv_path.name)

    @staticmethod
    def build_synthetic_routes(
        route_csv_path: str | Path,
        avg_price: float = 1200.0,
        cost_per_hour: float = 25000.0,
    ) -> dict[str, RouteInfo]:
        """Build route info from the basic OpenFlights routes_cn.csv.

        The routes_cn.csv has columns: airline, from_iata, to_iata,
        duration_minutes.  Because multiple airlines may serve the same
        route, this method aggregates to unique origin-destination pairs,
        using the median duration and collecting all airline codes.

        Parameters
        ----------
        route_csv_path : Path
            Path to routes_cn.csv.
        avg_price : float
            Default average ticket price for routes without custom pricing.
        cost_per_hour : float
            Operating cost per flight-hour in CNY.

        Returns
        -------
        dict[str, RouteInfo]
        """
        csv_path = Path(route_csv_path)
        df = pd.read_csv(csv_path)

        # Normalise column names
        df.columns = [c.strip().lower() for c in df.columns]
        col_map = {
            "from_iata": "from_iata",
            "to_iata": "to_iata",
            "duration_minutes": "duration_minutes",
            "airline": "airline",
        }

        routes: dict[str, RouteInfo] = {}
        grouped = df.groupby(["from_iata", "to_iata"])

        for (dep, arr), group in grouped:
            dep = str(dep).strip().upper()
            arr = str(arr).strip().upper()
            key = f"{dep}-{arr}"

            duration = int(group["duration_minutes"].median())
            airlines = sorted(group["airline"].dropna().unique().tolist())

            # Price heuristic: longer routes cost more
            hours = duration / 60.0
            price = avg_price * (0.6 + 0.4 * hours / 2.5)  # scale by duration

            # Cost: fuel + crew + maintenance + airport fees
            op_cost = cost_per_hour * hours * 0.8  # ~80% of hourly cost

            if key not in routes:
                routes[key] = RouteInfo(
                    dep=dep,
                    arr=arr,
                    duration_minutes=duration,
                    avg_ticket_price_cny=round(price, 2),
                    operating_cost_per_flight_cny=round(op_cost, 2),
                    departure_templates=[],
                    airlines=airlines,
                )
            else:
                # Merge airlines
                existing = routes[key]
                combined = sorted(set(existing.airlines + airlines))
                existing.airlines = combined

        logger.info(
            "Built %d synthetic routes from %d rows in %s",
            len(routes), len(df), csv_path.name,
        )
        return routes

    def get_route(self, key: str) -> RouteInfo | None:
        """Look up a route by key (e.g. ``"PEK-CAN"``)."""
        return self._routes.get(key)

    @property
    def routes(self) -> dict[str, RouteInfo]:
        return dict(self._routes)

    # ------------------------------------------------------------------
    # Public: optimize
    # ------------------------------------------------------------------

    def optimize(
        self,
        route_demands: dict[str, list[float]],
        total_fleet_hours: float | None = None,
        extra_constraints: dict[str, Any] | None = None,
    ) -> OptimizationPlan:
        """Run the optimizer, auto-selecting ILP or GA.

        Parameters
        ----------
        route_demands : dict
            Mapping of route_key -> [day1_demand, day2_demand, ...].
            Each day's demand is the predicted passenger count.
        total_fleet_hours : float, optional
            Total fleet daily capacity in hours.  Defaults to
            ``fleet_size * daily_hours_per_aircraft``.
        extra_constraints : dict, optional
            Additional constraints (reserved for future use).

        Returns
        -------
        OptimizationPlan
        """
        if not self._is_loaded:
            raise RuntimeError("No routes loaded. Call load_routes() first.")

        fleet_minutes = (
            int(total_fleet_hours * 60)
            if total_fleet_hours is not None
            else self._fleet_daily_minutes
        )

        # Validate demands
        num_days = self._validate_demands(route_demands)
        num_routes_in_demand = len(route_demands)
        total_vars = num_routes_in_demand * num_days

        logger.info(
            "Optimizing %d routes x %d days = %d variables, fleet=%d min/day",
            num_routes_in_demand, num_days, total_vars, fleet_minutes,
        )

        # Filter to routes that exist in our registry
        filtered_demands = {
            k: v for k, v in route_demands.items() if k in self._routes
        }
        skipped = len(route_demands) - len(filtered_demands)
        if skipped > 0:
            logger.warning(
                "Skipped %d route(s) not in registry (e.g., %s)",
                skipped,
                ", ".join(
                    list(set(route_demands.keys()) - set(self._routes.keys()))[:3]
                ),
            )

        if total_vars <= ILP_MAX_VARIABLES:
            logger.info("Using ILP solver (CBC) — %d variables", total_vars)
            start = time.perf_counter()
            try:
                plan = self.optimize_ilp(
                    filtered_demands, fleet_minutes, extra_constraints,
                )
                solve_time = time.perf_counter() - start
                if solve_time > OPTIMIZATION_TIMEOUT:
                    logger.warning(
                        "ILP exceeded %.1fs timeout, falling back to greedy",
                        OPTIMIZATION_TIMEOUT,
                    )
                    plan = self._greedy_heuristic(
                        filtered_demands, fleet_minutes,
                    )
                    plan.solver_used = "greedy (ilp timeout)"
                else:
                    plan.solver_used = "ilp (pulp cbc)"
                plan.solve_time_seconds = time.perf_counter() - start
                return plan
            except Exception as exc:
                logger.warning("ILP failed: %s. Falling back to GA.", exc)
        else:
            logger.info(
                "Too many variables (%d > %d), using GA",
                total_vars, ILP_MAX_VARIABLES,
            )

        start = time.perf_counter()
        try:
            plan = self.optimize_genetic(
                filtered_demands, fleet_minutes,
            )
            plan.solver_used = "genetic algorithm"
        except Exception as exc:
            logger.warning("GA failed: %s. Falling back to greedy.", exc)
            plan = self._greedy_heuristic(filtered_demands, fleet_minutes)
            plan.solver_used = "greedy (ga failure)"

        plan.solve_time_seconds = time.perf_counter() - start
        return plan

    # ------------------------------------------------------------------
    # ILP Solver (PuLP)
    # ------------------------------------------------------------------

    def optimize_ilp(
        self,
        route_demands: dict[str, list[float]],
        fleet_daily_minutes: int | None = None,
        extra_constraints: dict[str, Any] | None = None,
    ) -> OptimizationPlan:
        """Solve the capacity allocation problem via Integer Linear Programming.

        Uses PuLP's built-in CBC solver (pure Python, no external dependency).

        Parameters
        ----------
        route_demands : dict
            route_key -> list of daily demand values.
        fleet_daily_minutes : int, optional
            Total fleet minutes available per day.
        extra_constraints : dict, optional
            Reserved.

        Returns
        -------
        OptimizationPlan
        """
        try:
            import pulp
        except ImportError:
            raise ImportError(
                "pulp is required for ILP optimization. "
                "Install with: pip install pulp>=2.8.0"
            )

        fleet_minutes = fleet_daily_minutes or self._fleet_daily_minutes
        route_keys = sorted(route_demands.keys())
        num_days = len(next(iter(route_demands.values())))

        # --- Build the PuLP problem ---
        prob = pulp.LpProblem("FlightCapacityOptimization", pulp.LpMaximize)

        # Decision variables
        x: dict[tuple[str, int], pulp.LpVariable] = {}  # flights per route per day
        s: dict[tuple[str, int], pulp.LpVariable] = {}  # passengers served

        for rk in route_keys:
            for d in range(num_days):
                x[(rk, d)] = pulp.LpVariable(
                    f"x_{rk}_d{d}", lowBound=0, upBound=MAX_FLIGHTS_PER_ROUTE_PER_DAY,
                    cat=pulp.LpInteger,
                )
                s[(rk, d)] = pulp.LpVariable(
                    f"s_{rk}_d{d}", lowBound=0,
                    cat=pulp.LpContinuous,
                )

        # --- Objective ---
        revenue_terms = []
        cost_terms = []
        for rk in route_keys:
            route = self._routes[rk]
            for d in range(num_days):
                revenue_terms.append(s[(rk, d)] * route.avg_ticket_price_cny)
                cost_terms.append(x[(rk, d)] * route.operating_cost_per_flight_cny)

        prob += pulp.lpSum(revenue_terms) - pulp.lpSum(cost_terms), "TotalProfit"

        # --- Constraints ---
        # (1) Demand cap: s[r,d] <= demand[r,d]
        for rk in route_keys:
            demands = route_demands[rk]
            for d in range(num_days):
                prob += s[(rk, d)] <= demands[d], f"demand_{rk}_d{d}"

        # (2) Capacity cap: s[r,d] <= x[r,d] * seats
        for rk in route_keys:
            route = self._routes[rk]
            seats = route.seat_capacity
            for d in range(num_days):
                prob += (
                    s[(rk, d)] <= x[(rk, d)] * seats,
                    f"capacity_{rk}_d{d}",
                )

        # (3) Minimum load factor: s[r,d] >= min_load * seats * x[r,d]
        min_pax = self._min_passengers_per_flight
        for rk in route_keys:
            route = self._routes[rk]
            seats = route.seat_capacity
            route_min_pax = self.min_load_factor * seats
            for d in range(num_days):
                prob += (
                    s[(rk, d)] >= route_min_pax * x[(rk, d)],
                    f"minload_{rk}_d{d}",
                )

        # (4) Fleet hours PER DAY: sum(x[r,d] * block_time[r]) <= fleet_capacity
        for d in range(num_days):
            fleet_terms = []
            for rk in route_keys:
                route = self._routes[rk]
                fleet_terms.append(x[(rk, d)] * route.block_time_minutes)
            prob += (
                pulp.lpSum(fleet_terms) <= fleet_minutes,
                f"FleetCapacity_d{d}",
            )

        # --- Solve ---
        solver = pulp.PULP_CBC_CMD(
            msg=False,
            timeLimit=OPTIMIZATION_TIMEOUT,
            gapRel=0.02,  # 2% optimality gap tolerance
        )
        prob.solve(solver)

        status = pulp.LpStatus[prob.status]
        logger.info("ILP solver status: %s", status)

        if prob.status not in (pulp.LpStatusOptimal, pulp.LpStatusNotSolved):
            # Try to use whatever solution we have
            if prob.status == pulp.LpStatusInfeasible:
                raise ValueError("ILP problem is infeasible — check constraints")

        # --- Extract solution ---
        plan_dict: dict[str, list[int]] = {}
        total_passengers = 0.0
        total_flights = 0
        total_revenue = 0.0
        total_cost = 0.0

        for rk in route_keys:
            route = self._routes[rk]
            flights_per_day = []
            for d in range(num_days):
                n_flights = max(0, int(round(pulp.value(x[(rk, d)]) or 0)))
                pax = max(0.0, pulp.value(s[(rk, d)]) or 0.0)
                flights_per_day.append(n_flights)
                total_flights += n_flights
                total_passengers += pax
                total_revenue += pax * route.avg_ticket_price_cny
                total_cost += n_flights * route.operating_cost_per_flight_cny
            plan_dict[rk] = flights_per_day

        profit = total_revenue - total_cost
        max_possible_pax = total_flights * self.seats_per_flight
        avg_lf = (total_passengers / max_possible_pax) if max_possible_pax > 0 else 0.0

        return OptimizationPlan(
            plan=plan_dict,
            total_revenue=round(total_revenue, 2),
            total_cost=round(total_cost, 2),
            profit=round(profit, 2),
            total_flights=total_flights,
            total_passengers=round(total_passengers, 2),
            avg_load_factor=round(avg_lf, 4),
            solver_used="ilp (pulp cbc)",
            solve_time_seconds=0.0,
            num_days=num_days,
            num_routes=len(route_keys),
        )

    # ------------------------------------------------------------------
    # Genetic Algorithm (fallback)
    # ------------------------------------------------------------------

    def optimize_genetic(
        self,
        route_demands: dict[str, list[float]],
        fleet_daily_minutes: int | None = None,
        population_size: int = GA_POPULATION,
        generations: int = GA_GENERATIONS,
        crossover_rate: float = GA_CROSSOVER_RATE,
        mutation_rate: float = GA_MUTATION_RATE,
    ) -> OptimizationPlan:
        """Genetic algorithm for large-scale capacity optimization.

        Chromosome representation: concatenated integer array of shape
        (num_routes * num_days,), each gene in [0, 8].

        Parameters
        ----------
        route_demands : dict
            route_key -> list of daily demand values.
        fleet_daily_minutes : int, optional
        population_size : int
        generations : int
        crossover_rate : float
        mutation_rate : float

        Returns
        -------
        OptimizationPlan
        """
        fleet_minutes = fleet_daily_minutes or self._fleet_daily_minutes
        route_keys = sorted(route_demands.keys())
        num_routes = len(route_keys)
        num_days = len(next(iter(route_demands.values())))
        genome_length = num_routes * num_days

        # Precompute route data arrays for vectorised fitness
        demands_flat = np.array(
            [route_demands[rk][d] for rk in route_keys for d in range(num_days)],
            dtype=np.float64,
        )
        seats_arr = np.array(
            [self._routes[rk].seat_capacity for rk in route_keys for _ in range(num_days)],
            dtype=np.float64,
        )
        price_arr = np.array(
            [self._routes[rk].avg_ticket_price_cny for rk in route_keys for _ in range(num_days)],
            dtype=np.float64,
        )
        cost_arr = np.array(
            [self._routes[rk].operating_cost_per_flight_cny for rk in route_keys for _ in range(num_days)],
            dtype=np.float64,
        )
        block_time_arr = np.array(
            [self._routes[rk].block_time_minutes for rk in route_keys for _ in range(num_days)],
            dtype=np.float64,
        )
        min_pax_arr = seats_arr * self.min_load_factor

        # Route efficiency: profit per minute (for repair prioritisation)
        route_efficiency = np.array([
            (price_arr[idx] - cost_arr[idx]) / max(block_time_arr[idx], 1)
            for idx in range(genome_length)
        ], dtype=np.float64)

        def _fitness_vectorized(chromosomes: np.ndarray) -> np.ndarray:
            """Vectorised fitness for a population matrix (pop_size x genome_len)."""
            pop_size = chromosomes.shape[0]
            x = chromosomes.astype(np.float64)

            capacity = x * seats_arr
            served = np.minimum(demands_flat, capacity)

            min_required = min_pax_arr * x
            mask_fly = x > 0
            violations = np.maximum(0.0, min_required - served) * mask_fly

            revenue = served * price_arr
            cost = x * cost_arr
            profit = revenue.sum(axis=1) - cost.sum(axis=1)

            # Fleet constraint per day
            x_reshaped = x.reshape(pop_size, num_routes, num_days)
            bt_reshaped = block_time_arr.reshape(num_routes, num_days)
            fleet_per_day = (x_reshaped * bt_reshaped).sum(axis=1)
            fleet_violation = np.maximum(0.0, fleet_per_day - fleet_minutes).sum(axis=1)

            penalty_factor = 100000.0
            total_penalty = (
                violations.sum(axis=1) * penalty_factor
                + fleet_violation * penalty_factor * 10
            )

            return profit - total_penalty

        def _repair_fleet(
            chromosomes: np.ndarray,
        ) -> np.ndarray:
            """Repair infeasible chromosomes by reducing flights on the least
            efficient routes until per-day fleet capacity is satisfied."""
            x = chromosomes.astype(np.int32).copy()
            # Reshape to (pop_size, num_routes, num_days)
            x_3d = x.reshape(x.shape[0], num_routes, num_days)
            bt_2d = block_time_arr.reshape(num_routes, num_days)
            eff_2d = route_efficiency.reshape(num_routes, num_days)

            for i in range(x.shape[0]):
                for d in range(num_days):
                    day_usage = int((x_3d[i, :, d] * bt_2d[:, d]).sum())
                    while day_usage > fleet_minutes:
                        # Find routes with flights on this day, sorted by
                        # efficiency (least efficient first to reduce)
                        candidates = np.where(x_3d[i, :, d] > 0)[0]
                        if len(candidates) == 0:
                            break
                        # Pick the least efficient among a random subset
                        subset = self._rng.choice(
                            candidates,
                            size=min(10, len(candidates)),
                            replace=False,
                        )
                        eff_subset = eff_2d[subset, d]
                        worst = subset[int(np.argmin(eff_subset))]
                        x_3d[i, worst, d] -= 1
                        day_usage -= int(bt_2d[worst, d])
            return x

        # --- Initialise population ---
        population = np.zeros((population_size, genome_length), dtype=np.int32)
        for i in range(population_size):
            # Conservative initialisation: ~50% of demand justifiable capacity
            for g in range(genome_length):
                demand = demands_flat[g]
                seats = seats_arr[g]
                max_flights_demand = int(demand / (seats * self.min_load_factor))
                n = min(max_flights_demand // 2, MAX_FLIGHTS_PER_ROUTE_PER_DAY)
                # Jitter
                if n > 0 and self._rng.random() < 0.3:
                    n = max(0, min(n + self._rng.choice([-1, 1]), MAX_FLIGHTS_PER_ROUTE_PER_DAY))
                population[i, g] = n

        # Repair initial population
        population = _repair_fleet(population)

        # Initial fitness
        fitness = _fitness_vectorized(population)
        best_idx = int(np.argmax(fitness))
        best_chromosome = population[best_idx].copy()
        best_fitness = float(fitness[best_idx])

        # --- Evolution loop ---
        elite_count = max(2, population_size // 20)  # 5% elitism

        for gen in range(generations):
            new_population = np.zeros_like(population)

            # Elitism — keep best individuals
            elite_indices = np.argsort(fitness)[-elite_count:]
            new_population[:elite_count] = population[elite_indices]

            # Fill rest with crossover + mutation
            for i in range(elite_count, population_size):
                # Tournament selection (size 3)
                t1 = self._rng.integers(0, population_size)
                t2 = self._rng.integers(0, population_size)
                t3 = self._rng.integers(0, population_size)
                parent1_idx = t1 if fitness[t1] >= fitness[t2] else t2
                parent1_idx = parent1_idx if fitness[parent1_idx] >= fitness[t3] else t3

                t1 = self._rng.integers(0, population_size)
                t2 = self._rng.integers(0, population_size)
                t3 = self._rng.integers(0, population_size)
                parent2_idx = t1 if fitness[t1] >= fitness[t2] else t2
                parent2_idx = parent2_idx if fitness[parent2_idx] >= fitness[t3] else t3

                # Uniform crossover
                if self._rng.random() < crossover_rate:
                    mask = self._rng.random(genome_length) < 0.5
                    child = np.where(mask, population[parent1_idx], population[parent2_idx])
                else:
                    child = population[parent1_idx].copy()

                # Mutation
                if self._rng.random() < mutation_rate:
                    # Mutate 1-3 random genes
                    n_mutations = self._rng.integers(1, 4)
                    for _ in range(n_mutations):
                        g_idx = self._rng.integers(0, genome_length)
                        delta = self._rng.choice([-2, -1, 1, 2])
                        new_val = child[g_idx] + delta
                        child[g_idx] = max(0, min(MAX_FLIGHTS_PER_ROUTE_PER_DAY, new_val))

                new_population[i] = child

            population = _repair_fleet(new_population)
            fitness = _fitness_vectorized(population)

            current_best_idx = int(np.argmax(fitness))
            current_best_fitness = float(fitness[current_best_idx])
            if current_best_fitness > best_fitness:
                best_fitness = current_best_fitness
                best_chromosome = population[current_best_idx].copy()

            if (gen + 1) % 50 == 0:
                logger.debug(
                    "GA gen %d/%d: best fitness=%.0f, avg=%.0f",
                    gen + 1, generations, best_fitness, float(np.mean(fitness)),
                )

        # --- Decode best chromosome ---
        plan_dict: dict[str, list[int]] = {}
        total_flights = 0
        total_passengers = 0.0
        total_revenue = 0.0
        total_cost = 0.0

        for idx, rk in enumerate(route_keys):
            route = self._routes[rk]
            flights_per_day = []
            for d in range(num_days):
                g = idx * num_days + d
                n_flights = int(best_chromosome[g])
                flights_per_day.append(n_flights)
                total_flights += n_flights

                # Compute served passengers
                demand = route_demands[rk][d]
                capacity = n_flights * route.seat_capacity
                served = min(demand, capacity)
                if n_flights > 0:
                    served = max(served, route.seat_capacity * self.min_load_factor)
                total_passengers += served
                total_revenue += served * route.avg_ticket_price_cny
                total_cost += n_flights * route.operating_cost_per_flight_cny
            plan_dict[rk] = flights_per_day

        profit = total_revenue - total_cost
        max_pax = total_flights * self.seats_per_flight
        avg_lf = total_passengers / max_pax if max_pax > 0 else 0.0

        logger.info(
            "GA complete: %d flights, revenue=%.0f, cost=%.0f, profit=%.0f",
            total_flights, total_revenue, total_cost, profit,
        )

        return OptimizationPlan(
            plan=plan_dict,
            total_revenue=round(total_revenue, 2),
            total_cost=round(total_cost, 2),
            profit=round(profit, 2),
            total_flights=total_flights,
            total_passengers=round(total_passengers, 2),
            avg_load_factor=round(avg_lf, 4),
            solver_used="genetic algorithm",
            solve_time_seconds=0.0,
            num_days=num_days,
            num_routes=num_routes,
        )

    # ------------------------------------------------------------------
    # Greedy heuristic (timeout / failure fallback)
    # ------------------------------------------------------------------

    def _greedy_heuristic(
        self,
        route_demands: dict[str, list[float]],
        fleet_daily_minutes: int | None = None,
    ) -> OptimizationPlan:
        """Greedy allocation: assign flights to the most profitable routes first.

        Sorts routes by profit-per-flight (revenue per passenger * demand -
        operating cost) and allocates fleet hours until exhausted.
        """
        fleet_minutes = fleet_daily_minutes or self._fleet_daily_minutes
        route_keys = sorted(route_demands.keys())
        num_days = len(next(iter(route_demands.values())))
        num_routes = len(route_keys)

        # Compute per-flight profit for each route
        route_profit: list[tuple[str, float, float]] = []
        for rk in route_keys:
            route = self._routes[rk]
            demand_sum = sum(route_demands[rk])
            # Approximate: profit per flight assuming 75% load factor
            seats = route.seat_capacity
            avg_demand_per_day = demand_sum / max(num_days, 1)
            pax_per_flight = min(seats, avg_demand_per_day)
            profit_per_flight = (
                pax_per_flight * route.avg_ticket_price_cny
                - route.operating_cost_per_flight_cny
            )
            route_profit.append((rk, profit_per_flight, route.block_time_minutes))

        # Sort by profit per minute (efficiency metric)
        route_profit.sort(key=lambda x: x[1] / max(x[2], 1), reverse=True)

        # Allocate per day (fleet capacity is a daily constraint)
        plan_dict: dict[str, list[int]] = {rk: [0] * num_days for rk in route_keys}

        for d in range(num_days):
            remaining_minutes = fleet_minutes

            for rk, _, block_time in route_profit:
                if remaining_minutes < block_time:
                    continue
                route = self._routes[rk]
                demands = route_demands[rk]
                seats = route.seat_capacity
                min_pax = seats * self.min_load_factor

                demand = demands[d]
                # How many flights can we justify?
                max_by_demand = int(demand / min_pax) if min_pax > 0 else 0
                max_by_demand = min(max_by_demand, MAX_FLIGHTS_PER_ROUTE_PER_DAY)

                if max_by_demand <= 0:
                    continue

                # Check fleet hours
                flights_possible = min(
                    max_by_demand,
                    remaining_minutes // block_time,
                )

                if flights_possible > 0:
                    plan_dict[rk][d] = flights_possible
                    remaining_minutes -= flights_possible * block_time

        # Compute totals
        total_flights = 0
        total_passengers = 0.0
        total_revenue = 0.0
        total_cost = 0.0

        for rk in route_keys:
            route = self._routes[rk]
            for d in range(num_days):
                n = plan_dict[rk][d]
                total_flights += n
                served = min(route_demands[rk][d], n * route.seat_capacity)
                total_passengers += served
                total_revenue += served * route.avg_ticket_price_cny
                total_cost += n * route.operating_cost_per_flight_cny

        profit = total_revenue - total_cost
        avg_lf = (
            total_passengers / (total_flights * self.seats_per_flight)
            if total_flights > 0
            else 0.0
        )

        logger.info(
            "Greedy heuristic: %d flights across %d routes, profit=%.0f",
            total_flights, num_routes, profit,
        )

        return OptimizationPlan(
            plan=plan_dict,
            total_revenue=round(total_revenue, 2),
            total_cost=round(total_cost, 2),
            profit=round(profit, 2),
            total_flights=total_flights,
            total_passengers=round(total_passengers, 2),
            avg_load_factor=round(avg_lf, 4),
            solver_used="greedy heuristic",
            solve_time_seconds=0.0,
            num_days=num_days,
            num_routes=num_routes,
        )

    # ------------------------------------------------------------------
    # Flight Schedule Generation
    # ------------------------------------------------------------------

    def generate_flight_schedule(
        self,
        optimized_plan: OptimizationPlan,
        start_date: date | str = "2026-06-15",
        templates: dict[str, list[str]] | None = None,
    ) -> list[FlightInstance]:
        """Convert an optimized plan into a list of concrete flight instances.

        Each ``(route, day, flights)`` triple is expanded into one
        FlightInstance per flight with a departure time drawn from:
        1. Existing templates (from route_master), or
        2. Evenly distributed across 06:00–22:00 if no templates exist.

        Parameters
        ----------
        optimized_plan : OptimizationPlan
            The result of an optimization run.
        start_date : date or str
            First day of the schedule.
        templates : dict, optional
            Mapping route_key -> list of HH:MM departure times.  Falls back
            to ``RouteInfo.departure_templates``.

        Returns
        -------
        list[FlightInstance]
        """
        if isinstance(start_date, str):
            base_date = datetime.strptime(start_date, "%Y-%m-%d").date()
        else:
            base_date = start_date

        templates = templates or {}
        instances: list[FlightInstance] = []

        for rk, flights_per_day in optimized_plan.plan.items():
            route = self._routes.get(rk)
            if route is None:
                logger.warning("Route %s not found in registry, skipping", rk)
                continue

            # Get departure time templates
            dep_times_str = templates.get(
                rk, list(route.departure_templates)
            )

            # Convert string templates to minutes
            dep_times_min: list[int] = []
            for t in dep_times_str:
                minutes = _hhmm_to_minutes(t)
                if minutes is not None:
                    dep_times_min.append(minutes)

            for day_idx, num_flights in enumerate(flights_per_day):
                if num_flights <= 0:
                    continue

                flight_date = base_date + timedelta(days=day_idx)

                # Assign departure times
                times_for_day = self._assign_departure_times(
                    num_flights, dep_times_min,
                )

                for i, dep_min in enumerate(times_for_day):
                    arr_min = dep_min + route.duration_minutes
                    dep_time_str = _minutes_to_hhmm(dep_min)
                    arr_time_str = _minutes_to_hhmm(arr_min)

                    # Flight number: airline prefix + day + index
                    airline = (
                        route.airlines[i % len(route.airlines)]
                        if route.airlines
                        else "CA"
                    )
                    flight_no = _make_flight_no(airline, route.dep, route.arr, day_idx, i)

                    instances.append(FlightInstance(
                        flight_no=flight_no,
                        airline=airline,
                        dep_iata=route.dep,
                        arr_iata=route.arr,
                        departure_time=dep_time_str,
                        arrival_time=arr_time_str,
                        flight_date=flight_date.isoformat(),
                        duration_minutes=route.duration_minutes,
                        economy_price_cny=route.avg_ticket_price_cny,
                    ))

        logger.info(
            "Generated %d flight instances for %d days starting %s",
            len(instances), optimized_plan.num_days, base_date.isoformat(),
        )
        return instances

    def _assign_departure_times(
        self,
        num_flights: int,
        template_times: list[int],
    ) -> list[int]:
        """Assign N departure times using templates first, then even spacing."""
        result: list[int] = []

        # Use existing templates (deduplicated)
        used = set()
        for t in template_times:
            if DEPARTURE_WINDOW_START <= t <= DEPARTURE_WINDOW_END:
                if t not in used:
                    result.append(t)
                    used.add(t)
                if len(result) >= num_flights:
                    break

        # If still need more, distribute evenly in the window
        remaining = num_flights - len(result)
        if remaining > 0:
            window_start = DEPARTURE_WINDOW_START
            window_end = DEPARTURE_WINDOW_END
            available = window_end - window_start

            if remaining == 1:
                # Place in the middle
                result.append(window_start + available // 2)
            else:
                step = available // (remaining + 1)
                for i in range(1, remaining + 1):
                    candidate = window_start + step * i
                    # Avoid duplicates
                    while candidate in used and candidate < window_end:
                        candidate += 10
                    if candidate <= window_end:
                        result.append(candidate)
                        used.add(candidate)

        return sorted(result[:num_flights])

    def generate_flight_dataframe(
        self,
        optimized_plan: OptimizationPlan,
        start_date: date | str = "2026-06-15",
        templates: dict[str, list[str]] | None = None,
    ) -> pd.DataFrame:
        """Like :meth:`generate_flight_schedule` but returns a DataFrame."""
        instances = self.generate_flight_schedule(
            optimized_plan, start_date, templates,
        )
        records = [
            {
                "flight_no": f.flight_no,
                "airline": f.airline,
                "dep_iata": f.dep_iata,
                "arr_iata": f.arr_iata,
                "departure_time": f.departure_time,
                "arrival_time": f.arrival_time,
                "flight_date": f.flight_date,
                "duration_minutes": f.duration_minutes,
                "economy_price_cny": f.economy_price_cny,
            }
            for f in instances
        ]
        return pd.DataFrame(records)

    # ------------------------------------------------------------------
    # Comparison & Analysis
    # ------------------------------------------------------------------

    def compare_plans(
        self,
        historical_plan: OptimizationPlan | dict[str, list[int]],
        optimized_plan: OptimizationPlan | dict[str, list[int]],
    ) -> dict[str, Any]:
        """Compare two flight plans and produce a structured report.

        Parameters
        ----------
        historical_plan : OptimizationPlan or dict
            Baseline plan (e.g., current schedule).
        optimized_plan : OptimizationPlan or dict
            Proposed plan from the optimizer.

        Returns
        -------
        dict
            Comparison report with metrics and per-route analysis.
        """
        # Normalize inputs
        hist = _ensure_optimization_plan(historical_plan, "historical")
        opt = _ensure_optimization_plan(optimized_plan, "optimized")

        # --- Global metrics ---
        def _delta(new: float, old: float) -> float:
            return ((new - old) / old * 100) if old != 0 else 0.0

        metrics = {
            "total_flights": {
                "historical": hist.total_flights,
                "optimized": opt.total_flights,
                "delta_pct": round(_delta(opt.total_flights, hist.total_flights), 2),
            },
            "total_revenue_cny": {
                "historical": round(hist.total_revenue, 2),
                "optimized": round(opt.total_revenue, 2),
                "delta_pct": round(_delta(opt.total_revenue, hist.total_revenue), 2),
            },
            "total_cost_cny": {
                "historical": round(hist.total_cost, 2),
                "optimized": round(opt.total_cost, 2),
                "delta_pct": round(_delta(opt.total_cost, hist.total_cost), 2),
            },
            "profit_cny": {
                "historical": round(hist.profit, 2),
                "optimized": round(opt.profit, 2),
                "delta_pct": round(_delta(opt.profit, hist.profit), 2),
            },
            "avg_load_factor": {
                "historical": round(hist.avg_load_factor, 4),
                "optimized": round(opt.avg_load_factor, 4),
                "delta_pct": round(
                    _delta(opt.avg_load_factor, hist.avg_load_factor), 2
                ),
            },
            "total_passengers": {
                "historical": round(hist.total_passengers, 2),
                "optimized": round(opt.total_passengers, 2),
                "delta_pct": round(
                    _delta(opt.total_passengers, hist.total_passengers), 2
                ),
            },
        }

        # --- Per-route comparison ---
        all_routes = sorted(
            set(list(hist.plan.keys()) + list(opt.plan.keys()))
        )
        route_details: list[dict[str, Any]] = []

        for rk in all_routes:
            hist_flights = sum(hist.plan.get(rk, []))
            opt_flights = sum(opt.plan.get(rk, []))

            if hist_flights == 0 and opt_flights == 0:
                continue

            route_details.append({
                "route": rk,
                "historical_flights": hist_flights,
                "optimized_flights": opt_flights,
                "delta_flights": opt_flights - hist_flights,
                "delta_pct": round(_delta(opt_flights, hist_flights), 2),
            })

        # Sort by absolute delta
        route_details.sort(key=lambda r: abs(r["delta_flights"]), reverse=True)

        # --- Day-level distribution ---
        hist_by_day: list[int] = []
        opt_by_day: list[int] = []

        num_days = max(hist.num_days, opt.num_days)
        for d in range(num_days):
            h_sum = sum(
                hist.plan.get(rk, [0] * num_days)[d]
                if d < len(hist.plan.get(rk, []))
                else 0
                for rk in all_routes
            )
            o_sum = sum(
                opt.plan.get(rk, [0] * num_days)[d]
                if d < len(opt.plan.get(rk, []))
                else 0
                for rk in all_routes
            )
            hist_by_day.append(h_sum)
            opt_by_day.append(o_sum)

        report = {
            "summary": metrics,
            "route_comparison": route_details[:50],  # Top 50 changed routes
            "total_routes_compared": len(route_details),
            "routes_increased": sum(
                1 for r in route_details if r["delta_flights"] > 0
            ),
            "routes_decreased": sum(
                1 for r in route_details if r["delta_flights"] < 0
            ),
            "routes_unchanged": sum(
                1 for r in route_details if r["delta_flights"] == 0
            ),
            "flights_per_day": {
                "historical": hist_by_day,
                "optimized": opt_by_day,
            },
        }

        logger.info(
            "Comparison: %d routes, profit delta=%.1f%%, flights delta=%.1f%%",
            len(route_details),
            metrics["profit_cny"]["delta_pct"],
            metrics["total_flights"]["delta_pct"],
        )

        return report

    def compare_plans_summary_text(self, comparison: dict[str, Any]) -> str:
        """Render a comparison report as a human-readable text block."""
        s = comparison["summary"]
        lines = [
            "=" * 64,
            "  FLIGHT PLAN COMPARISON REPORT",
            "=" * 64,
            "",
            f"  {'Metric':<28} {'Historical':>14} {'Optimized':>14} {'Delta %':>10}",
            f"  {'-'*28} {'-'*14} {'-'*14} {'-'*10}",
            f"  {'Total Flights':<28} {s['total_flights']['historical']:>14} "
            f"{s['total_flights']['optimized']:>14} {s['total_flights']['delta_pct']:>9.1f}%",
            f"  {'Total Revenue (CNY)':<28} {s['total_revenue_cny']['historical']:>14,.0f} "
            f"{s['total_revenue_cny']['optimized']:>14,.0f} {s['total_revenue_cny']['delta_pct']:>9.1f}%",
            f"  {'Total Cost (CNY)':<28} {s['total_cost_cny']['historical']:>14,.0f} "
            f"{s['total_cost_cny']['optimized']:>14,.0f} {s['total_cost_cny']['delta_pct']:>9.1f}%",
            f"  {'Profit (CNY)':<28} {s['profit_cny']['historical']:>14,.0f} "
            f"{s['profit_cny']['optimized']:>14,.0f} {s['profit_cny']['delta_pct']:>9.1f}%",
            f"  {'Avg Load Factor':<28} {s['avg_load_factor']['historical']:>14.2%} "
            f"{s['avg_load_factor']['optimized']:>14.2%} {s['avg_load_factor']['delta_pct']:>9.1f}%",
            f"  {'Total Passengers':<28} {s['total_passengers']['historical']:>14,.0f} "
            f"{s['total_passengers']['optimized']:>14,.0f} {s['total_passengers']['delta_pct']:>9.1f}%",
            "",
            f"  Routes compared: {comparison['total_routes_compared']}",
            f"  Routes with more flights: {comparison['routes_increased']}",
            f"  Routes with fewer flights: {comparison['routes_decreased']}",
            f"  Routes unchanged: {comparison['routes_unchanged']}",
            "",
            "-" * 64,
            "  TOP CHANGED ROUTES:",
            "-" * 64,
        ]

        for r in comparison["route_comparison"][:15]:
            arrow = "+" if r["delta_flights"] > 0 else ("-" if r["delta_flights"] < 0 else "=")
            lines.append(
                f"  {r['route']:<12} {r['historical_flights']:>4} -> "
                f"{r['optimized_flights']:>4} ({arrow}{abs(r['delta_flights'])})"
            )

        return "\n".join(lines)

    # ------------------------------------------------------------------
    # Validation helpers
    # ------------------------------------------------------------------

    def _validate_demands(
        self, route_demands: dict[str, list[float]]
    ) -> int:
        """Validate demand input and return number of days."""
        if not route_demands:
            raise ValueError("Demand dict is empty")

        lengths = {len(v) for v in route_demands.values()}
        if len(lengths) > 1:
            raise ValueError(
                f"Inconsistent demand lengths: {lengths}. "
                f"All routes must have the same number of days."
            )

        num_days = lengths.pop()
        if num_days <= 0:
            raise ValueError("Demand arrays must have at least 1 day")

        # Warn about unknown routes
        unknown = set(route_demands.keys()) - set(self._routes.keys())
        if unknown:
            logger.warning(
                "%d route(s) in demand not found in registry: %s",
                len(unknown),
                ", ".join(sorted(list(unknown))[:10]),
            )

        return num_days


# ---------------------------------------------------------------------------
# Utility functions
# ---------------------------------------------------------------------------

def _hhmm_to_minutes(time_str: str) -> int | None:
    """Parse ``HH:MM`` into minutes since midnight (0-1439)."""
    try:
        parts = time_str.strip().split(":")
        if len(parts) == 2:
            h, m = int(parts[0]), int(parts[1])
            if 0 <= h <= 23 and 0 <= m <= 59:
                return h * 60 + m
    except (ValueError, TypeError):
        pass
    return None


def _minutes_to_hhmm(minutes: int) -> str:
    """Convert minutes since midnight to ``HH:MM``."""
    h = (minutes // 60) % 24
    m = minutes % 60
    return f"{h:02d}:{m:02d}"


def _make_flight_no(
    airline: str, dep: str, arr: str, day_idx: int, seq: int
) -> str:
    """Generate a unique flight number.

    Format: XX + 3-digit route hash + day + sequence.
    Example: ``CA10201`` for CA, day 0, seq 1.
    """
    # Simple deterministic hash of the route
    route_hash = (hash(dep + arr) % 900) + 100  # 100-999
    day_part = (day_idx % 30) * 10 + seq
    return f"{airline}{route_hash % 1000:03d}{day_part:02d}"


def _ensure_optimization_plan(
    plan: OptimizationPlan | dict[str, list[int]], label: str
) -> OptimizationPlan:
    """Convert a raw dict plan into an OptimizationPlan with computed totals."""
    if isinstance(plan, OptimizationPlan):
        return plan

    # Compute totals from raw dict
    total_flights = 0
    for flights in plan.values():
        total_flights += sum(flights)

    num_days = max((len(v) for v in plan.values()), default=0)
    num_routes = len(plan)

    # We cannot compute revenue/cost without route info, so set to 0
    return OptimizationPlan(
        plan=plan,
        total_revenue=0.0,
        total_cost=0.0,
        profit=0.0,
        total_flights=total_flights,
        total_passengers=0.0,
        avg_load_factor=0.0,
        solver_used=label,
        solve_time_seconds=0.0,
        num_days=num_days,
        num_routes=num_routes,
    )


# ---------------------------------------------------------------------------
# Convenience function
# ---------------------------------------------------------------------------

def demo_optimization(
    routes_csv: str | Path | None = None,
    num_routes: int = 20,
    num_days: int = 7,
    fleet_size: int = 50,
    seed: int = 42,
) -> dict[str, Any]:
    """Run a demonstration optimisation with synthetic data.

    Parameters
    ----------
    routes_csv : Path or None
        Path to ``routes_cn.csv``.  If None, generates synthetic routes.
    num_routes : int
        Number of routes to use (sampled if CSV is provided).
    num_days : int
        Number of days to optimise.
    fleet_size : int
        Number of aircraft in fleet.
    seed : int
        Random seed for reproducibility.

    Returns
    -------
    dict
        Keys: ``plan``, ``comparison``, ``flights_df``, ``solver_used``.
    """
    rng = np.random.default_rng(seed)
    opt = CapacityOptimizer(fleet_size=fleet_size, random_seed=seed)

    # Load routes
    if routes_csv and Path(routes_csv).exists():
        route_dict = CapacityOptimizer.build_synthetic_routes(routes_csv)
        sampled_keys = rng.choice(
            sorted(route_dict.keys()),
            size=min(num_routes, len(route_dict)),
            replace=False,
        )
        routes = {k: route_dict[k] for k in sampled_keys}
    else:
        routes = _make_demo_routes(num_routes, rng)

    opt.load_routes(routes)

    # Generate synthetic demand (with weekly pattern + noise)
    route_keys = sorted(routes.keys())
    demand: dict[str, list[float]] = {}
    for rk in route_keys:
        route = routes[rk]
        base_demand = route.seat_capacity * rng.uniform(1.5, 4.0)
        daily = []
        for d in range(num_days):
            # Weekend boost (days 5, 6 = Sat, Sun if day 0 is Mon)
            dow = d % 7
            weekend_factor = 1.3 if dow >= 5 else 1.0
            noise = rng.normal(0, base_demand * 0.15)
            d_val = max(0, base_demand * weekend_factor + noise)
            daily.append(round(d_val, 1))
        demand[rk] = daily

    # Optimize
    plan = opt.optimize(demand)

    # Build a naive "historical" plan for comparison (1 flight per route per day)
    historical: dict[str, list[int]] = {}
    for rk in route_keys:
        route = routes[rk]
        base_demand = sum(demand[rk]) / num_days
        n = max(0, min(2, int(base_demand / (route.seat_capacity * 0.7))))
        historical[rk] = [n] * num_days

    comparison = opt.compare_plans(historical, plan)

    # Generate flights
    flights_df = opt.generate_flight_dataframe(plan)

    return {
        "plan": plan,
        "comparison": comparison,
        "comparison_text": opt.compare_plans_summary_text(comparison),
        "flights_df": flights_df,
        "solver_used": plan.solver_used,
    }


def _make_demo_routes(
    num_routes: int, rng: np.random.Generator,
) -> dict[str, RouteInfo]:
    """Generate synthetic route data for demonstration."""
    HUBS = ["PEK", "SHA", "CAN", "SZX", "CTU", "CKG", "XIY", "HGH", "KMG", "PKX"]
    SECONDARY = [
        "WUH", "NKG", "CSX", "CGO", "SYX", "TAO", "DLC", "XMN", "KWE",
        "LHW", "SHE", "TSN", "TNA", "LJG", "URC", "HRB", "HET", "NGB", "HAK",
    ]

    routes: dict[str, RouteInfo] = {}
    pairs: set[tuple[str, str]] = set()

    # Generate hub-to-hub and hub-to-secondary pairs
    for _ in range(num_routes * 2):
        if len(pairs) >= num_routes:
            break
        is_hub_pair = rng.random() < 0.4
        if is_hub_pair and len(HUBS) >= 2:
            a, b = rng.choice(HUBS, size=2, replace=False)
        else:
            a = rng.choice(HUBS)
            b = rng.choice(SECONDARY)
        if a != b:
            pairs.add((a, b))

    for dep, arr in pairs:
        key = f"{dep}-{arr}"
        if key in routes:
            continue

        # Approximate flight distance from airport codes (rough heuristic)
        dist = _approx_distance(dep, arr) or 1200
        # Duration: ~1.5 min per km for domestic flights
        duration = max(60, int(dist * 0.08))
        hours = duration / 60.0

        price = round(500 + hours * 400 + rng.uniform(-100, 100), 0)
        op_cost = round(hours * 25000 + rng.uniform(-5000, 5000), 0)

        # Generate 2-6 plausible departure time templates
        n_templates = rng.integers(2, 7)
        template_times: list[int] = sorted(
            rng.integers(DEPARTURE_WINDOW_START, DEPARTURE_WINDOW_END, size=n_templates)
        )
        templates_str = [_minutes_to_hhmm(t) for t in template_times]

        airlines = list(rng.choice(
            ["CA", "MU", "CZ", "HU", "3U", "MF", "ZH", "SC"],
            size=min(3, rng.integers(1, 4)),
            replace=False,
        ))

        routes[key] = RouteInfo(
            dep=dep, arr=arr, duration_minutes=duration,
            avg_ticket_price_cny=price,
            operating_cost_per_flight_cny=op_cost,
            departure_templates=templates_str,
            airlines=airlines,
        )

        if len(routes) >= num_routes:
            break

    return routes


def _approx_distance(iata1: str, iata2: str) -> float | None:
    """Very rough distance estimate between Chinese cities (km)."""
    COORDS: dict[str, tuple[float, float]] = {
        "PEK": (39.9, 116.4), "SHA": (31.2, 121.4), "CAN": (23.1, 113.3),
        "SZX": (22.5, 113.9), "CTU": (30.6, 104.1), "CKG": (29.5, 106.5),
        "XIY": (34.3, 108.9), "HGH": (30.3, 120.2), "KMG": (25.0, 102.7),
        "PKX": (39.5, 116.4), "WUH": (30.6, 114.3), "NKG": (32.1, 118.8),
        "CSX": (28.2, 113.0), "CGO": (34.8, 113.6), "SYX": (18.3, 109.5),
        "TAO": (36.1, 120.4), "DLC": (38.9, 121.6), "XMN": (24.5, 118.1),
        "KWE": (26.6, 106.7), "LHW": (36.1, 103.8),
        "SHE": (41.8, 123.4), "TSN": (39.1, 117.2),
        "TNA": (36.7, 117.0), "LJG": (26.9, 100.2),
        "URC": (43.8, 87.6), "HRB": (45.8, 126.5),
        "HET": (40.8, 111.7), "NGB": (29.9, 121.6),
        "HAK": (20.0, 110.3),
    }
    c1 = COORDS.get(iata1.upper())
    c2 = COORDS.get(iata2.upper())
    if c1 and c2:
        import math
        dlat = math.radians(c2[0] - c1[0])
        dlon = math.radians(c2[1] - c1[1])
        a = (math.sin(dlat / 2) ** 2 +
             math.cos(math.radians(c1[0])) * math.cos(math.radians(c2[0])) *
             math.sin(dlon / 2) ** 2)
        return 6371 * 2 * math.atan2(math.sqrt(a), math.sqrt(1 - a))
    return None
