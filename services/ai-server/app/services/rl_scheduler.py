"""
Reinforcement Learning Flight Scheduler -- Gymnasium + DQN.

Phase 4 (Agent C): Upgrades the static ILP/GA optimisation from Phase 3 to a
dynamic RL-based scheduling agent that learns a policy over 30-day episodes,
adapting flight allocations day-by-day based on observed demand, remaining
fleet capacity, and calendar context.

Architecture
------------
1. ``FlightSchedulingEnv`` -- Gymnasium ``Env`` subclass modelling the
   day-by-day scheduling decision process:

   * State: per-route demand forecast, allocated flights so far, remaining
     fleet minutes, and encoded date (dow / month / holiday).
   * Action: discrete 3^N space (increase / hold / decrease per route).
   * Reward: revenue - cost - penalty (over-capacity + low-load-factor).

2. ``DQNAgent`` -- self-contained deep Q-network with:
   * Experience replay buffer (10 000 transitions).
   * Target network (soft-update every C steps).
   * Epsilon-greedy exploration with linear decay.
   * Configurable hidden layers, learning rate, and discount factor.

3. ``evaluate_policy`` -- runs a trained policy over a full episode,
   returning cumulative metrics (profit, avg load factor, utilisation).

4. ``compare_strategies`` -- runs RL vs ILP vs Greedy on the same demand
   scenario and produces a structured comparison report.
"""

from __future__ import annotations

import logging
import pickle

from app.config import load_pickle_verified
from collections import OrderedDict
from copy import deepcopy
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any

import numpy as np
import pandas as pd

logger = logging.getLogger(__name__)

# ---------------------------------------------------------------------------
# Optional: try gymnasium
# ---------------------------------------------------------------------------
try:
    import gymnasium as gym
    from gymnasium import spaces
    _GYMNASIUM_AVAILABLE = True
    logger.info("gymnasium is available -- using Gymnasium Env interface.")
except ImportError:
    _GYMNASIUM_AVAILABLE = False
    logger.warning(
        "gymnasium not installed -- FlightSchedulingEnv will use a fallback "
        "base class. Install with: pip install gymnasium>=0.29"
    )
    gym = None  # type: ignore[assignment]
    from typing import Any as _Any

    class spaces:  # type: ignore[no-redef]
        Box = _Any
        Discrete = _Any

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

_MODEL_DIR = Path(__file__).resolve().parent / "ml_models"

# Default fleet daily capacity (50 aircraft x 10 h = 30 000 min)
DEFAULT_FLEET_DAILY_MINUTES: int = 30_000

# Maximum flights per route per day
MAX_FLIGHTS_PER_ROUTE: int = 8

# Default seat capacity (A320 / B737 class)
DEFAULT_SEATS_PER_FLIGHT: int = 180

# Minimum acceptable load factor
DEFAULT_MIN_LOAD_FACTOR: float = 0.60

# Penalty multipliers
PENALTY_OVER_CAPACITY: float = 10_000.0
PENALTY_LOW_LOAD: float = 5_000.0

# RL hyper-parameters
DEFAULT_LEARNING_RATE: float = 0.001
DEFAULT_DISCOUNT_FACTOR: float = 0.99
DEFAULT_EPSILON_START: float = 1.0
DEFAULT_EPSILON_MIN: float = 0.01
DEFAULT_EPSILON_DECAY: float = 0.995
DEFAULT_BATCH_SIZE: int = 64
DEFAULT_REPLAY_SIZE: int = 10_000
DEFAULT_TARGET_UPDATE_FREQ: int = 100

# Episode length (days)
EPISODE_DAYS: int = 30

# Random seed
_SEED = 42


# ---------------------------------------------------------------------------
# Helpers -- date encoding
# ---------------------------------------------------------------------------

def _encode_date(d: date) -> np.ndarray:
    """Encode a date into a feature vector for the RL state.

    Returns a numpy array of length 20:
        [dow_sin, dow_cos, month_sin, month_cos, is_weekend,
         is_spring_festival, is_summer, is_national_day] + 13 zero-pad

    Trigonometric encoding of day-of-week and month avoids the
    discontinuity of one-hot encoding for cyclic features.
    Holiday flags use the shared ``app.services.holidays`` module for
    dynamic year coverage.
    """
    from app.services.holidays import (  # noqa: E402
        is_spring_festival,
        is_national_day,
        is_summer_vacation,
    )

    dow = d.weekday()          # 0=Mon .. 6=Sun
    month = d.month            # 1 .. 12
    is_weekend = 1.0 if dow >= 5 else 0.0

    is_sf = 1.0 if is_spring_festival(d) else 0.0
    is_summer = 1.0 if is_summer_vacation(d) else 0.0
    is_national = 1.0 if is_national_day(d) else 0.0

    features = np.array([
        np.sin(2 * np.pi * dow / 7),      # 0
        np.cos(2 * np.pi * dow / 7),      # 1
        np.sin(2 * np.pi * month / 12),   # 2
        np.cos(2 * np.pi * month / 12),   # 3
        is_weekend,                        # 4
        is_sf,                             # 5
        is_summer,                         # 6
        is_national,                       # 7
    ], dtype=np.float32)
    return features


def _decode_action(action_idx: int, num_routes: int) -> list[int]:
    """Decode a discrete action index into per-route deltas.

    Each route gets one of { -1 (decrease), 0 (hold), +1 (increase) }.
    The action index is a base-3 encoding across N routes.
    """
    deltas = []
    for _ in range(num_routes):
        deltas.append((action_idx % 3) - 1)
        action_idx //= 3
    return deltas


def _encode_action(deltas: list[int]) -> int:
    """Encode per-route deltas into a single discrete action index (base-3)."""
    idx = 0
    power = 1
    for d in deltas:
        idx += (d + 1) * power
        power *= 3
    return idx


# ===================================================================
# Flight Scheduling Environment (Gymnasium)
# ===================================================================

class _EnvBase:
    """Minimal base class when gymnasium is not installed."""

    metadata = {"render_modes": ["human"]}
    reward_range = (-float("inf"), float("inf"))


if _GYMNASIUM_AVAILABLE:
    _FlightSchedulingEnvBase = gym.Env  # type: ignore[misc]
else:
    _FlightSchedulingEnvBase = _EnvBase  # type: ignore[misc,assignment]


class FlightSchedulingEnv(_FlightSchedulingEnvBase):  # type: ignore[valid-type]
    """Gymnasium environment for day-by-day flight scheduling.

    The agent observes demand forecasts and current allocations each day,
    then decides per-route adjustments (increase / hold / decrease one
    flight).  An episode spans 30 days.

    State space (per route, flattened)
    ----------------------------------
    For each route r and the current day:
        [demand_r, allocated_flights_r, remaining_fleet_minutes/(10*N)]

    Plus global date features (8 dims, see ``_encode_date``).

    Total dim = 3 * N_routes + 8

    Action space
    ------------
    Discrete(3^N) where each route gets {-1, 0, +1}.

    Reward
    ------
    ::

        revenue = sum_r min(seats_r * flights_r, demand_r) * price_r
        cost    = sum_r flights_r * op_cost_r
        penalty = over_capacity * 10_000 + low_load_factor * 5_000
        reward  = revenue - cost - penalty

    Usage::

        env = FlightSchedulingEnv(
            route_keys=["PEK-CAN", "SHA-SZX"],
            route_info={"PEK-CAN": RouteInfo(...), ...},
            demand_forecasts={"PEK-CAN": [120, 130, ...], ...},
        )
        obs, info = env.reset()
        action = env.action_space.sample()
        obs, reward, terminated, truncated, info = env.step(action)
    """

    metadata = {"render_modes": ["human"]}

    def __init__(
        self,
        route_keys: list[str],
        route_info: dict[str, dict[str, Any]],
        demand_forecasts: dict[str, list[float]] | None = None,
        fleet_daily_minutes: int = DEFAULT_FLEET_DAILY_MINUTES,
        seats_per_flight: int = DEFAULT_SEATS_PER_FLIGHT,
        min_load_factor: float = DEFAULT_MIN_LOAD_FACTOR,
        episode_days: int = EPISODE_DAYS,
        start_date: date | None = None,
        seed: int | None = _SEED,
    ) -> None:
        """
        Parameters
        ----------
        route_keys : list[str]
            Ordered list of route keys (e.g. ``["PEK-CAN", "SHA-SZX"]``).
        route_info : dict[str, dict]
            Per-route static info.  Each dict must have keys:
            ``avg_ticket_price_cny``, ``operating_cost_per_flight_cny``,
            ``block_time_minutes``, ``seat_capacity`` (optional, defaults to
            ``DEFAULT_SEATS_PER_FLIGHT``).
        demand_forecasts : dict[str, list[float]] or None
            Pre-computed daily demand per route.  Each list must have
            ``episode_days`` elements.  When ``None``, demand is generated
            synthetically on ``reset()`` (uniform random).
        fleet_daily_minutes : int
            Total fleet capacity in minutes per day.
        seats_per_flight : int
            Default seat capacity per flight.
        min_load_factor : float
            Minimum acceptable load factor (e.g. 0.60).
        episode_days : int
            Number of days per episode.
        start_date : date, optional
            First day of the episode.  Defaults to 2026-06-01.
        seed : int, optional
            Random seed.
        """
        if seed is not None:
            np.random.seed(seed)

        self.route_keys = list(route_keys)
        self.num_routes = len(self.route_keys)

        # Validate and normalise route_info
        self._route_info: dict[str, dict[str, Any]] = {}
        for rk in self.route_keys:
            info = route_info[rk]
            required = {"avg_ticket_price_cny", "operating_cost_per_flight_cny",
                        "block_time_minutes"}
            missing = required - set(info.keys())
            if missing:
                raise KeyError(f"Route {rk} missing required keys: {missing}")
            normalised = dict(info)
            normalised.setdefault("seat_capacity", seats_per_flight)
            self._route_info[rk] = normalised

        self._demand_forecasts = demand_forecasts
        self._fleet_daily_minutes = fleet_daily_minutes
        self._seats_per_flight = seats_per_flight
        self._min_load_factor = min_load_factor
        self._min_pax_per_flight = min_load_factor * seats_per_flight
        self.episode_days = episode_days
        self._start_date: date = start_date or date(2026, 6, 1)

        # --- Spaces ---
        # State: per-route (demand + allocated_flights + fleet_frac) + date encoding
        state_dim = 3 * self.num_routes + 8
        if _GYMNASIUM_AVAILABLE and spaces is not None:
            self.observation_space = spaces.Box(
                low=-1000.0, high=10000.0,
                shape=(state_dim,), dtype=np.float32,
            )
            self.action_space = spaces.Discrete(3 ** self.num_routes)
        else:
            self.observation_space = None  # type: ignore[assignment]
            self.action_space = None  # type: ignore[assignment]

        # Internal state
        self._current_day: int = 0
        self._allocated: np.ndarray = np.zeros((self.num_routes, episode_days), dtype=np.int32)
        self._demand: dict[str, np.ndarray] = {}
        self._rng = np.random.default_rng(seed or _SEED)

    # ------------------------------------------------------------------
    # Gym API
    # ------------------------------------------------------------------

    def reset(
        self, seed: int | None = None, options: dict[str, Any] | None = None
    ) -> tuple[np.ndarray, dict[str, Any]]:
        """Reset the environment to day 0."""
        if seed is not None:
            self._rng = np.random.default_rng(seed)
        self._current_day = 0
        self._allocated = np.zeros((self.num_routes, self.episode_days), dtype=np.int32)
        self._demand = self._ensure_demand()
        obs = self._get_obs()
        info: dict[str, Any] = {"day": 0, "total_flights": 0}
        return obs, info

    def step(
        self, action: int
    ) -> tuple[np.ndarray, float, bool, bool, dict[str, Any]]:
        """Execute one day's scheduling decision.

        Parameters
        ----------
        action : int
            Discrete action index (0 .. 3^N-1).

        Returns
        -------
        observation : np.ndarray
        reward : float
        terminated : bool  (True on last day)
        truncated : bool   (always False)
        info : dict
        """
        day = self._current_day
        if day >= self.episode_days:
            raise RuntimeError("Episode already finished. Call reset().")

        deltas = _decode_action(action, self.num_routes)

        # Apply deltas (with floor at 0, ceiling at MAX_FLIGHTS)
        for i, delta in enumerate(deltas):
            if day > 0:
                prev = self._allocated[i, day - 1]
            else:
                prev = 0
            new_val = prev + delta
            self._allocated[i, day] = int(max(0, min(MAX_FLIGHTS_PER_ROUTE, new_val)))

        # Compute reward
        reward = self._compute_reward(day)

        self._current_day += 1
        terminated = self._current_day >= self.episode_days
        truncated = False  # No time truncation in this env

        obs = self._get_obs() if not terminated else np.zeros(
            self.observation_space.shape if self.observation_space is not None else (3 * self.num_routes + 8,),
            dtype=np.float32,
        )

        info = {
            "day": self._current_day,
            "total_flights": int(np.sum(self._allocated[:, :self._current_day])),
            "fleet_usage": self._fleet_usage_today(day),
        }
        return obs, float(reward), terminated, truncated, info

    def render(self) -> None:
        """Print a simple text rendering of the current state."""
        day = self._current_day
        lines = [f"=== Day {day:02d} / {self.episode_days} ==="]
        total_f = 0
        fleet_used = 0
        for i, rk in enumerate(self.route_keys):
            f = self._allocated[i, day - 1] if day > 0 else 0
            total_f += f
            route = self._route_info[rk]
            demand = self._demand[rk][day - 1] if day > 0 else 0
            fleet_used += f * route["block_time_minutes"]
            lines.append(f"  {rk:12s}: demand={demand:7.0f}  flights={f:2d}")
        lines.append(f"  Total flights: {total_f}  Fleet used: {fleet_used}/{self._fleet_daily_minutes} min")
        logger.debug("\n".join(lines))

    def close(self) -> None:
        pass

    # ------------------------------------------------------------------
    # Internal: observation
    # ------------------------------------------------------------------

    def _get_obs(self) -> np.ndarray:
        """Build the current state observation."""
        day = self._current_day
        features: list[float] = []

        for i, rk in enumerate(self.route_keys):
            demand = self._demand[rk][day] if day < self.episode_days else 0.0
            allocated = self._allocated[i, day - 1] if day > 0 else 0
            frac = self._fleet_daily_minutes / (10.0 * self.num_routes)
            features.extend([demand / 100.0, float(allocated), frac])

        # Date encoding
        d = self._start_date + timedelta(days=day)
        date_feat = _encode_date(d)
        features.extend(date_feat.tolist())

        return np.array(features, dtype=np.float32)

    # ------------------------------------------------------------------
    # Internal: reward
    # ------------------------------------------------------------------

    def _compute_reward(self, day: int) -> float:
        """Compute reward for the allocation on ``day`` (0-indexed).

        The reward function models economic reality:
        - Revenue comes from passengers actually served (capped by demand).
        - Cost is incurred per scheduled flight regardless of load.
        - A low-load penalty is applied when flights operate below the
          minimum load factor — but served passengers are never inflated
          beyond real demand (you can't sell seats that nobody buys).
        - Fleet over-capacity penalty discourages exceeding daily limits.
        """
        revenue = 0.0
        cost = 0.0
        total_seats = 0.0
        total_pax = 0.0
        low_load_penalty = 0.0

        for i, rk in enumerate(self.route_keys):
            route = self._route_info[rk]
            seats = route["seat_capacity"]
            price = route["avg_ticket_price_cny"]
            op_cost = route["operating_cost_per_flight_cny"]

            n_flights = self._allocated[i, day]
            demand = float(self._demand[rk][day])

            capacity = n_flights * seats
            served = min(demand, capacity)  # cannot exceed demand or capacity

            # Low-load penalty: scheduled flights below minimum load factor
            if n_flights > 0:
                min_required = n_flights * self._min_pax_per_flight
                if served < min_required:
                    shortfall_pct = (min_required - served) / max(min_required, 1)
                    low_load_penalty += shortfall_pct * PENALTY_LOW_LOAD * n_flights

            total_seats += capacity
            total_pax += served
            revenue += served * price
            cost += n_flights * op_cost

        # Fleet over-capacity penalty
        fleet_used = self._fleet_usage_today(day)
        over_cap_penalty = 0.0
        if fleet_used > self._fleet_daily_minutes:
            over_cap_penalty = (
                (fleet_used - self._fleet_daily_minutes) / 60.0
            ) * PENALTY_OVER_CAPACITY

        return revenue - cost - over_cap_penalty - low_load_penalty

    def _fleet_usage_today(self, day: int) -> int:
        """Compute total block minutes used on ``day``."""
        total = 0
        for i, rk in enumerate(self.route_keys):
            total += self._allocated[i, day] * self._route_info[rk]["block_time_minutes"]
        return total

    # ------------------------------------------------------------------
    # Internal: demand
    # ------------------------------------------------------------------

    def _ensure_demand(self) -> dict[str, np.ndarray]:
        """Ensure demand data is available, generating synthetic if needed."""
        if self._demand_forecasts:
            result: dict[str, np.ndarray] = {}
            for rk in self.route_keys:
                arr = np.array(self._demand_forecasts[rk][:self.episode_days], dtype=np.float64)
                if len(arr) < self.episode_days:
                    pad = np.full(self.episode_days - len(arr), np.mean(arr))
                    arr = np.concatenate([arr, pad])
                result[rk] = arr
            return result

        # Synthetic demand
        _rng = self._rng
        result = {}
        for rk in self.route_keys:
            route = self._route_info[rk]
            base = route.get("seat_capacity", self._seats_per_flight) * 2.5
            daily: list[float] = []
            for d in range(self.episode_days):
                dow = (self._start_date + timedelta(days=d)).weekday()
                weekend_mul = 1.3 if dow >= 5 else 1.0
                noise = _rng.normal(0, base * 0.15)
                val = max(10.0, base * weekend_mul + noise)
                daily.append(round(val, 1))
            result[rk] = np.array(daily, dtype=np.float64)
        return result

    # ------------------------------------------------------------------
    # Public helpers
    # ------------------------------------------------------------------

    def get_action_size(self) -> int:
        """Return the number of discrete actions (3^N)."""
        return 3 ** self.num_routes

    def get_state_size(self) -> int:
        """Return the dimensionality of the observation vector."""
        return 3 * self.num_routes + 8


# ===================================================================
# DQN Agent (self-contained, no stable-baselines3 dependency)
# ===================================================================

class DQNAgent:
    """Deep Q-Network agent with experience replay and target network.

    Implementation uses numpy + a lightweight neural-network helper built
    from numpy matrix operations (no PyTorch / TensorFlow dependency).
    For larger state/action spaces, consider replacing the internal MLP
    with a proper DL framework.

    Parameters
    ----------
    state_size : int
        Dimensionality of observation vector.
    action_size : int
        Number of discrete actions.
    hidden_layers : list[int]
        Sizes of hidden layers (default [128, 64]).
    learning_rate : float
        Adam-like step size (default 0.001).
    discount_factor : float
        Gamma (default 0.99).
    epsilon_start : float
        Initial exploration probability.
    epsilon_min : float
        Minimum epsilon after decay.
    epsilon_decay : float
        Multiplicative decay factor per step.
    batch_size : int
        Mini-batch size for training.
    replay_size : int
        Maximum replay buffer capacity.
    target_update_freq : int
        Steps between target network updates.
    seed : int, optional
        Random seed.
    """

    def __init__(
        self,
        state_size: int,
        action_size: int,
        hidden_layers: list[int] | None = None,
        learning_rate: float = DEFAULT_LEARNING_RATE,
        discount_factor: float = DEFAULT_DISCOUNT_FACTOR,
        epsilon_start: float = DEFAULT_EPSILON_START,
        epsilon_min: float = DEFAULT_EPSILON_MIN,
        epsilon_decay: float = DEFAULT_EPSILON_DECAY,
        batch_size: int = DEFAULT_BATCH_SIZE,
        replay_size: int = DEFAULT_REPLAY_SIZE,
        target_update_freq: int = DEFAULT_TARGET_UPDATE_FREQ,
        seed: int | None = _SEED,
    ) -> None:
        self.state_size = state_size
        self.action_size = action_size
        self.hidden_layers = hidden_layers or [128, 64]
        self.lr = learning_rate
        self.gamma = discount_factor
        self.epsilon = epsilon_start
        self.epsilon_min = epsilon_min
        self.epsilon_decay = epsilon_decay
        self.batch_size = batch_size
        self.target_update_freq = target_update_freq

        if seed is not None:
            np.random.seed(seed)
        self._rng = np.random.default_rng(seed)

        # --- Build two Q-networks (online + target) ---
        self._online = self._build_network()
        self._target = deepcopy(self._online)

        # --- Replay buffer ---
        self._buffer: list[tuple[np.ndarray, int, float, np.ndarray, bool]] = []
        self._buffer_ptr = 0
        self._replay_size = replay_size

        # --- Training counter ---
        self._step_counter = 0

    # ------------------------------------------------------------------
    # Network construction
    # ------------------------------------------------------------------

    def _build_network(self) -> dict[str, Any]:
        """Build a simple 2-hidden-layer MLP with He initialisation.

        Returns a dict of parameter matrices:
            W1 (hidden[0] x state), b1, W2 (hidden[1] x hidden[0]), b2,
            W3 (action x hidden[1]), b3.
        """
        layers = [self.state_size] + list(self.hidden_layers) + [self.action_size]
        params: dict[str, Any] = {}
        for i in range(len(layers) - 1):
            fan_in = layers[i]
            fan_out = layers[i + 1]
            # He initialisation
            std = np.sqrt(2.0 / fan_in)
            params[f"W{i+1}"] = self._rng.normal(0, std, (fan_out, fan_in)).astype(np.float64)
            params[f"b{i+1}"] = np.zeros((fan_out, 1), dtype=np.float64)
        # Adam state
        params["m"] = {k: np.zeros_like(v) for k, v in params.items() if k.startswith("W") or k.startswith("b")}
        params["v"] = {k: np.zeros_like(v) for k, v in params.items() if k.startswith("W") or k.startswith("b")}
        params["t"] = 0
        return params

    @staticmethod
    def _forward(params: dict[str, Any], x: np.ndarray) -> np.ndarray:
        """Forward pass.  x shape = (batch, state_size).  Returns Q-values."""
        a = x.T  # (state_size, batch)
        layer = 1
        while f"W{layer}" in params:
            W = params[f"W{layer}"]
            b = params[f"b{layer}"]
            z = np.dot(W, a) + b
            # ReLU for hidden, identity for output
            if f"W{layer+1}" in params:
                a = np.maximum(0, z)  # ReLU
            else:
                a = z  # linear output
            layer += 1
        return a.T  # (batch, action_size)

    @staticmethod
    def _forward_one(params: dict[str, Any], x: np.ndarray) -> np.ndarray:
        """Forward pass for a single state. Returns Q-values (action_size,)."""
        x_batch = x.reshape(1, -1)
        qs = DQNAgent._forward(params, x_batch)
        return qs.ravel()

    # ------------------------------------------------------------------
    # Core RL methods
    # ------------------------------------------------------------------

    def select_action(self, state: np.ndarray, training: bool = True) -> int:
        """Epsilon-greedy action selection.

        Parameters
        ----------
        state : np.ndarray
            Observation vector.
        training : bool
            If True, uses epsilon-greedy.  If False, always greedy.

        Returns
        -------
        int
            Action index.
        """
        if training and self._rng.random() < self.epsilon:
            return self._rng.integers(0, self.action_size)
        q_values = self._forward_one(self._online, state)
        return int(np.argmax(q_values))

    def store_transition(
        self,
        state: np.ndarray,
        action: int,
        reward: float,
        next_state: np.ndarray,
        terminated: bool,
    ) -> None:
        """Push a transition into the replay buffer."""
        if len(self._buffer) < self._replay_size:
            self._buffer.append((state, action, reward, next_state, terminated))
        else:
            self._buffer[self._buffer_ptr] = (state, action, reward, next_state, terminated)
            self._buffer_ptr = (self._buffer_ptr + 1) % self._replay_size

    def train(self) -> float | None:
        """Perform one gradient step from a random mini-batch.

        Returns the TD loss (float) or ``None`` if buffer too small.
        """
        if len(self._buffer) < self.batch_size:
            return None
        self._step_counter += 1

        # Sample mini-batch
        indices = self._rng.choice(len(self._buffer), size=self.batch_size, replace=False)
        states_b = np.array([self._buffer[i][0] for i in indices], dtype=np.float64)
        actions_b = np.array([self._buffer[i][1] for i in indices], dtype=np.int32)
        rewards_b = np.array([self._buffer[i][2] for i in indices], dtype=np.float64)
        next_states_b = np.array([self._buffer[i][3] for i in indices], dtype=np.float64)
        dones_b = np.array([self._buffer[i][4] for i in indices], dtype=np.float64)

        # Current Q-values
        q_online = self._forward(self._online, states_b)  # (batch, actions)

        # Target Q-values (using target network for stability)
        q_target_next = self._forward(self._target, next_states_b)  # (batch, actions)
        max_q_next = np.max(q_target_next, axis=1)  # (batch,)

        targets = rewards_b + self.gamma * max_q_next * (1.0 - dones_b)  # (batch,)

        # Compute TD error and gradient for the output layer
        q_pred = q_online[np.arange(self.batch_size), actions_b]  # (batch,)
        td_errors = targets - q_pred  # (batch,)

        # --- Backpropagation ---
        # We use a simplified approach: backprop through the last layer,
        # then gradients for earlier layers.

        # Forward pass activations
        x = states_b.T  # (state, batch)
        a_layers = [x]
        z_layers: list[np.ndarray] = []

        layer = 1
        curr_a = x
        while f"W{layer}" in self._online:
            W = self._online[f"W{layer}"]
            b = self._online[f"b{layer}"]
            z = np.dot(W, curr_a) + b  # (out, batch)
            z_layers.append(z)
            if f"W{layer+1}" in self._online:
                curr_a = np.maximum(0, z)  # ReLU
            else:
                curr_a = z  # output layer
            a_layers.append(curr_a)
            layer += 1

        # Gradient of output layer
        # dL/d(output)_i = 0 for non-selected actions
        # dL/d(output)_{a_i} = -(target_i - Q(s_i,a_i)) = -td_error_i
        output_grad = np.zeros_like(a_layers[-1])  # (action, batch)
        output_grad[actions_b, np.arange(self.batch_size)] = -td_errors

        # Backprop through output layer (linear)
        grad = output_grad  # (action, batch)

        # Apply gradients to the output layer weights
        last_W_key = f"W{layer-1}"
        last_b_key = f"b{layer-1}"
        prev_a = a_layers[-2]  # (hidden, batch)
        dW_last = np.dot(grad, prev_a.T) / self.batch_size  # (action, hidden)
        db_last = np.mean(grad, axis=1, keepdims=True)

        # Backprop through hidden layers
        all_dW = {last_W_key: dW_last}
        all_db = {last_b_key: db_last}

        # If we have hidden layers, backprop through them
        grad = np.dot(self._online[last_W_key].T, grad)  # (hidden, batch) -- propagate signal

        for l_idx in range(layer - 2, 0, -1):
            z = z_layers[l_idx - 1]  # pre-activation for this hidden layer
            # ReLU derivative: 1 if z > 0 else 0
            grad = grad * (z > 0).astype(np.float64)

            prev_a_i = a_layers[l_idx - 1]  # input to this layer
            Wk = f"W{l_idx}"
            bk = f"b{l_idx}"
            all_dW[Wk] = np.dot(grad, prev_a_i.T) / self.batch_size
            all_db[bk] = np.mean(grad, axis=1, keepdims=True)

            if l_idx > 1:
                grad = np.dot(self._online[Wk].T, grad)

        # --- Adam update ---
        self._adam_step(all_dW, all_db)

        # --- Target network soft update ---
        if self._step_counter % self.target_update_freq == 0:
            self._soft_update_target()

        # --- Decay epsilon ---
        self.epsilon = max(self.epsilon_min, self.epsilon * self.epsilon_decay)

        return float(np.mean(td_errors ** 2))

    def _adam_step(
        self, dW: dict[str, np.ndarray], db: dict[str, np.ndarray]
    ) -> None:
        """Apply Adam updates to the online network."""
        self._online["t"] += 1
        t = self._online["t"]
        beta1, beta2, eps = 0.9, 0.999, 1e-8

        all_grads = {**dW, **db}
        for name, grad in all_grads.items():
            self._online["m"][name] = beta1 * self._online["m"][name] + (1 - beta1) * grad
            self._online["v"][name] = beta2 * self._online["v"][name] + (1 - beta2) * (grad ** 2)
            m_hat = self._online["m"][name] / (1 - beta1 ** t)
            v_hat = self._online["v"][name] / (1 - beta2 ** t)
            self._online[name] -= self.lr * m_hat / (np.sqrt(v_hat) + eps)

    def _soft_update_target(self, tau: float = 0.01) -> None:
        """Polyak averaging: target = tau * online + (1-tau) * target."""
        for key in self._online:
            if key.startswith("W") or key.startswith("b"):
                self._target[key] = (
                    tau * self._online[key] + (1 - tau) * self._target[key]
                )

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save(self, path: str | Path) -> None:
        """Save agent parameters (online network + hyper-params)."""
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "online": {k: v for k, v in self._online.items() if k in ("W1", "b1", "W2", "b2", "W3", "b3")},
            "target": {k: v for k, v in self._target.items() if k in ("W1", "b1", "W2", "b2", "W3", "b3")},
            "state_size": self.state_size,
            "action_size": self.action_size,
            "hidden_layers": self.hidden_layers,
            "lr": self.lr,
            "gamma": self.gamma,
            "epsilon": self.epsilon,
            "epsilon_min": self.epsilon_min,
            "epsilon_decay": self.epsilon_decay,
            "batch_size": self.batch_size,
            "step_counter": self._step_counter,
        }
        with open(path, "wb") as f:
            pickle.dump(payload, f, protocol=pickle.HIGHEST_PROTOCOL)
        logger.info("DQN agent saved to %s (step %d)", path, self._step_counter)

    @classmethod
    def load(cls, path: str | Path) -> "DQNAgent":
        """Load a saved agent."""
        path = Path(path)
        payload = load_pickle_verified(str(path))
        agent = cls(
            state_size=payload["state_size"],
            action_size=payload["action_size"],
            hidden_layers=payload["hidden_layers"],
            learning_rate=payload["lr"],
            discount_factor=payload["gamma"],
            epsilon_start=payload["epsilon"],
            epsilon_min=payload["epsilon_min"],
            epsilon_decay=payload["epsilon_decay"],
            batch_size=payload["batch_size"],
        )
        agent._online = {
            **agent._online,
            **{k: payload["online"][k] for k in ("W1", "b1", "W2", "b2", "W3", "b3") if k in payload["online"]},
        }
        agent._target = {
            **agent._target,
            **{k: payload["target"][k] for k in ("W1", "b1", "W2", "b2", "W3", "b3") if k in payload["target"]},
        }
        agent._step_counter = payload["step_counter"]
        agent.epsilon = payload["epsilon"]
        logger.info("DQN agent loaded from %s", path)
        return agent


# ===================================================================
# Training Loop
# ===================================================================

@dataclass
class TrainingResult:
    """Summary of a training run."""

    agent: DQNAgent
    total_episodes: int
    total_steps: int
    episode_rewards: list[float]
    avg_reward_last_10: float
    final_epsilon: float


def train_rl_agent(
    env: FlightSchedulingEnv,
    agent: DQNAgent | None = None,
    episodes: int = 200,
    verbose: bool = True,
    log_interval: int = 20,
) -> TrainingResult:
    """Train a DQN agent on the flight scheduling environment.

    Parameters
    ----------
    env : FlightSchedulingEnv
        The Gymnasium environment.
    agent : DQNAgent, optional
        Pre-constructed agent.  If ``None``, one is created from the env.
    episodes : int
        Number of episodes to train.
    verbose : bool
        Print progress.
    log_interval : int
        Episodes between log messages.

    Returns
    -------
    TrainingResult
    """
    if agent is None:
        agent = DQNAgent(
            state_size=env.get_state_size(),
            action_size=env.get_action_size(),
        )

    episode_rewards: list[float] = []

    for ep in range(episodes):
        state, _info = env.reset()
        terminated = False
        truncated = False
        ep_reward = 0.0

        while not terminated and not truncated:
            action = agent.select_action(state, training=True)
            next_state, reward, terminated, truncated, _info = env.step(action)
            agent.store_transition(state, action, reward, next_state, terminated)
            loss = agent.train()
            state = next_state
            ep_reward += reward

        episode_rewards.append(ep_reward)

        if verbose and (ep + 1) % log_interval == 0:
            avg = np.mean(episode_rewards[-log_interval:])
            logger.info(
                "Episode %4d/%d | Reward=%10.1f | Avg(last %d)=%10.1f | Epsilon=%.4f",
                ep + 1, episodes, ep_reward, log_interval, avg, agent.epsilon,
            )

    avg_last_10 = float(np.mean(episode_rewards[-10:])) if len(episode_rewards) >= 10 else 0.0

    if verbose:
        logger.info(
            "Training complete: %d episodes, avg reward (last 10) = %.1f",
            episodes, avg_last_10,
        )

    return TrainingResult(
        agent=agent,
        total_episodes=episodes,
        total_steps=agent._step_counter,
        episode_rewards=episode_rewards,
        avg_reward_last_10=avg_last_10,
        final_epsilon=agent.epsilon,
    )


# ===================================================================
# Policy Evaluation
# ===================================================================

@dataclass
class EvaluationResult:
    """Metrics from evaluating a scheduling policy over one episode."""

    total_revenue: float
    total_cost: float
    profit: float
    total_flights: int
    total_passengers: float
    avg_load_factor: float
    fleet_utilisation: float   # fraction of available fleet minutes used
    daily_metrics: list[dict[str, Any]] = field(default_factory=list)
    plan: dict[str, list[int]] = field(default_factory=dict)


def evaluate_policy(
    env: FlightSchedulingEnv,
    agent: DQNAgent | None = None,
    strategy: str = "rl",
    greedy_plan: dict[str, list[int]] | None = None,
    ilp_plan: dict[str, list[int]] | None = None,
) -> EvaluationResult:
    """Evaluate a scheduling policy on one full episode.

    Parameters
    ----------
    env : FlightSchedulingEnv
        Environment (will be reset).
    agent : DQNAgent, optional
        Trained DQN agent.  Required for ``strategy="rl"``.
    strategy : str
        One of ``"rl"``, ``"greedy"``, ``"ilp"``.
    greedy_plan : dict, optional
        Pre-computed greedy plan (route_key -> [flights_day1, ...]).
    ilp_plan : dict, optional
        Pre-computed ILP plan.

    Returns
    -------
    EvaluationResult
    """
    state, _info = env.reset()
    terminated = False
    truncated = False
    ep_reward = 0.0

    daily: list[dict[str, Any]] = []
    plan: dict[str, list[int]] = {rk: [] for rk in env.route_keys}

    while not terminated and not truncated:
        day = env._current_day

        if strategy == "rl" and agent is not None:
            action = agent.select_action(state, training=False)
        elif strategy == "greedy" and greedy_plan is not None:
            deltas = _greedy_action_delta(env, day, greedy_plan)
            action = _encode_action(deltas)
        elif strategy == "ilp" and ilp_plan is not None:
            deltas = _ilp_action_delta(env, day, ilp_plan)
            action = _encode_action(deltas)
        else:
            # Random fallback
            action = 0

        next_state, reward, terminated, truncated, info = env.step(action)
        ep_reward += reward
        state = next_state

        # Collect per-day stats
        daily.append({
            "day": day,
            "reward": round(reward, 2),
            "fleet_used": info.get("fleet_usage", 0),
            "total_flights_so_far": info.get("total_flights", 0),
        })

        for i, rk in enumerate(env.route_keys):
            plan[rk].append(int(env._allocated[i, day]))

    # Compute aggregate metrics
    total_revenue = 0.0
    total_cost = 0.0
    total_passengers = 0.0
    total_flights = 0

    for i, rk in enumerate(env.route_keys):
        route = env._route_info[rk]
        seats = route["seat_capacity"]
        price = route["avg_ticket_price_cny"]
        op_cost = route["operating_cost_per_flight_cny"]
        demand_arr = env._demand[rk]

        for d in range(env.episode_days):
            n = plan[rk][d]
            total_flights += n
            cap = n * seats
            served = min(demand_arr[d], cap)
            if n > 0:
                served = max(served, n * env._min_pax_per_flight)
            served = min(served, cap)
            total_passengers += served
            total_revenue += served * price
            total_cost += n * op_cost

    profit = total_revenue - total_cost
    max_pax = total_flights * env._seats_per_flight
    avg_lf = total_passengers / max_pax if max_pax > 0 else 0.0
    max_fleet = env._fleet_daily_minutes * env.episode_days
    fleet_used_total = sum(d["fleet_used"] for d in daily)
    fleet_util = fleet_used_total / max_fleet if max_fleet > 0 else 0.0

    return EvaluationResult(
        total_revenue=round(total_revenue, 2),
        total_cost=round(total_cost, 2),
        profit=round(profit, 2),
        total_flights=total_flights,
        total_passengers=round(total_passengers, 2),
        avg_load_factor=round(avg_lf, 4),
        fleet_utilisation=round(fleet_util, 4),
        daily_metrics=daily,
        plan=plan,
    )


def _greedy_action_delta(
    env: FlightSchedulingEnv, day: int, greedy_plan: dict[str, list[int]]
) -> list[int]:
    """Translate a greedy plan into per-route deltas for the current day."""
    deltas = []
    for i, rk in enumerate(env.route_keys):
        target = greedy_plan[rk][day] if rk in greedy_plan and day < len(greedy_plan.get(rk, [])) else 0
        prev = env._allocated[i, day - 1] if day > 0 else 0
        d = target - prev
        deltas.append(max(-1, min(1, d)))
    return deltas


def _ilp_action_delta(
    env: FlightSchedulingEnv, day: int, ilp_plan: dict[str, list[int]]
) -> list[int]:
    """Translate an ILP plan into per-route deltas (same logic)."""
    return _greedy_action_delta(env, day, ilp_plan)


# ===================================================================
# Strategy Comparison
# ===================================================================

@dataclass
class ComparisonReport:
    """Comparison of RL vs ILP vs Greedy."""

    rl: EvaluationResult | None
    ilp: EvaluationResult | None
    greedy: EvaluationResult | None
    winner: str
    summary: dict[str, Any]


def compare_strategies(
    env: FlightSchedulingEnv,
    agent: DQNAgent | None = None,
    ilp_plan: dict[str, list[int]] | None = None,
    greedy_plan: dict[str, list[int]] | None = None,
) -> ComparisonReport:
    """Evaluate RL, ILP, and Greedy on the same environment.

    Parameters
    ----------
    env : FlightSchedulingEnv
        A fresh environment (will be reset for each strategy).
    agent : DQNAgent, optional
        Trained RL agent.
    ilp_plan : dict, optional
        ILP-optimised plan.
    greedy_plan : dict, optional
        Greedy baseline plan.

    Returns
    -------
    ComparisonReport
        Structured result with per-strategy metrics and a winner.
    """
    rl_result: EvaluationResult | None = None
    ilp_result: EvaluationResult | None = None
    greedy_result: EvaluationResult | None = None

    if agent is not None:
        env_rl = deepcopy(env)
        rl_result = evaluate_policy(env_rl, agent=agent, strategy="rl")

    if ilp_plan is not None:
        env_ilp = deepcopy(env)
        ilp_result = evaluate_policy(
            env_ilp, strategy="ilp", ilp_plan=ilp_plan,
        )

    if greedy_plan is not None:
        env_greedy = deepcopy(env)
        greedy_result = evaluate_policy(
            env_greedy, strategy="greedy", greedy_plan=greedy_plan,
        )

    # Determine winner by profit
    candidates = []
    if rl_result is not None:
        candidates.append(("RL", rl_result.profit))
    if ilp_result is not None:
        candidates.append(("ILP", ilp_result.profit))
    if greedy_result is not None:
        candidates.append(("Greedy", greedy_result.profit))

    winner = max(candidates, key=lambda x: x[1])[0] if candidates else "N/A"

    summary = {
        "rl_profit": rl_result.profit if rl_result else None,
        "ilp_profit": ilp_result.profit if ilp_result else None,
        "greedy_profit": greedy_result.profit if greedy_result else None,
        "winner": winner,
    }

    logger.info(
        "Strategy comparison -- RL: %s, ILP: %s, Greedy: %s => Winner: %s",
        f"{rl_result.profit:,.0f}" if rl_result else "N/A",
        f"{ilp_result.profit:,.0f}" if ilp_result else "N/A",
        f"{greedy_result.profit:,.0f}" if greedy_result else "N/A",
        winner,
    )

    return ComparisonReport(
        rl=rl_result,
        ilp=ilp_result,
        greedy=greedy_result,
        winner=winner,
        summary=summary,
    )


def comparison_report_text(report: ComparisonReport) -> str:
    """Render a ComparisonReport as a human-readable text block."""
    lines = [
        "=" * 72,
        "  FLIGHT SCHEDULING STRATEGY COMPARISON",
        "=" * 72,
        "",
        f"  {'Metric':<28} {'RL':>12} {'ILP':>12} {'Greedy':>12}",
        f"  {'-'*28} {'-'*12} {'-'*12} {'-'*12}",
    ]

    def _val(r: EvaluationResult | None, attr: str) -> str:
        if r is None:
            return "       N/A"
        v = getattr(r, attr, 0)
        if isinstance(v, float):
            return f"{v:>12,.0f}" if attr != "avg_load_factor" else f"{v:>12.2%}"
        return f"{v:>12}"

    for label, attr, fmt in [
        ("Profit (CNY)", "profit", "float"),
        ("Total Revenue (CNY)", "total_revenue", "float"),
        ("Total Cost (CNY)", "total_cost", "float"),
        ("Total Flights", "total_flights", "int"),
        ("Avg Load Factor", "avg_load_factor", "pct"),
        ("Fleet Utilisation", "fleet_utilisation", "pct"),
    ]:
        lines.append(
            f"  {label:<28} {_val(report.rl, attr)}"
            f" {_val(report.ilp, attr)} {_val(report.greedy, attr)}"
        )

    lines.extend([
        "",
        f"  Winner: {report.winner}",
        "",
        "-" * 72,
    ])

    return "\n".join(lines)


# ===================================================================
# Utility: build environment from existing CapacityOptimizer data
# ===================================================================

def build_env_from_optimizer(
    route_keys: list[str],
    route_info: dict[str, Any],
    demand_forecasts: dict[str, list[float]],
    fleet_size: int = 50,
    daily_hours: float = 10.0,
    start_date: str | date = "2026-06-01",
) -> FlightSchedulingEnv:
    """Construct a ``FlightSchedulingEnv`` from CapacityOptimizer-compatible data.

    This bridges the existing Phase 3 data structures to the Phase 4 RL env.

    Parameters
    ----------
    route_keys : list[str]
        Ordered route keys.
    route_info : dict
        RouteInfo-compatible dict (or a dict of ``RouteInfo`` objects).
    demand_forecasts : dict[str, list[float]]
        Demand forecasts per route (list of daily values).
    fleet_size : int
        Number of aircraft.
    daily_hours : float
        Hours per aircraft per day.
    start_date : str or date
        First day of the schedule.

    Returns
    -------
    FlightSchedulingEnv
    """
    fleet_minutes = int(fleet_size * daily_hours * 60)

    # Normalise route_info to plain dicts
    normalised: dict[str, dict[str, Any]] = {}
    for rk in route_keys:
        ri = route_info[rk]
        if hasattr(ri, "avg_ticket_price_cny"):
            # RouteInfo object from CapacityOptimizer
            normalised[rk] = {
                "avg_ticket_price_cny": ri.avg_ticket_price_cny,
                "operating_cost_per_flight_cny": ri.operating_cost_per_flight_cny,
                "block_time_minutes": ri.block_time_minutes,
                "seat_capacity": getattr(ri, "seat_capacity", DEFAULT_SEATS_PER_FLIGHT),
            }
        elif isinstance(ri, dict):
            normalised[rk] = {
                "avg_ticket_price_cny": ri["avg_ticket_price_cny"],
                "operating_cost_per_flight_cny": ri["operating_cost_per_flight_cny"],
                "block_time_minutes": ri["block_time_minutes"],
                "seat_capacity": ri.get("seat_capacity", DEFAULT_SEATS_PER_FLIGHT),
            }
        else:
            raise TypeError(f"Unsupported route_info type for {rk}: {type(ri)}")

    if isinstance(start_date, str):
        start_date = datetime.strptime(start_date, "%Y-%m-%d").date()

    return FlightSchedulingEnv(
        route_keys=route_keys,
        route_info=normalised,
        demand_forecasts=demand_forecasts,
        fleet_daily_minutes=fleet_minutes,
        start_date=start_date,
    )
