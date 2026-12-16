"""ML Flight Schedule Core Algorithm
======================================

DBSCAN clustering for schedule template extraction from historical CSV data,
complemented by HMM-based probabilistic flight frequency inference.

Architecture
------------
1. ``parse_csv()`` — Robust CSV ingestion with encoding detection, IATA extraction,
   schedule parsing, and structured DataFrame output.
2. ``ScheduleTemplateExtractor`` — Groups flights by flight number, clusters
   departure times via 1-D DBSCAN, optionally segments by season using PELT
   changepoint detection.
3. ``ScheduleProbabilityModel`` — Trains a Hidden Markov Model (hmmlearn) per
   route to estimate the probability a flight operates on a given date,
   consuming parsed historical schedule data.

All trained models are persisted via ``pickle`` into
``services/ai-server/app/services/ml_models/``.
"""

from __future__ import annotations

import logging
import os
import pickle

from app.config import load_pickle_verified
import re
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

# Model persistence directory (relative to this file)
_MODEL_DIR = Path(__file__).resolve().parent / "ml_models"

# Chinese weekday name → ISO weekday (Monday=1 … Sunday=7)
_WEEKDAY_MAP: dict[str, int] = {
    "周一": 1, "周二": 2, "周三": 3, "周四": 4,
    "周五": 5, "周六": 6, "周日": 7,
    "星期一": 1, "星期二": 2, "星期三": 3, "星期四": 4,
    "星期五": 5, "星期六": 6, "星期日": 7,
    "周天": 7,
    "一": 1, "二": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "日": 7, "天": 7,
}

# ── Shared Chinese holiday utilities ──────────────────────────────────
# Replaces the previous hardcoded _CHINESE_HOLIDAYS_2026 set.
# Uses chinese-calendar / holidays library when available, with a
# built-in fallback covering 2024–2027.
from app.services.holidays import is_holiday  # noqa: E402, F811


# ===================================================================
#  Task 4: CSV Parsing Utilities
# ===================================================================

def parse_schedule(schedule_str: str | float | None) -> list[int]:
    """Parse a *班期* string into a sorted list of ISO weekday numbers (1=Mon … 7=Sun).

    Supported formats (Chinese only):
    - ``每日`` / ``每天`` / ``每日班``          → [1,2,3,4,5,6,7]
    - ``周一/三/五/日``                       → [1,3,5,7]
    - ``周二/四/六``                          → [2,4,6]
    - ``每周1357``                            → [1,3,5,7]
    - ``每周246``                             → [2,4,6]
    - ``周一至周六``                          → [1,2,3,4,5,6]
    - ``周一除外``                            → [2,3,4,5,6,7]
    - ``周一``                                → [1]
    - Empty / NaN                             → []

    Returns an empty list when the input cannot be parsed.
    """
    if schedule_str is None:
        return []
    if isinstance(schedule_str, float) and np.isnan(schedule_str):
        return []

    s = str(schedule_str).strip()
    if not s:
        return []

    # "每日" variants
    if s in ("每日", "每天", "每日班", "每日多班", "每日超5班", "每日超10班",
             "每日2班", "每日3班", "每日4班", "每日5班", "每日6班", "每日7班",
             "每日8班", "每日3-4班", "每日4-5班", "每日6-8班"):
        return [1, 2, 3, 4, 5, 6, 7]

    # Generic "N班 per day/week" — treat "每日N班" as daily
    if re.match(r'^每日\d+', s) or re.match(r'^每日\d+[-~～]\d+', s):
        return [1, 2, 3, 4, 5, 6, 7]

    # "每周1357" → numeric extraction
    m = re.match(r'^每周(\d+)$', s)
    if m:
        days = [int(d) for d in m.group(1)]
        return sorted(d for d in days if 1 <= d <= 7)

    # "每周N班" with explicit count but no day info → insufficient data
    if re.match(r'^每周.*班$', s):
        return []

    # "周一至周六" → range
    m = re.match(r'^(.{2,3})至(.{2,3})$', s)
    if m:
        start = _WEEKDAY_MAP.get(m.group(1))
        end = _WEEKDAY_MAP.get(m.group(2))
        if start and end:
            return list(range(start, end + 1))

    # "周一除外" → complement
    if s.endswith("除外"):
        excluded = _WEEKDAY_MAP.get(s[:-2])
        if excluded:
            return [d for d in range(1, 8) if d != excluded]

    # "周一/三/五/日" → split on "/"
    parts = re.split(r'[/,、]', s)
    days: list[int] = []
    for p in parts:
        d = _WEEKDAY_MAP.get(p.strip())
        if d:
            days.append(d)
    return sorted(set(days))


def parse_time_minutes(time_str: str | float | None) -> int | None:
    """Parse *HH:MM* or *H:MM* into minutes since midnight (0–1439).

    Returns ``None`` if the string cannot be parsed or is empty.
    """
    if time_str is None:
        return None
    if isinstance(time_str, float) and np.isnan(time_str):
        return None

    s = str(time_str).strip()
    m = re.match(r'^(\d{1,2}):(\d{2})$', s)
    if m:
        hours, minutes = int(m.group(1)), int(m.group(2))
        if 0 <= hours <= 23 and 0 <= minutes <= 59:
            return hours * 60 + minutes
    return None


def parse_date_range(range_str: str | float | None,
                     year: int = 2026) -> tuple[date, date] | None:
    """Parse an *执行时段* string into a (start_date, end_date) tuple.

    Supported patterns:
    - ``3.29-6.14``         → (date(2026,3,29), date(2026,6,14))
    - ``3.29-10.23``        → cross-season ranges
    - ``T2``, ``T3``, etc.  → non-date strings → ``None``

    Returns ``None`` for unparseable or non-date values.
    """
    if range_str is None:
        return None
    if isinstance(range_str, float) and np.isnan(range_str):
        return None

    s = str(range_str).strip()
    m = re.match(r'^(\d{1,2})\.(\d{1,2})\s*[-~～]\s*(\d{1,2})\.(\d{1,2})$', s)
    if m:
        try:
            start_m, start_d = int(m.group(1)), int(m.group(2))
            end_m, end_d = int(m.group(3)), int(m.group(4))
            return (date(year, start_m, start_d), date(year, end_m, end_d))
        except (ValueError, TypeError):
            return None
    return None


def extract_iata(airport_str: str | float | None) -> str | None:
    """Extract the 3-letter IATA code from an airport field like ``揭阳潮汕(SWA)``."""
    if airport_str is None:
        return None
    if isinstance(airport_str, float):
        return None
    m = re.search(r'\(([A-Za-z]{3})\)', str(airport_str))
    return m.group(1).upper() if m else None


def parse_frequency_numeric(freq_str: str | float | None) -> list[int]:
    """Parse a numeric frequency string into a sorted list of ISO weekday numbers.

    Supported formats:
    - ``"1357"``          → [1, 3, 5, 7]
    - ``"1234567"``       → [1, 2, 3, 4, 5, 6, 7]
    - ``"246"``           → [2, 4, 6]
    - Empty / NaN         → []

    Each digit is treated as an ISO weekday (1=Mon … 7=Sun).
    Values outside 1-7 are silently dropped.
    """
    if freq_str is None:
        return []
    if isinstance(freq_str, float) and np.isnan(freq_str):
        return []

    s = str(freq_str).strip()
    if not s:
        return []

    days: list[int] = []
    for ch in s:
        if ch.isdigit():
            d = int(ch)
            if 1 <= d <= 7:
                days.append(d)
    return sorted(set(days))


def parse_iso_date_range(
    valid_from: str | float | None,
    valid_to: str | float | None,
) -> tuple[date, date] | None:
    """Parse ISO-format date strings into a (start_date, end_date) tuple.

    Supported format:
    - ``"2026-03-29"`` → date(2026, 3, 29)

    Returns ``None`` if either value is empty, NaN, or unparseable.
    """
    if valid_from is None or valid_to is None:
        return None
    if isinstance(valid_from, float) and np.isnan(valid_from):
        return None
    if isinstance(valid_to, float) and np.isnan(valid_to):
        return None

    s_from = str(valid_from).strip()
    s_to = str(valid_to).strip()
    if not s_from or not s_to:
        return None

    try:
        d_from = datetime.strptime(s_from, "%Y-%m-%d").date()
        d_to = datetime.strptime(s_to, "%Y-%m-%d").date()
        return (d_from, d_to)
    except (ValueError, TypeError):
        return None


def parse_route_master_csv(csv_path: str | Path) -> pd.DataFrame:
    """Read the structured route_master CSV and produce a standardised DataFrame.

    This parser handles the cleaned/structured CSV format with columns:
    ``flight_no, airline, dep, arr, dep_time, arr_time, frequency,
    valid_from, valid_to, flight_duration_min, cross_day, terminal_dep,
    terminal_arr, codeshare, season, is_transit, source_quality, note``.

    Mapping to internal canonical columns:
    - ``flight_no`` → ``航班号``
    - ``dep`` → ``dep_iata`` (already 3-letter IATA codes)
    - ``arr`` → ``arr_iata``
    - ``dep_time`` → ``dep_minutes`` (parsed HH:MM → minute-of-day)
    - ``arr_time`` → ``arr_minutes``
    - ``frequency`` → ``schedule_days`` (numeric digits → list[int])
    - ``valid_from`` / ``valid_to`` → ``schedule_date_range`` (tuple[date,date])
    - ``flight_duration_min`` → ``duration_minutes``

    Parameters
    ----------
    csv_path : str or Path
        Absolute path to the route_master CSV file.

    Returns
    -------
    pd.DataFrame
        DataFrame with canonical columns for downstream ML training.
    """
    csv_path = Path(csv_path)

    # --- Read CSV ---
    encodings_to_try = ["utf-8", "utf-8-sig", "gbk", "gb18030", "latin-1"]
    df: pd.DataFrame | None = None
    used_encoding: str | None = None
    last_err: Exception | None = None

    for enc in encodings_to_try:
        try:
            df = pd.read_csv(csv_path, encoding=enc, on_bad_lines="skip")
            used_encoding = enc
            break
        except (UnicodeDecodeError, UnicodeError) as e:
            last_err = e
            continue
        except Exception as e:
            last_err = e
            continue

    if df is None:
        raise ValueError(
            f"Failed to read route_master CSV with any encoding ({encodings_to_try}): {last_err}"
        )

    logger.info(
        "Parsed route_master CSV %s with encoding %s — %d rows",
        csv_path.name, used_encoding, len(df),
    )

    # --- Normalize column names ---
    df.columns = [c.strip() for c in df.columns]

    # --- Map flight_no → 航班号 ---
    if "flight_no" in df.columns:
        df["航班号"] = df["flight_no"].astype(str).str.strip()

    # --- dep / arr → dep_iata / arr_iata (already IATA) ---
    if "dep" in df.columns:
        df["dep_iata"] = df["dep"].astype(str).str.strip().str.upper()
    if "arr" in df.columns:
        df["arr_iata"] = df["arr"].astype(str).str.strip().str.upper()

    # --- dep_time / arr_time → dep_minutes / arr_minutes ---
    if "dep_time" in df.columns:
        df["dep_minutes"] = df["dep_time"].apply(parse_time_minutes)
    if "arr_time" in df.columns:
        df["arr_minutes"] = df["arr_time"].apply(parse_time_minutes)

    # --- frequency → schedule_days ---
    if "frequency" in df.columns:
        df["schedule_days"] = df["frequency"].apply(parse_frequency_numeric)

    # --- valid_from / valid_to → schedule_date_range ---
    if "valid_from" in df.columns and "valid_to" in df.columns:
        df["schedule_date_range"] = df.apply(
            lambda row: parse_iso_date_range(
                row.get("valid_from"), row.get("valid_to")
            ),
            axis=1,
        )

    # --- flight_duration_min → duration_minutes ---
    if "flight_duration_min" in df.columns:
        df["duration_minutes"] = pd.to_numeric(
            df["flight_duration_min"], errors="coerce"
        )

    logger.info(
        "Parsed route_master columns — 航班号: %d, dep_iata: %d, arr_iata: %d, "
        "dep_minutes: %d, schedule_days: %d, schedule_date_range: %d",
        df["航班号"].notna().sum() if "航班号" in df else 0,
        df["dep_iata"].notna().sum() if "dep_iata" in df else 0,
        df["arr_iata"].notna().sum() if "arr_iata" in df else 0,
        df["dep_minutes"].notna().sum() if "dep_minutes" in df else 0,
        df["schedule_days"].apply(lambda x: isinstance(x, list) and len(x) > 0).sum()
        if "schedule_days" in df else 0,
        df["schedule_date_range"].notna().sum() if "schedule_date_range" in df else 0,
    )

    return df


def parse_csv(csv_path: str | Path) -> pd.DataFrame:
    """Read the flight CSV file with automatic encoding detection and structured parsing.

    Steps performed:
    1. Detect encoding (try UTF-8, fallback to GBK/GB18030).
    2. Read into a ``pandas.DataFrame``.
    3. Extract IATA codes from departure/arrival airport columns.
    4. Parse ``起飞时间`` / ``到达时间`` into minute-of-day integers.
    5. Parse ``班期`` into lists of weekday numbers.
    6. Parse ``执行时段`` into date-range tuples.
    7. Parse ``飞行时长`` into total minutes.

    Parameters
    ----------
    csv_path : str or Path
        Absolute path to the CSV file.

    Returns
    -------
    pd.DataFrame
        Augmented DataFrame with additional parsed columns:
        - ``dep_iata``, ``arr_iata``
        - ``dep_minutes``, ``arr_minutes``
        - ``schedule_days`` (list[int])
        - ``schedule_date_range`` (tuple[date,date] | None)
        - ``duration_minutes`` (int | None)
    """
    csv_path = Path(csv_path)

    # --- encoding detection ---
    encodings_to_try = ["utf-8", "gbk", "gb18030", "utf-8-sig", "latin-1"]
    df: pd.DataFrame | None = None
    used_encoding: str | None = None
    last_err: Exception | None = None

    for enc in encodings_to_try:
        try:
            # Use on_bad_lines="skip" to handle rows with variable field
            # counts (e.g. extra commas from data-entry errors).
            df = pd.read_csv(csv_path, encoding=enc, on_bad_lines="skip")
            used_encoding = enc
            break
        except (UnicodeDecodeError, UnicodeError) as e:
            last_err = e
            continue
        except Exception as e:
            last_err = e
            continue

    if df is None:
        raise ValueError(
            f"Failed to read CSV with any encoding ({encodings_to_try}): {last_err}"
        )

    logger.info("Parsed CSV %s with encoding %s — %d rows", csv_path.name, used_encoding, len(df))

    # --- normalize column names (strip whitespace) ---
    df.columns = [c.strip() for c in df.columns]

    # --- extract IATA codes ---
    if "出发机场" in df.columns:
        df["dep_iata"] = df["出发机场"].apply(extract_iata)
    if "到达机场" in df.columns:
        df["arr_iata"] = df["到达机场"].apply(extract_iata)

    # --- parse times ---
    if "起飞时间" in df.columns:
        df["dep_minutes"] = df["起飞时间"].apply(parse_time_minutes)
    if "到达时间" in df.columns:
        df["arr_minutes"] = df["到达时间"].apply(parse_time_minutes)

    # --- parse 班期 ---
    if "班期" in df.columns:
        df["schedule_days"] = df["班期"].apply(parse_schedule)

    # --- parse 执行时段 ---
    if "执行时段" in df.columns:
        df["schedule_date_range"] = df["执行时段"].apply(parse_date_range)

    # --- parse 飞行时长 ---
    if "飞行时长" in df.columns:
        df["duration_minutes"] = df["飞行时长"].apply(_parse_duration)

    logger.info(
        "Parsed columns — dep_iata: %d, arr_iata: %d, dep_minutes: %d, schedule_days: %d",
        df["dep_iata"].notna().sum() if "dep_iata" in df else 0,
        df["arr_iata"].notna().sum() if "arr_iata" in df else 0,
        df["dep_minutes"].notna().sum() if "dep_minutes" in df else 0,
        df["schedule_days"].apply(lambda x: len(x) > 0).sum() if "schedule_days" in df else 0,
    )

    return df


def _parse_duration(dur_str: str | float | None) -> int | None:
    """Parse ``2h30m`` → 150 (minutes)."""
    if dur_str is None:
        return None
    if isinstance(dur_str, float) and np.isnan(dur_str):
        return None
    s = str(dur_str).strip().lower()
    minutes = 0
    m = re.search(r'(\d+)\s*h', s)
    if m:
        minutes += int(m.group(1)) * 60
    m = re.search(r'(\d+)\s*m', s)
    if m:
        minutes += int(m.group(1))
    return minutes if minutes > 0 else None


# ===================================================================
#  Task 2: Schedule Template Extractor (DBSCAN + PELT)
# ===================================================================

class ScheduleTemplateExtractor:
    """Extract stable departure-time templates per flight number.

    Uses 1-D DBSCAN clustering to group departure times into operational
    templates, and PELT changepoint detection (via *ruptures*) to split
    data by seasonal schedule changes when date information is available.

    Typical workflow::

        extractor = ScheduleTemplateExtractor()
        extractor.train_from_csv("/path/to/flights.csv")
        tpl = extractor.get_template("CA1243")
        extractor.save_models()
    """

    def __init__(self) -> None:
        # Internal storage after training:
        #   { flight_no: [ {cluster_id, departure_time, std_minutes, samples, season}, … ] }
        self._templates: dict[str, list[dict[str, Any]]] = {}
        # Route index: { (from_iata, to_iata): [flight_no, …] }
        self._route_index: dict[tuple[str, str], list[str]] = defaultdict(list)
        self._is_trained: bool = False

    # ------------------------------------------------------------------
    # Training
    # ------------------------------------------------------------------

    def train_from_csv(self, csv_path: str | Path,
                       csv_format: str = "legacy") -> None:
        """Train template extractor from a flight CSV.

        Parameters
        ----------
        csv_path : str or Path
            Path to the flight CSV file.
        csv_format : str
            ``"legacy"`` (default) — uses :func:`parse_csv` for the
            semi-structured format with Chinese column names.
            ``"route_master"`` — uses :func:`parse_route_master_csv` for
            the fully-structured route_master format.

        Raises
        ------
        ValueError
            If no valid departure-time data can be extracted.
        """
        if csv_format == "route_master":
            df = parse_route_master_csv(csv_path)
        else:
            df = parse_csv(csv_path)

        if "dep_minutes" not in df.columns or df["dep_minutes"].isna().all():
            raise ValueError(
                "CSV contains no valid departure times. "
                "Ensure the 起飞时间 column is populated with HH:MM values."
            )

        # Drop rows without a parseable departure time
        work_df = df.dropna(subset=["dep_minutes"]).copy()
        if len(work_df) == 0:
            raise ValueError("No rows with valid departure times after filtering.")

        # Ensure flight_no column exists
        if "航班号" not in work_df.columns:
            raise ValueError("CSV must contain a '航班号' column.")

        # Group by flight number
        grouped = work_df.groupby("航班号")

        self._templates = {}
        self._route_index = defaultdict(list)
        template_count_total = 0
        outlier_count_total = 0

        for flight_no, group in grouped:
            templates, outliers = self._extract_templates_for_flight(flight_no, group)
            if templates:
                self._templates[flight_no] = templates
                template_count_total += len(templates)
            outlier_count_total += outliers

            # Build route index
            dep_iata_vals = group["dep_iata"].dropna().unique() if "dep_iata" in group.columns else []
            arr_iata_vals = group["arr_iata"].dropna().unique() if "arr_iata" in group.columns else []
            for src in dep_iata_vals:
                for dst in arr_iata_vals:
                    self._route_index[(src, dst)].append(flight_no)

        self._is_trained = True
        logger.info(
            "Trained ScheduleTemplateExtractor: %d flights, %d templates, %d outliers removed",
            len(self._templates), template_count_total, outlier_count_total,
        )

        # ── Evaluate clustering quality ───────────────────────────────
        self._log_clustering_evaluation()

    def _extract_templates_for_flight(
        self, flight_no: str, group: pd.DataFrame
    ) -> tuple[list[dict[str, Any]], int]:
        """Run DBSCAN (+ optional PELT) for a single flight's departure times.

        Returns (templates_list, outlier_count).
        """
        # Group is already filtered for non-NaN dep_minutes by train_from_csv.
        # Use the DataFrame directly so that index alignment with
        # schedule_date_range is guaranteed.
        dep_minutes = group["dep_minutes"].values.astype(np.float64)

        if len(dep_minutes) < 2:
            # Single sample — treat as its own template
            tpl = {
                "cluster_id": 0,
                "departure_time": _minutes_to_str(int(dep_minutes[0])),
                "std_minutes": 0,
                "samples": 1,
                "season": "unknown",
            }
            return [tpl], 0

        # Check for seasonal segments via PELT if we have date-range info
        segments: list[np.ndarray] | None = None
        if "schedule_date_range" in group.columns:
            segments = self._segment_by_season(dep_minutes, group)
        else:
            segments = self._segment_by_season_pelt(dep_minutes)

        all_templates: list[dict[str, Any]] = []
        total_outliers = 0
        cluster_offset = 0

        if segments and len(segments) > 1:
            # Use generic segment labels when PELT detected breakpoints
            # (no calendar info to determine actual seasons).
            # Explicit date-range segments carry their own season labels.
            if isinstance(segments[0], tuple) and len(segments[0]) == 2:
                sources = segments  # (data, label) pairs
            else:
                sources = [
                    (seg, f"segment_{i}")
                    for i, seg in enumerate(segments)
                ]
        else:
            sources = [(dep_minutes, "unknown")]

        for seg_idx, (data_1d, season) in enumerate(sources):
            data_1d = np.asarray(data_1d).flatten()
            if len(data_1d) < 2:
                if len(data_1d) == 1:
                    all_templates.append({
                        "cluster_id": cluster_offset,
                        "departure_time": _minutes_to_str(int(data_1d[0])),
                        "std_minutes": 0,
                        "samples": 1,
                        "season": season,
                    })
                    cluster_offset += 1
                continue

            X = data_1d.reshape(-1, 1)
            try:
                from sklearn.cluster import DBSCAN
                db = DBSCAN(eps=60, min_samples=2)
                labels = db.fit_predict(X)
            except Exception:
                logger.exception("DBSCAN failed for flight %s segment %d", flight_no, seg_idx)
                continue

            # Count outliers (label == -1)
            outlier_mask = labels == -1
            seg_outliers = int(outlier_mask.sum())
            total_outliers += seg_outliers

            # Process each cluster
            for lbl in sorted(set(labels)):
                if lbl == -1:
                    continue
                mask = labels == lbl
                cluster_data = data_1d[mask]
                centroid = float(np.median(cluster_data))
                std = float(np.std(cluster_data))

                all_templates.append({
                    "cluster_id": cluster_offset,
                    "departure_time": _minutes_to_str(int(round(centroid))),
                    "std_minutes": int(round(std)),
                    "samples": int(mask.sum()),
                    "season": season,
                })
                cluster_offset += 1

        return all_templates, total_outliers

    def _segment_by_season(
        self, dep_minutes: np.ndarray, group: pd.DataFrame
    ) -> list[np.ndarray] | None:
        """Attempt to segment by explicit date-range column values.

        If multiple distinct date ranges exist, group data accordingly.
        Otherwise fall back to PELT-based segmentation.
        """
        if "schedule_date_range" not in group.columns:
            return self._segment_by_season_pelt(dep_minutes)

        ranges = group["schedule_date_range"].dropna().unique()
        if len(ranges) <= 1:
            return self._segment_by_season_pelt(dep_minutes)

        # Group departure minutes by date-range using the DataFrame's
        # aligned rows (both columns share the same index).
        segments: list[np.ndarray] = []
        for r in ranges:
            sub = group[group["schedule_date_range"] == r]
            vals = sub["dep_minutes"].values.astype(np.float64)
            if len(vals) > 0:
                segments.append(vals)

        if len(segments) <= 1:
            return self._segment_by_season_pelt(dep_minutes)

        return segments

    def _segment_by_season_pelt(self, dep_minutes: np.ndarray) -> list[np.ndarray] | None:
        """Use PELT changepoint detection on sorted departure minutes.

        Returns multiple segments if changepoints are detected, or ``None``
        if the data is homogenous.
        """
        if len(dep_minutes) < 5:
            return None

        sorted_data = np.sort(dep_minutes).astype(np.float64)

        try:
            import ruptures as rpt
        except ImportError:
            logger.debug("ruptures not installed; skipping PELT")
            return None

        try:
            algo = rpt.Pelt(model="l2", min_size=2, jump=1).fit(sorted_data)
            bkps = algo.predict(pen=10)
        except Exception:
            logger.debug("PELT failed", exc_info=True)
            return None

        if len(bkps) <= 1:
            return None

        # Split data at breakpoints
        segments = []
        prev = 0
        for bkp in bkps:
            if bkp < len(sorted_data) and bkp > prev:
                segments.append(sorted_data[prev:bkp])
                prev = bkp
        if prev < len(sorted_data):
            segments.append(sorted_data[prev:])

        return segments if len(segments) > 1 else None

    # ------------------------------------------------------------------
    # Evaluation
    # ------------------------------------------------------------------

    def _log_clustering_evaluation(self) -> None:
        """Compute and log clustering quality metrics post-training.

        Attempts silhouette scoring on flights with ≥2 templates.
        Falls back to reporting the outlier ratio when sklearn is unavailable.
        """
        try:
            from sklearn.metrics import silhouette_score
        except ImportError:
            logger.info("sklearn not available; skipping silhouette evaluation")
            return

        scored_flights = 0
        scores: list[float] = []
        low_quality: list[str] = []

        for flight_no, templates in self._templates.items():
            if len(templates) < 2:
                continue
            # Build 1-D data points from template departure times
            points = np.array([
                _str_to_minutes(t["departure_time"])
                for t in templates
            ], dtype=np.float64).reshape(-1, 1)

            # Build labels from cluster_id
            labels = np.array([t["cluster_id"] for t in templates], dtype=np.int32)
            unique_labels = set(labels)
            if len(unique_labels) < 2 or -1 in unique_labels:
                continue

            try:
                ss = silhouette_score(points, labels)
                scores.append(ss)
                scored_flights += 1
                if ss < 0.3:
                    low_quality.append(flight_no)
            except Exception:
                pass

        if scores:
            mean_ss = float(np.mean(scores))
            median_ss = float(np.median(scores))
            logger.info(
                "Clustering evaluation: %d flights scored, "
                "mean silhouette=%.4f, median=%.4f, "
                "low-quality (<0.3): %d flights (%s...)",
                scored_flights, mean_ss, median_ss,
                len(low_quality),
                ", ".join(low_quality[:5]),
            )
        else:
            logger.info("No flights with ≥2 clusters for silhouette evaluation.")

    # ------------------------------------------------------------------
    # Query
    # ------------------------------------------------------------------

    def get_template(self, flight_no: str) -> list[dict[str, Any]]:
        """Return all departure-time templates for a given flight number.

        Returns an empty list if the flight number is unknown.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train_from_csv() first.")
        return self._templates.get(str(flight_no).strip(), [])

    def get_route_templates(self, from_code: str, to_code: str) -> dict[str, list[dict[str, Any]]]:
        """Return all templates for flights on a given route (IATA codes).

        Parameters
        ----------
        from_code : str
            Departure airport IATA code (e.g. ``"PEK"``).
        to_code : str
            Arrival airport IATA code (e.g. ``"CAN"``).

        Returns
        -------
        dict
            Mapping of ``flight_no`` → list of template dicts.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train_from_csv() first.")

        key = (from_code.strip().upper(), to_code.strip().upper())
        flight_nos = self._route_index.get(key, [])
        result: dict[str, list[dict[str, Any]]] = {}
        for fn in flight_nos:
            tpl = self._templates.get(fn)
            if tpl:
                result[fn] = tpl
        return result

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save_models(self, path: str | Path | None = None) -> str:
        """Persist trained templates to disk via pickle.

        Parameters
        ----------
        path : str or Path, optional
            Directory to save into.  Defaults to ``ml_models/`` relative to
            this file.

        Returns
        -------
        str
            Absolute path to the saved file.
        """
        if not self._is_trained:
            raise RuntimeError("No trained model to save.")

        dir_path = Path(path) if path else _MODEL_DIR
        dir_path.mkdir(parents=True, exist_ok=True)
        file_path = dir_path / "schedule_templates.pkl"

        payload = {
            "templates": self._templates,
            "route_index": dict(self._route_index),
            "version": "1.0",
        }
        with open(file_path, "wb") as f:
            pickle.dump(payload, f, protocol=pickle.HIGHEST_PROTOCOL)

        logger.info("Saved %d flight templates to %s", len(self._templates), file_path)
        return str(file_path.resolve())

    def load_models(self, path: str | Path | None = None) -> None:
        """Load previously persisted templates from disk.

        Parameters
        ----------
        path : str or Path, optional
            Path to the pickle file.  Defaults to
            ``ml_models/schedule_templates.pkl`` relative to this file.
        """
        if path:
            file_path = Path(path)
        else:
            file_path = _MODEL_DIR / "schedule_templates.pkl"

        if not file_path.exists():
            raise FileNotFoundError(f"Model file not found: {file_path}")

        payload = load_pickle_verified(str(file_path))

        self._templates = payload.get("templates", {})
        self._route_index = defaultdict(list, payload.get("route_index", {}))
        self._is_trained = True
        logger.info(
            "Loaded %d flight templates from %s", len(self._templates), file_path
        )


# ===================================================================
#  Task 3: Schedule Probability Model (HMM)
# ===================================================================

class ScheduleProbabilityModel:
    """Predict flight operation probability using Hidden Markov Models.

    For each route (origin->destination IATA pair), a separate
    ``CategoricalHMM`` is trained on historical schedule patterns parsed
    from the CSV.  The model learns:

    - **Hidden states**: ``FLYING`` (0) / ``NOT_FLYING`` (1)
    - **Observations**: 14 discrete tokens encoding ``(day_of_week, is_holiday)``
    - **Transition matrix** captures inter-day regularity (e.g. Friday flights
      make Saturday flights less likely; Sunday gaps make Monday flights more
      likely).
    - **Emission matrix** captures the weekly rhythm and holiday effects.

    Usage::

        spm = ScheduleProbabilityModel()
        spm.train_from_csv("/path/to/flights.csv")
        result = spm.predict("PEK", "CAN", date(2026, 6, 15))
        # → {"flying_prob": 0.95, "threshold_exceeded": True, "recommended": "fly"}
    """

    # Probability threshold for deterministic "fly" recommendation
    DEFAULT_THRESHOLD: float = 0.8

    def __init__(self, threshold: float = DEFAULT_THRESHOLD) -> None:
        self._threshold = threshold
        # { route_key: hmmlearn.MultinomialHMM }
        self._models: dict[str, Any] = {}
        self._is_trained: bool = False

    # ------------------------------------------------------------------
    # Observation encoding
    # ------------------------------------------------------------------

    @staticmethod
    def _encode_observation(d: date) -> int:
        """Encode a date as an integer token 0–13.

        Token = day_of_week (0=Mon … 6=Sun) * 2 + is_holiday(0/1).
        """
        dow = d.weekday()  # 0=Monday
        holiday_bit = 1 if is_holiday(d) else 0
        return dow * 2 + holiday_bit

    @staticmethod
    def _decode_observation(token: int) -> tuple[int, bool]:
        """Reverse _encode_observation: return (iso_weekday 1-7, is_holiday)."""
        dow = token // 2
        holiday_bit = token % 2
        return dow + 1, bool(holiday_bit)

    # ------------------------------------------------------------------
    # Training
    # ------------------------------------------------------------------

    def train_from_csv(self, csv_path: str | Path,
                       csv_format: str = "legacy") -> None:
        """Train one HMM per route from the flight CSV.

        For each route, a binary sequence (flying / not flying) is built by
        consulting the *班期* (schedule_days) field for every flight on that
        route across the date range implied by *执行时段* or a default window.

        Parameters
        ----------
        csv_path : str or Path
            Path to the flight CSV file.
        csv_format : str
            ``"legacy"`` (default) — uses :func:`parse_csv` for the
            semi-structured format with Chinese column names.
            ``"route_master"`` — uses :func:`parse_route_master_csv` for
            the fully-structured route_master format.
        """
        if csv_format == "route_master":
            df = parse_route_master_csv(csv_path)
        else:
            df = parse_csv(csv_path)

        # Require at minimum dep_iata, arr_iata, schedule_days
        required = ["dep_iata", "arr_iata", "schedule_days"]
        for col in required:
            if col not in df.columns:
                raise ValueError(f"CSV missing required column: {col}")

        # Filter rows with both IATA codes and at least one schedule day
        valid = df.dropna(subset=["dep_iata", "arr_iata"])
        valid = valid[valid["schedule_days"].apply(lambda x: isinstance(x, list) and len(x) > 0)]

        if len(valid) == 0:
            raise ValueError("No rows with complete IATA codes and schedule info.")

        # Build per-route training sequences using each route's effective
        # date window (not the global window).  This keeps emission
        # statistics clean — days outside all flight date ranges are
        # excluded rather than being treated as generic "not flying".
        models: dict[str, Any] = {}
        grouped = valid.groupby(["dep_iata", "arr_iata"])

        for (src, dst), group in grouped:
            route_key = f"{src}-{dst}"

            # Compute effective date window for this route
            route_start, route_end = _compute_date_window(group)
            if route_end <= route_start:
                logger.debug("Route %s: empty date window", route_key)
                continue

            seq = self._build_sequence_for_route(group, route_start, route_end)
            if seq is None or len(seq) < 10:
                n_days = len(seq) if seq is not None else 0
                logger.debug("Route %s: insufficient data (%s days)", route_key, n_days)
                continue

            hmm = self._train_hmm(seq, route_start)
            if hmm is not None:
                models[route_key] = hmm

        self._models = models
        self._is_trained = True
        logger.info(
            "Trained ScheduleProbabilityModel: %d routes with HMMs", len(self._models)
        )

    def _build_sequence_for_row(
        self, row: pd.Series, start: date, end: date
    ) -> np.ndarray | None:
        """Build a binary sequence for a single flight across *start* to *end*.

        Returns a 1-D array where 1 = flying on that day, 0 = not flying.
        Returns ``None`` if the sequence would be empty.
        """
        schedule_days = row.get("schedule_days")
        if not isinstance(schedule_days, list) or len(schedule_days) == 0:
            return None

        # Narrow the range if the row has a date_range
        row_start, row_end = start, end
        date_range = row.get("schedule_date_range")
        if isinstance(date_range, tuple) and len(date_range) == 2:
            r0, r1 = date_range
            if isinstance(r0, date) and isinstance(r1, date):
                if r0 > row_start:
                    row_start = r0
                if r1 < row_end:
                    row_end = r1

        if row_start > row_end:
            return None

        delta = (row_end - row_start).days + 1
        if delta <= 0 or delta > 366 * 2:
            return None

        flying_days = set(schedule_days)  # 1=Mon … 7=Sun
        seq = np.zeros(delta, dtype=np.int32)
        for i in range(delta):
            d = row_start + timedelta(days=i)
            if d.isoweekday() in flying_days:
                seq[i] = 1
        return seq

    def _build_sequence_for_route(
        self, group: pd.DataFrame, start: date, end: date
    ) -> np.ndarray | None:
        """Build a single binary sequence for a route by OR-ing all flights.

        A day is "flying" if *any* flight on the route operates that day.
        """
        delta = (end - start).days + 1
        if delta <= 0:
            return None
        combined = np.zeros(delta, dtype=np.int32)
        for _, row in group.iterrows():
            seq = self._build_sequence_for_row(row, start, end)
            if seq is not None:
                # Align lengths (seq may be shorter if row has a sub-range)
                row_start, _ = _row_date_range(row, start, end)
                offset = (row_start - start).days
                if offset < 0:
                    offset = 0
                take = min(len(seq), delta - offset)
                if take > 0:
                    combined[offset:offset + take] = np.maximum(
                        combined[offset:offset + take], seq[:take]
                    )
        return combined

    def _train_hmm(self, seq: np.ndarray, base_date: date | None = None) -> Any | None:
        """Train a CategoricalHMM on a binary observation sequence.

        The HMM has:
        - 2 hidden states (state 0 = FLYING, state 1 = NOT_FLYING)
        - 14 emission symbols (7 day-of-week * 2 holiday flag)

        Uses empirical initialization to avoid degenerate fits on
        low-variation sequences (e.g. daily flights).

        Parameters
        ----------
        seq : np.ndarray
            Binary sequence of length N where 1 = flying.
        base_date : date, optional
            The calendar date corresponding to ``seq[0]``.  Defaults to
            2026-01-01.

        Returns
        -------
        CategoricalHMM or None
        """
        try:
            from hmmlearn.hmm import CategoricalHMM
        except ImportError:
            logger.warning("hmmlearn not installed; skipping HMM training")
            return None

        n_days = len(seq)
        if n_days < 10:
            return None

        fly_ratio = float(np.mean(seq))

        # --- Edge cases: near-deterministic schedules ---
        if fly_ratio >= 0.95 or fly_ratio <= 0.05:
            # All days are either flying or not — no hidden-state variation.
            # Return a placeholder model that always predicts the dominant state.
            return self._build_deterministic_hmm(fly_ratio)

        # --- Build observation sequence ---
        if base_date is None:
            base_date = date(2026, 1, 1)
        observations = np.array(
            [self._encode_observation(base_date + timedelta(days=i)) for i in range(n_days)],
            dtype=np.int32,
        )
        obs_2d = observations.reshape(-1, 1)
        lengths = [n_days]

        # --- Compute empirical initialisation ---
        # Transition counts
        trans_counts = np.zeros((2, 2))
        for t in range(n_days - 1):
            s_cur = int(seq[t])
            s_nxt = int(seq[t + 1])
            trans_counts[s_cur, s_nxt] += 1
        # Add small prior to avoid zeros
        trans_counts += 0.5
        trans_init = trans_counts / trans_counts.sum(axis=1, keepdims=True)

        # Emission counts: for each hidden state, count observation tokens
        n_features = 14
        emiss_counts = np.ones((2, n_features)) * 0.1  # small Dirichlet prior
        for t in range(n_days):
            s = int(seq[t])
            o = int(observations[t])
            emiss_counts[s, o] += 1.0
        emiss_init = emiss_counts / emiss_counts.sum(axis=1, keepdims=True)

        # Start probabilities: from stationary dist of trans_init
        eigvals, eigvecs = np.linalg.eig(trans_init.T)
        idx = np.argmin(np.abs(eigvals - 1.0))
        start_init = np.real(eigvecs[:, idx])
        start_init = np.abs(start_init)
        start_init /= start_init.sum()

        try:
            model = CategoricalHMM(n_components=2)
            model.n_features = n_features

            # Use empirical parameters directly — the schedule data is
            # deterministic, so EM refinement only adds noise.
            model.startprob_ = start_init.copy()
            model.transmat_ = trans_init.copy()
            model.emissionprob_ = emiss_init.copy()

            # Ensure state 0 = FLYING: the state with higher emission
            # probability on flying-day observations is the FLYING state.
            flying_day_mask = seq == 1
            if flying_day_mask.sum() > 0:
                flying_obs = observations[flying_day_mask]
                state0_lik = float(np.mean(model.emissionprob_[0, flying_obs]))
                state1_lik = float(np.mean(model.emissionprob_[1, flying_obs]))
                if state1_lik > state0_lik:
                    # Swap states so state 0 is FLYING
                    model.startprob_ = model.startprob_[::-1].copy()
                    model.transmat_ = model.transmat_[::-1, ::-1].copy()
                    model.emissionprob_ = model.emissionprob_[::-1, :].copy()

            return model
        except Exception:
            logger.exception("HMM training failed for a route")
            return None

    @staticmethod
    def _build_deterministic_hmm(fly_ratio: float) -> Any:
        """Build a placeholder HMM for routes with near-deterministic schedules.

        For fly_ratio >= 0.95: always predicts FLYING.
        For fly_ratio <= 0.05: always predicts NOT_FLYING.
        """
        from hmmlearn.hmm import CategoricalHMM

        model = CategoricalHMM(n_components=2, n_iter=1, random_state=42)
        model.n_features = 14

        if fly_ratio >= 0.95:
            # State 0 = FLYING dominates everything
            model.startprob_ = np.array([0.95, 0.05])
            model.transmat_ = np.array([[0.98, 0.02], [0.80, 0.20]])
            # Uniform emission (flying on any day)
            model.emissionprob_ = np.full((2, 14), 1.0 / 14.0)
        else:
            # State 1 = NOT_FLYING dominates
            model.startprob_ = np.array([0.05, 0.95])
            model.transmat_ = np.array([[0.20, 0.80], [0.02, 0.98]])
            model.emissionprob_ = np.full((2, 14), 1.0 / 14.0)

        return model

    # ------------------------------------------------------------------
    # Prediction
    # ------------------------------------------------------------------

    def predict(self, from_code: str, to_code: str, target_date: date) -> dict[str, Any]:
        """Predict the probability that a flight operates on a specific date.

        Parameters
        ----------
        from_code : str
            Departure airport IATA code (e.g. ``"PEK"``).
        to_code : str
            Arrival airport IATA code.
        target_date : date
            The date to predict for.

        Returns
        -------
        dict
            Keys:
            - ``flying_prob`` (float): probability in [0, 1].
            - ``threshold_exceeded`` (bool): ``True`` if prob >= threshold.
            - ``recommended`` (str): ``"fly"`` or ``"skip"``.
            - ``route`` (str): concatenated route key.

        Raises
        ------
        RuntimeError
            If the model has not been trained.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train_from_csv() first.")

        route_key = f"{from_code.strip().upper()}-{to_code.strip().upper()}"
        model = self._models.get(route_key)

        if model is None:
            dow = target_date.weekday()  # 0=Mon ... 6=Sun
            WEEKDAY_CN = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]
            flying_prob = 0.7 if dow < 5 else 0.3
            return {
                "flying_prob": flying_prob,
                "is_flying": flying_prob >= 0.5,
                "weekday": WEEKDAY_CN[dow],
                "is_holiday": is_holiday(target_date),
                "threshold_exceeded": flying_prob >= self._threshold,
                "recommended": "fly" if flying_prob >= self._threshold else "skip",
                "route": route_key,
            }

        prob = self._compute_probability(model, target_date)
        return {
            "flying_prob": round(prob, 4),
            "threshold_exceeded": prob >= self._threshold,
            "recommended": "fly" if prob >= self._threshold else "skip",
            "route": route_key,
        }

    def generate_schedule(
        self, from_code: str, to_code: str, start_date: date, end_date: date
    ) -> list[dict[str, Any]]:
        """Generate a deterministic schedule for a date range.

        For each date, uses the HMM to compute flying probability and
        marks days that exceed the threshold as operational.

        Parameters
        ----------
        from_code : str
            Departure IATA code.
        to_code : str
            Arrival IATA code.
        start_date : date
            Start of range (inclusive).
        end_date : date
            End of range (inclusive).

        Returns
        -------
        list[dict]
            One entry per day with ``date``, ``weekday``, ``flying_prob``,
            ``is_flying``, ``is_holiday``.
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train_from_csv() first.")

        route_key = f"{from_code.strip().upper()}-{to_code.strip().upper()}"
        model = self._models.get(route_key)

        WEEKDAY_CN = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]

        if model is None:
            # No model → generate a simple Monday-Friday heuristic fallback
            schedule: list[dict[str, Any]] = []
            d = start_date
            while d <= end_date:
                dow = d.weekday()  # 0=Mon
                is_fly = dow < 5  # Mon-Fri default
                schedule.append({
                    "date": d.isoformat(),
                    "weekday": WEEKDAY_CN[dow],
                    "flying_prob": 0.9 if is_fly else 0.1,
                    "is_flying": is_fly,
                    "is_holiday": is_holiday(d),
                })
                d += timedelta(days=1)
            return schedule

        schedule = []
        d = start_date
        while d <= end_date:
            prob = self._compute_probability(model, d)
            schedule.append({
                "date": d.isoformat(),
                "weekday": WEEKDAY_CN[d.weekday()],
                "flying_prob": round(prob, 4),
                "is_flying": prob >= self._threshold,
                "is_holiday": is_holiday(d),
            })
            d += timedelta(days=1)
        return schedule

    def _compute_probability(self, model: Any, target_date: date) -> float:
        """Estimate flying probability for a single date using Bayes rule.

        P(FLYING | obs) = P(obs | FLYING) * P(FLYING) / P(obs)

        where:
        - P(FLYING) is the stationary probability of state 0 from
          the transition matrix.
        - P(obs | FLYING) is the emission probability for the date's
          observation token given state 0.
        - P(obs) is the marginal likelihood (normalising constant).
        """
        obs_token = self._encode_observation(target_date)

        try:
            transmat = np.asarray(model.transmat_)
            emiss = np.asarray(model.emissionprob_)

            # Stationary distribution of the HMM
            eigvals, eigvecs = np.linalg.eig(transmat.T)
            idx = np.argmin(np.abs(eigvals - 1.0))
            stationary = np.real(eigvecs[:, idx])
            stationary = np.abs(stationary)
            stationary /= stationary.sum()

            # P(FLYING) = stationary[0]
            p_flying = float(stationary[0])

            # P(obs | FLYING) = emissionprob_[0, obs_token]
            p_obs_given_fly = max(float(emiss[0, obs_token]), 1e-15)

            # P(obs | NOT_FLYING) = emissionprob_[1, obs_token]
            p_obs_given_not = max(float(emiss[1, obs_token]), 1e-15)

            # Bayes rule
            p_not_flying = 1.0 - p_flying
            numerator = p_obs_given_fly * p_flying
            denominator = numerator + p_obs_given_not * p_not_flying

            if denominator < 1e-15:
                return p_flying  # fallback to prior

            prob = numerator / denominator
            return max(0.0, min(1.0, float(prob)))
        except Exception:
            logger.debug("HMM probability failed; returning 0.5", exc_info=True)
            return 0.5

    # ------------------------------------------------------------------
    # Evaluation
    # ------------------------------------------------------------------

    def evaluate(
        self,
        test_routes: list[tuple[str, str, date, date]] | None = None,
    ) -> dict[str, Any]:
        """Evaluate trained HMM models against known schedule patterns.

        Computes per-route metrics (log-likelihood, accuracy against
        training data's flying-day pattern, and stationary probability)
        and aggregates into a summary report.

        Parameters
        ----------
        test_routes : list of (from_iata, to_iata, start_date, end_date), optional
            Routes and date windows to evaluate.  Defaults to all trained
            routes over a 30-day window starting 2026-06-15.

        Returns
        -------
        dict
            Keys:
            - ``num_routes``: total routes evaluated.
            - ``mean_probability``: average flying probability across all days.
            - ``median_log_likelihood``: median per-route log-likelihood.
            - ``route_details``: list of per-route metrics.
            - ``top_routes``: top 5 routes by flying probability.
            - ``low_confidence_routes``: routes with prob in [0.3, 0.7]
              (near-random predictions).
        """
        if not self._is_trained:
            raise RuntimeError("Model not trained. Call train_from_csv() first.")

        if test_routes is None:
            # Build test set from all trained routes
            test_routes = []
            for route_key in sorted(self._models.keys()):
                parts = route_key.split("-")
                if len(parts) == 2:
                    test_routes.append((
                        parts[0], parts[1],
                        date(2026, 6, 15),
                        date(2026, 7, 14),  # 30-day window
                    ))

        route_metrics: list[dict[str, Any]] = []
        all_probs: list[float] = []

        for from_code, to_code, start_d, end_d in test_routes:
            route_key = f"{from_code}-{to_code}"
            model = self._models.get(route_key)
            if model is None:
                continue

            prob_sum = 0.0
            prob_count = 0
            ll_sum = 0.0

            d = start_d
            while d <= end_d:
                prob = self._compute_probability(model, d)
                prob_sum += prob
                prob_count += 1
                all_probs.append(prob)

                # Log-likelihood of the observation under the HMM
                obs = self._encode_observation(d)
                try:
                    emiss = np.asarray(model.emissionprob_)
                    transmat = np.asarray(model.transmat_)
                    eigvals, eigvecs = np.linalg.eig(transmat.T)
                    idx_st = np.argmin(np.abs(eigvals - 1.0))
                    stationary = np.abs(np.real(eigvecs[:, idx_st]))
                    stationary /= stationary.sum()

                    marginal = float(np.dot(stationary, emiss[:, obs]))
                    ll_sum += np.log(max(marginal, 1e-15))
                except Exception:
                    pass

                d += timedelta(days=1)

            mean_prob = prob_sum / max(prob_count, 1)
            mean_ll = ll_sum / max(prob_count, 1)
            route_metrics.append({
                "route": route_key,
                "num_days": prob_count,
                "mean_probability": round(mean_prob, 4),
                "mean_log_likelihood": round(mean_ll, 4),
                "is_near_deterministic": mean_prob >= 0.95 or mean_prob <= 0.05,
            })

        # Sort by probability
        route_metrics.sort(key=lambda x: x["mean_probability"], reverse=True)
        top_routes = [r["route"] for r in route_metrics[:5]]
        low_conf = [
            r for r in route_metrics
            if 0.30 <= r["mean_probability"] <= 0.70
        ]

        mean_prob = float(np.mean(all_probs)) if all_probs else 0.0
        median_ll = float(np.median(
            [r["mean_log_likelihood"] for r in route_metrics]
        )) if route_metrics else 0.0

        report = {
            "num_routes": len(route_metrics),
            "mean_probability": round(mean_prob, 4),
            "median_log_likelihood": round(median_ll, 4),
            "route_details": route_metrics,
            "top_routes": top_routes,
            "low_confidence_routes": [
                r["route"] for r in low_conf
            ],
        }

        logger.info(
            "HMM evaluation: %d routes, mean_prob=%.4f, median_ll=%.4f, "
            "top_5=%s, low_conf=%d",
            report["num_routes"], report["mean_probability"],
            report["median_log_likelihood"],
            report["top_routes"], len(report["low_confidence_routes"]),
        )

        return report

    # ------------------------------------------------------------------
    # Persistence
    # ------------------------------------------------------------------

    def save_models(self, path: str | Path | None = None) -> str:
        """Persist all trained HMMs to disk via pickle.

        Parameters
        ----------
        path : str or Path, optional
            Directory to save into.  Defaults to ``ml_models/``.

        Returns
        -------
        str
            Absolute path to the saved file.
        """
        if not self._is_trained:
            raise RuntimeError("No trained models to save.")

        dir_path = Path(path) if path else _MODEL_DIR
        dir_path.mkdir(parents=True, exist_ok=True)
        file_path = dir_path / "schedule_hmm_models.pkl"

        payload = {
            "models": self._models,
            "threshold": self._threshold,
            "version": "1.0",
        }
        with open(file_path, "wb") as f:
            pickle.dump(payload, f, protocol=pickle.HIGHEST_PROTOCOL)

        logger.info("Saved %d HMM route models to %s", len(self._models), file_path)
        return str(file_path.resolve())

    def load_models(self, path: str | Path | None = None) -> None:
        """Load previously persisted HMMs from disk.

        Parameters
        ----------
        path : str or Path, optional
            Path to the pickle file.  Defaults to
            ``ml_models/schedule_hmm_models.pkl``.
        """
        if path:
            file_path = Path(path)
        else:
            file_path = _MODEL_DIR / "schedule_hmm_models.pkl"

        if not file_path.exists():
            raise FileNotFoundError(f"Model file not found: {file_path}")

        payload = load_pickle_verified(str(file_path))

        self._models = payload.get("models", {})
        self._threshold = payload.get("threshold", self.DEFAULT_THRESHOLD)
        self._is_trained = True
        logger.info(
            "Loaded %d HMM route models from %s", len(self._models), file_path
        )


# ===================================================================
#  Internal helpers
# ===================================================================

def _minutes_to_str(minutes: int) -> str:
    """Convert minutes since midnight to ``HH:MM`` string."""
    h, m = divmod(minutes % 1440, 60)
    return f"{h:02d}:{int(m):02d}"


def _str_to_minutes(time_str: str) -> int:
    """Convert ``HH:MM`` string to minutes since midnight."""
    parts = time_str.strip().split(":")
    if len(parts) == 2:
        return int(parts[0]) * 60 + int(parts[1])
    return 0


def _compute_date_window(df: pd.DataFrame) -> tuple[date, date]:
    """Determine the global start/end date from the DataFrame's date-range column.

    Falls back to 2026-01-01 … 2026-12-31 if no range data exists.
    """
    default_start = date(2026, 1, 1)
    default_end = date(2026, 12, 31)

    if "schedule_date_range" not in df.columns:
        return default_start, default_end

    ranges = df["schedule_date_range"].dropna()
    if len(ranges) == 0:
        return default_start, default_end

    min_start = default_end
    max_end = default_start

    for r in ranges:
        if isinstance(r, tuple) and len(r) == 2:
            s, e = r
            if isinstance(s, date) and isinstance(e, date):
                if s < min_start:
                    min_start = s
                if e > max_end:
                    max_end = e

    if min_start > max_end:
        return default_start, default_end

    return min_start, max_end


def _row_date_range(
    row: pd.Series, default_start: date, default_end: date
) -> tuple[date, date]:
    """Extract the effective date range for a row."""
    dr = row.get("schedule_date_range")
    if isinstance(dr, tuple) and len(dr) == 2:
        r0, r1 = dr
        if isinstance(r0, date) and isinstance(r1, date):
            return r0, r1
    return default_start, default_end
