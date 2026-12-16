-- ==========================================================================
-- V36: Add covering index for AdminService.calculateCoverageTrend()
-- ==========================================================================
-- Purpose:
--   The coverage-trend query aggregates all non-archived flights by route and
--   computes the earliest created_at per route:
--
--     SELECT dep.code AS fromCode, arr.code AS toCode, MIN(f.created_at) AS created_at
--     FROM flights f
--     JOIN airports dep ON f.departure_airport_id = dep.id
--     JOIN airports arr ON f.arrival_airport_id = arr.id
--     WHERE f.is_archived = FALSE
--     GROUP BY dep.code, arr.code
--
--   This index leads with the equality filter `is_archived`, followed by the
--   GROUP BY columns, and includes `created_at` so MySQL can compute
--   MIN(created_at) without touching the table rows.
--
--   Existing indexes on flights do not cover this pattern:
--     - idx_flights_search             (departure_airport_id, arrival_airport_id, dep_date, is_archived)
--     - idx_flights_archived_dep_arrival (is_archived, departure_time, arrival_airport_id)
--     - idx_flights_archived_dep_dep     (is_archived, departure_time, departure_airport_id)
--     - idx_flights_arrival_archived     (arrival_time, is_archived)
-- ==========================================================================

CREATE INDEX idx_flights_coverage_trend
    ON flights (is_archived, departure_airport_id, arrival_airport_id, created_at);
