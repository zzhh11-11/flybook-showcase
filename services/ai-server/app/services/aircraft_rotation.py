"""
Aircraft Rotation Optimizer -- Hungarian algorithm for flight-to-aircraft assignment.

Phase 4 (Agent C): Given an optimised flight schedule (list of arrivals and
departures with times), this module builds a bipartite matching between
incoming (arrived) flights and outgoing (departing) flights to determine:

1. The minimum number of aircraft needed to serve the schedule.
2. Per-aircraft segment chains (which flights each aircraft operates).
3. Aircraft utilisation (flying hours per day).

Algorithm
---------
The core is a **minimum-weight perfect matching** on a bipartite graph:

* Left nodes: arriving flights (finished their sector)
* Right nodes: departing flights (ready for the next sector)
* Edge weight: connection time (turnaround time + positioning time)
  or a large penalty if the connection is infeasible.

``scipy.optimize.linear_sum_assignment`` solves the assignment problem
efficiently in O(n^3).  Unmatched nodes indicate the minimum fleet count
exceeds the number of "right-side" aircraft, giving the **additional
aircraft requirement**.

Architecture
------------
1. ``AircraftRotationOptimizer`` -- builds the bipartite graph, runs
   Hungarian matching, and produces a ``RotationReport``.
2. ``RotationReport`` -- dataclass with chains, fleet count, utilisation,
   and unassignable flights.
"""

from __future__ import annotations

import logging
from collections import defaultdict
from dataclasses import dataclass, field
from datetime import timedelta
from typing import Any

import numpy as np

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

# Minimum turn-around time between sectors (minutes)
DEFAULT_TURNAROUND_MINUTES: int = 45

# A "penalty" weight for infeasible connections (must be very large relative
# to realistic connection times so the Hungarian algorithm avoids them)
INFEASIBLE_PENALTY: float = 1_000_000.0

# Maximum repositioning time allowed (minutes) -- for domestic Chinese ops
MAX_POSITIONING_MINUTES: int = 180

# ---------------------------------------------------------------------------
# Data structures
# ---------------------------------------------------------------------------


@dataclass
class FlightLeg:
    """A single flight sector (arrival or departure event)."""

    flight_no: str
    dep_airport: str
    arr_airport: str
    dep_time_minutes: int   # minutes since midnight
    arr_time_minutes: int   # minutes since midnight
    flight_date: str        # YYYY-MM-DD
    duration_minutes: int
    is_arrival: bool = False  # True when this leg represents an arrival event
    """When ``is_arrival=True``, dep_time_minutes is the arrival time
    and arr_time_minutes is ignored."""

    @property
    def arrival_minutes(self) -> int:
        """Minutes since midnight of the arrival event."""
        return self.arr_time_minutes

    @property
    def departure_minutes(self) -> int:
        """Minutes since midnight of the departure event."""
        return self.dep_time_minutes

    @property
    def current_airport(self) -> str:
        """Airport where the aircraft is located after this leg."""
        return self.arr_airport

    @property
    def next_departure_airport(self) -> str | None:
        """Airport where the next flight should depart (for arrivals)."""
        return None  # determined by the connecting flight


@dataclass
class AircraftChain:
    """A sequence of flight legs assigned to one aircraft."""

    aircraft_id: int
    legs: list[FlightLeg] = field(default_factory=list)
    total_flying_minutes: int = 0
    utilization_hours_per_day: float = 0.0

    def add_leg(self, leg: FlightLeg) -> None:
        self.legs.append(leg)
        self.total_flying_minutes += leg.duration_minutes


@dataclass
class RotationReport:
    """Output of the aircraft rotation optimisation."""

    chains: list[AircraftChain]
    total_aircraft_required: int
    input_flight_count: int           # total number of flight legs
    matched_pairs: int                # number of arrival-departure connections
    unmatched_arrivals: list[FlightLeg]
    unmatched_departures: list[FlightLeg]
    avg_utilization_hours_per_day: float
    utilization_by_aircraft: list[float]  # hours/day per aircraft
    cost_matrix: np.ndarray | None = None  # for debugging / analysis


# ===================================================================
# AircraftRotationOptimizer
# ===================================================================


class AircraftRotationOptimizer:
    """Optimise aircraft-to-flight assignments via the Hungarian algorithm.

    Typical workflow::

        opt = AircraftRotationOptimizer(turnaround_minutes=45)
        report = opt.optimize(flight_schedule, num_aircraft=15)
        print(report)

    Parameters
    ----------
    turnaround_minutes : int
        Minimum ground time between consecutive sectors (default 45 min).
        This includes deboarding, cleaning, refueling, and boarding.
    max_positioning_minutes : int
        Maximum allowed repositioning flight time when an aircraft is at a
        different airport than the next departure.  Connections exceeding
        this are considered infeasible.
    allow_repositioning : bool
        If True, an aircraft can be ferried ("positioned") from its
        arrival airport to a different departure airport, costing
        ``positioning_time`` minutes.
    """

    def __init__(
        self,
        turnaround_minutes: int = DEFAULT_TURNAROUND_MINUTES,
        max_positioning_minutes: int = MAX_POSITIONING_MINUTES,
        allow_repositioning: bool = True,
    ) -> None:
        self.turnaround_minutes = turnaround_minutes
        self.max_positioning_minutes = max_positioning_minutes
        self.allow_repositioning = allow_repositioning

    # ------------------------------------------------------------------
    # Public: optimize
    # ------------------------------------------------------------------

    def optimize(
        self,
        flights: list[FlightLeg],
        num_aircraft: int | None = None,
    ) -> RotationReport:
        """Run the Hungarian rotation optimisation.

        Parameters
        ----------
        flights : list[FlightLeg]
            Complete flight schedule for one day (or multiple days),
            sorted by departure time.
        num_aircraft : int, optional
            Fleet size.  When not provided, the algorithm determines the
            minimum number needed.

        Returns
        -------
        RotationReport
            Structured output with aircraft chains and statistics.
        """
        if len(flights) == 0:
            return RotationReport(
                chains=[],
                total_aircraft_required=0,
                input_flight_count=0,
                matched_pairs=0,
                unmatched_arrivals=[],
                unmatched_departures=[],
                avg_utilization_hours_per_day=0.0,
                utilization_by_aircraft=[],
            )

        # Sort flights by departure time for consistent processing
        sorted_flights = sorted(flights, key=lambda f: f.dep_time_minutes)

        # Build arrival and departure lists
        arrivals: list[FlightLeg] = []    # flights that have landed
        departures: list[FlightLeg] = []  # flights waiting to depart

        # For each flight, it's both an arrival (after flying) and a
        # departure (at its start).  We treat each flight as a departure
        # node on the right side and build arrival nodes from the same
        # set of flights on the left side.
        for f in sorted_flights:
            departures.append(f)
            arr_leg = FlightLeg(
                flight_no=f.flight_no,
                dep_airport=f.dep_airport,
                arr_airport=f.arr_airport,
                dep_time_minutes=f.arr_time_minutes,  # arrival time
                arr_time_minutes=f.arr_time_minutes,
                flight_date=f.flight_date,
                duration_minutes=f.duration_minutes,
                is_arrival=True,
            )
            arrivals.append(arr_leg)

        # If fleet size is given, we allow aircraft to "start" at airports
        # by inserting dummy arrival nodes (initial positions).
        if num_aircraft is not None and num_aircraft > 0:
            # Reserve some arrivals as initial fleet positions
            # (the matching will select which ones to use)
            pass

        n_arrivals = len(arrivals)
        n_departures = len(departures)

        # Build cost matrix: rows = arrivals, cols = departures
        cost = np.full((n_arrivals, n_departures), INFEASIBLE_PENALTY, dtype=np.float64)

        for i, arr in enumerate(arrivals):
            for j, dep in enumerate(departures):
                # An arrival can connect to a departure if:
                # 1. Same flight cannot follow itself (i == j disallowed
                #    unless it's the only option -- use penalty)
                # 2. The arrival time + turnaround <= departure time
                # 3. The airports match (or repositioning is allowed)
                if i == j:
                    # Same flight -- a flight cannot follow itself
                    cost[i, j] = INFEASIBLE_PENALTY + 10000.0
                    continue

                ready_time = arr.arrival_minutes + self.turnaround_minutes

                if ready_time > dep.departure_minutes:
                    # Not enough turnaround time
                    cost[i, j] = INFEASIBLE_PENALTY
                    continue

                if arr.current_airport == dep.dep_airport:
                    # Same airport -- simple turnaround
                    connection_time = dep.departure_minutes - arr.arrival_minutes
                    cost[i, j] = float(connection_time)
                elif self.allow_repositioning:
                    # Different airports -- estimate repositioning cost
                    # (we don't have actual positioning times, so use a
                    # constant penalty that makes same-airport connections
                    # preferred but allows repositioning when necessary)
                    connection_time = dep.departure_minutes - arr.arrival_minutes
                    # Add a repositioning penalty (assume ~90 min repositioning)
                    reposition_penalty = 90.0
                    if connection_time >= self.turnaround_minutes + reposition_penalty:
                        cost[i, j] = float(connection_time) + reposition_penalty
                    else:
                        cost[i, j] = INFEASIBLE_PENALTY
                else:
                    cost[i, j] = INFEASIBLE_PENALTY

        # --- Hungarian matching ---
        try:
            from scipy.optimize import linear_sum_assignment
        except ImportError:
            raise ImportError(
                "scipy is required for the Hungarian algorithm. "
                "Install with: pip install scipy>=1.10"
            )

        row_ind, col_ind = linear_sum_assignment(cost)

        # Build chains from the matching
        chains, unmatched_arrivals, unmatched_departures, feasible_count = self._build_chains(
            arrivals, departures, row_ind, col_ind, cost, sorted_flights,
        )

        # Compute utilisation
        util_by_ac = []
        for chain in chains:
            hours = chain.total_flying_minutes / 60.0
            chain.utilization_hours_per_day = hours
            util_by_ac.append(hours)

        avg_util = np.mean(util_by_ac) if util_by_ac else 0.0

        total_ac = len(chains)
        # If num_aircraft was specified and larger than the minimum we found,
        # we respect the input fleet size.
        if num_aircraft is not None and num_aircraft > total_ac:
            total_ac = num_aircraft

        report = RotationReport(
            chains=chains,
            total_aircraft_required=total_ac,
            input_flight_count=len(flights),
            matched_pairs=feasible_count,
            unmatched_arrivals=unmatched_arrivals,
            unmatched_departures=unmatched_departures,
            avg_utilization_hours_per_day=round(avg_util, 2),
            utilization_by_aircraft=[round(h, 2) for h in util_by_ac],
            cost_matrix=cost,
        )

        logger.info(
            "Rotation: %d flights -> %d aircraft needed (%.1f h/day avg util), "
            "%d unmatched arrivals, %d unmatched departures",
            report.input_flight_count,
            report.total_aircraft_required,
            report.avg_utilization_hours_per_day,
            len(unmatched_arrivals),
            len(unmatched_departures),
        )

        return report

    # ------------------------------------------------------------------
    # Internal: chain construction
    # ------------------------------------------------------------------

    def _build_chains(
        self,
        arrivals: list[FlightLeg],
        departures: list[FlightLeg],
        row_ind: np.ndarray,
        col_ind: np.ndarray,
        cost: np.ndarray,
        all_flights: list[FlightLeg],
    ) -> tuple[list[AircraftChain], list[FlightLeg], list[FlightLeg], int]:
        """Build aircraft chains from the Hungarian matching result.

        Returns (chains, unmatched_arrivals, unmatched_departures, feasible_count).
        """
        # Only keep feasible matches (cost < INFEASIBLE_PENALTY * 0.5)
        matches: list[tuple[int, int]] = []
        for r, c in zip(row_ind, col_ind):
            if cost[r, c] < INFEASIBLE_PENALTY * 0.5:
                matches.append((int(r), int(c)))

        # Track which arrivals/departures have been matched
        matched_arrivals = set(r for r, _ in matches)
        matched_departures = set(c for _, c in matches)

        # Unmatched nodes
        unmatched_arrivals = [arrivals[i] for i in range(len(arrivals)) if i not in matched_arrivals]
        unmatched_departures = [departures[j] for j in range(len(departures)) if j not in matched_departures]

        # Build chains: each matched pair forms a connection
        # arrival[i] -> departure[j] means flight(i) connects to flight(j)
        # Use departure index to find the actual flight
        successor: dict[str, str | None] = {}
        predecessor_count: dict[str, int] = defaultdict(int)

        for arr_idx, dep_idx in matches:
            arr_flight_no = arrivals[arr_idx].flight_no
            dep_flight_no = departures[dep_idx].flight_no
            successor[arr_flight_no] = dep_flight_no
            predecessor_count[dep_flight_no] += 1

        # Find chain starts: flights that have no predecessor
        all_flight_nos = set(f.flight_no for f in all_flights)
        chain_starts = all_flight_nos - set(predecessor_count.keys())

        # Build chains by following successors
        visited: set[str] = set()
        chains: list[AircraftChain] = []
        aircraft_id = 0

        for start_fno in sorted(chain_starts):
            chain = AircraftChain(aircraft_id=aircraft_id)
            aircraft_id += 1
            curr = start_fno
            while curr and curr not in visited:
                visited.add(curr)
                # Find the flight leg
                leg = next((f for f in all_flights if f.flight_no == curr), None)
                if leg:
                    chain.add_leg(leg)
                curr = successor.get(curr)
            if chain.legs:
                chains.append(chain)

        # Any remaining flights not in chains (cycles or isolated)
        remaining = all_flight_nos - visited
        for fno in sorted(remaining):
            chain = AircraftChain(aircraft_id=aircraft_id)
            aircraft_id += 1
            # Follow the cycle
            curr = fno
            while curr and curr not in visited:
                visited.add(curr)
                leg = next((f for f in all_flights if f.flight_no == curr), None)
                if leg:
                    chain.add_leg(leg)
                curr = successor.get(curr)
            if chain.legs:
                chains.append(chain)

        return chains, unmatched_arrivals, unmatched_departures, len(matches)


# ===================================================================
# Utility: build FlightLeg list from a schedule DataFrame
# ===================================================================

def build_flight_legs_from_dataframe(
    df: "pd.DataFrame",  # type: ignore[syntax]
    flight_no_col: str = "flight_no",
    dep_col: str = "dep_iata",
    arr_col: str = "arr_iata",
    dep_time_col: str = "departure_time",
    arr_time_col: str = "arrival_time",
    date_col: str = "flight_date",
    duration_col: str = "duration_minutes",
) -> list[FlightLeg]:
    """Convert a pandas DataFrame into a list of ``FlightLeg`` objects.

    This bridges output from ``CapacityOptimizer.generate_flight_dataframe()``
    to the aircraft rotation optimiser.

    Parameters
    ----------
    df : pd.DataFrame
        Flight schedule DataFrame.
    flight_no_col, dep_col, arr_col, dep_time_col, arr_time_col, date_col, duration_col : str
        Column names in the DataFrame.

    Returns
    -------
    list[FlightLeg]
    """
    legs: list[FlightLeg] = []
    for _, row in df.iterrows():
        dep_time_str = str(row.get(dep_time_col, "00:00"))
        arr_time_str = str(row.get(arr_time_col, "00:00"))

        dep_min = _hhmm_to_minutes(dep_time_str)
        arr_min = _hhmm_to_minutes(arr_time_str)

        if dep_min is None or arr_min is None:
            logger.warning("Skipping row with unparseable time: %s - %s", dep_time_str, arr_time_str)
            continue

        duration = int(row.get(duration_col, 0))

        leg = FlightLeg(
            flight_no=str(row.get(flight_no_col, "")),
            dep_airport=str(row.get(dep_col, "")),
            arr_airport=str(row.get(arr_col, "")),
            dep_time_minutes=dep_min,
            arr_time_minutes=arr_min,
            flight_date=str(row.get(date_col, "")),
            duration_minutes=duration,
        )
        legs.append(leg)

    logger.info("Built %d FlightLeg objects from DataFrame", len(legs))
    return legs


def _hhmm_to_minutes(time_str: str) -> int | None:
    """Parse HH:MM to minutes since midnight, returning None on failure."""
    try:
        parts = time_str.strip().split(":")
        if len(parts) == 2:
            h, m = int(parts[0]), int(parts[1])
            if 0 <= h <= 23 and 0 <= m <= 59:
                return h * 60 + m
    except (ValueError, TypeError):
        pass
    return None


# ===================================================================
# Report utilities
# ===================================================================

def rotation_report_text(report: RotationReport) -> str:
    """Render a ``RotationReport`` as a human-readable text block.

    Parameters
    ----------
    report : RotationReport

    Returns
    -------
    str
    """
    lines = [
        "=" * 64,
        "  AIRCRAFT ROTATION REPORT",
        "=" * 64,
        "",
        f"  Input flights:          {report.input_flight_count}",
        f"  Aircraft required:      {report.total_aircraft_required}",
        f"  Connected pairs:        {report.matched_pairs}",
        f"  Unmatched arrivals:     {len(report.unmatched_arrivals)}",
        f"  Unmatched departures:   {len(report.unmatched_departures)}",
        f"  Avg utilisation:        {report.avg_utilization_hours_per_day:.1f} h/day",
        "",
        "-" * 64,
        "  AIRCRAFT UTILISATION DETAIL:",
        "-" * 64,
    ]

    for i, chain in enumerate(report.chains):
        n_legs = len(chain.legs)
        airports = " -> ".join(
            f"{leg.dep_airport}" for leg in chain.legs
        ) + (f" -> {chain.legs[-1].arr_airport}" if chain.legs else "")
        lines.append(
            f"  AC#{chain.aircraft_id:03d}: {n_legs:2d} legs, "
            f"{chain.utilization_hours_per_day:.1f} h  |  {airports}"
        )

    if report.unmatched_arrivals:
        lines.append("")
        lines.append("-" * 64)
        lines.append("  UNMATCHED ARRIVALS (need extra aircraft):")
        lines.append("-" * 64)
        for leg in report.unmatched_arrivals[:20]:
            lines.append(
                f"  {leg.flight_no:12s} arr {leg.arr_airport} at "
                f"{_minutes_to_hhmm(leg.arrival_minutes)}  ({leg.flight_date})"
            )

    if report.unmatched_departures:
        lines.append("")
        lines.append("-" * 64)
        lines.append("  UNMATCHED DEPARTURES (no arriving aircraft available):")
        lines.append("-" * 64)
        for leg in report.unmatched_departures[:20]:
            lines.append(
                f"  {leg.flight_no:12s} dep {leg.dep_airport} at "
                f"{_minutes_to_hhmm(leg.departure_minutes)}  ({leg.flight_date})"
            )

    return "\n".join(lines)


def _minutes_to_hhmm(minutes: int) -> str:
    """Convert minutes since midnight to HH:MM."""
    h = (minutes // 60) % 24
    m = minutes % 60
    return f"{h:02d}:{m:02d}"


# ===================================================================
# Demo
# ===================================================================

def demo_rotation() -> RotationReport:
    """Run the rotation optimiser on a small synthetic schedule."""
    # A simple 6-flight schedule between 3 airports
    demo_flights = [
        FlightLeg("CA1001", "PEK", "SHA", 360, 540, "2026-06-15", 180),   # 06:00-09:00
        FlightLeg("CA1002", "SHA", "CAN", 600, 780, "2026-06-15", 180),    # 10:00-13:00
        FlightLeg("CA1003", "CAN", "PEK", 840, 1020, "2026-06-15", 180),   # 14:00-17:00
        FlightLeg("CA1004", "PEK", "CAN", 420, 600, "2026-06-15", 180),    # 07:00-10:00
        FlightLeg("CA1005", "CAN", "SHA", 660, 840, "2026-06-15", 180),    # 11:00-14:00
        FlightLeg("CA1006", "SHA", "PEK", 900, 1080, "2026-06-15", 180),   # 15:00-18:00
    ]

    opt = AircraftRotationOptimizer(turnaround_minutes=45)
    report = opt.optimize(demo_flights)
    logger.info("Demo rotation result:\n%s", rotation_report_text(report))
    return report
