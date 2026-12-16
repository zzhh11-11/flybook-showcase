"""Retrain ML models using the structured route_master CSV.

Usage:
    python retrain_models.py

This script:
1. Trains ScheduleTemplateExtractor (DBSCAN) on route_master.csv
2. Trains ScheduleProbabilityModel (HMM) on route_master.csv
3. Saves both models to ml_models/
4. Writes metadata.txt
"""

from __future__ import annotations

import logging
import os
import sys
from datetime import datetime
from pathlib import Path

logger = logging.getLogger(__name__)

# Ensure the package is importable
_here = Path(__file__).resolve().parent
if str(_here.parent.parent) not in sys.path:
    sys.path.insert(0, str(_here.parent.parent))

from app.services.ml_schedule_service import (
    ScheduleTemplateExtractor,
    ScheduleProbabilityModel,
)

# SECURITY: Use environment variable for the training CSV path.
# The fallback prefers route_master_expanded.csv when it exists,
# otherwise falls back to route_master.csv, both relative to the
# ai-server data directory.
# Example: set ROUTE_MASTER_CSV=/data/training/route_master.csv
_AI_SERVER_DATA_DIR = Path(__file__).resolve().parent.parent.parent / "data"
if (_AI_SERVER_DATA_DIR / "route_master_expanded.csv").exists():
    _DEFAULT_CSV = _AI_SERVER_DATA_DIR / "route_master_expanded.csv"
else:
    _DEFAULT_CSV = _AI_SERVER_DATA_DIR / "route_master.csv"
CSV_PATH = Path(os.environ.get("ROUTE_MASTER_CSV", str(_DEFAULT_CSV)))
MODEL_DIR = _here / "ml_models"


def main() -> None:
    logger.info("=== Retraining ML Models ===")
    logger.info("CSV source: %s", CSV_PATH)
    logger.info("Model dir:  %s", MODEL_DIR)
    logger.info("Started at: %s", datetime.now().isoformat())

    # ---- Task 2a: ScheduleTemplateExtractor (DBSCAN) ----
    logger.info("[1/2] Training ScheduleTemplateExtractor (DBSCAN)...")
    extractor = ScheduleTemplateExtractor()
    extractor.train_from_csv(str(CSV_PATH), csv_format="route_master")
    n_flights = len(extractor._templates)
    n_templates = sum(len(v) for v in extractor._templates.values())
    logger.info("  -> %s flights, %s templates extracted", n_flights, n_templates)

    saved_path = extractor.save_models()
    logger.info("  -> Saved to %s", saved_path)

    # Test a few known routes
    logger.info("  Quick validation:")
    for fn in ["CA1243", "HU7145", "CA1251"]:
        tpl = extractor.get_template(fn)
        if tpl:
            times = [t["departure_time"] for t in tpl]
            logger.info("    %s: %s", fn, times)
        else:
            logger.info("    %s: NOT FOUND", fn)

    # Route-level query
    pek_urc = extractor.get_route_templates("PEK", "URC")
    sha_can = extractor.get_route_templates("SHA", "CAN")
    nkg_szx = extractor.get_route_templates("NKG", "SZX")
    logger.info("    PEK->URC routes: %s flights", len(pek_urc))
    logger.info("    SHA->CAN routes: %s flights", len(sha_can))
    logger.info("    NKG->SZX routes: %s flights", len(nkg_szx))

    # ---- Task 2b: ScheduleProbabilityModel (HMM) ----
    logger.info("[2/2] Training ScheduleProbabilityModel (HMM)...")
    hmm = ScheduleProbabilityModel()
    hmm.train_from_csv(str(CSV_PATH), csv_format="route_master")
    n_models = len(hmm._models)
    logger.info("  -> %s route HMMs trained", n_models)

    saved_hmm_path = hmm.save_models()
    logger.info("  -> Saved to %s", saved_hmm_path)

    # Quick HMM test on known routes
    logger.info("  Quick HMM validation:")
    from datetime import date

    test_routes = [
        ("PEK", "URC", date(2026, 6, 15)),   # Monday
        ("SHA", "CAN", date(2026, 6, 15)),   # Monday
        ("NKG", "SZX", date(2026, 6, 15)),   # Monday
        ("PEK", "URC", date(2026, 6, 20)),   # Saturday
        ("SHA", "CAN", date(2026, 6, 20)),   # Saturday
    ]
    for dep, arr, d in test_routes:
        result = hmm.predict(dep, arr, d)
        prob = result["flying_prob"]
        rec = result["recommended"]
        msg = result.get("message", "")
        logger.info("    %s->%s on %s (%s): prob=%.4f, %s%s",
                     dep, arr, d, d.strftime('%A'), prob, rec,
                     f" [{msg}]" if msg else "")

    # ---- Write metadata ----
    logger.info("[3/3] Writing metadata...")
    metadata_path = MODEL_DIR / "metadata.txt"
    metadata_content = f"""ML Model Metadata
==================
Training date:     {datetime.now().isoformat()}
Data source:       {CSV_PATH}
Data rows:         1815
Data stats:        977 with departure times, 611 with frequency info
                   49 airlines, 188 airports
CSV format:        route_master (structured, IATA-coded)

ScheduleTemplateExtractor (DBSCAN):
  Flights with templates: {n_flights}
  Total templates:        {n_templates}
  Model file:             schedule_templates.pkl

ScheduleProbabilityModel (HMM):
  Routes with HMMs:       {n_models}
  Model file:             schedule_hmm_models.pkl

Model version:      2.0 (route_master data)
Previous version:   1.0 (legacy CSV data)
"""
    with open(metadata_path, "w", encoding="utf-8") as f:
        f.write(metadata_content)
    logger.info("  -> Written to %s", metadata_path)

    logger.info("=== Done at %s ===", datetime.now().isoformat())


if __name__ == "__main__":
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    main()
