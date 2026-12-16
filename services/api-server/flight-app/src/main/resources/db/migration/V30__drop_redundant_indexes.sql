-- ==========================================================================
-- V30: Drop redundant indexes on flights table
-- ==========================================================================
-- Purpose:
--   V29 added covering indexes (is_archived, departure_time, arrival_airport_id)
--   and (is_archived, departure_time, departure_airport_id) which fully cover
--   the popular-destination and popular-route aggregation queries.
--
--   V25's indexes (departure_time, departure_airport_id) and
--   (departure_time, arrival_airport_id) are now redundant because V29's
--   indexes lead with is_archived (equality) + departure_time (range),
--   providing a tighter range scan.
--
--   V5's idx_departure_time (departure_time only) is also redundant because
--   V29's indexes include departure_time as the second column.
--
--   Note: idx_flights_dep_time_dep_airport was already dropped by the
--   first (successful) statement of the initial V30 attempt. Only the
--   remaining two indexes are dropped here.
-- ==========================================================================

-- 1. V25 redundant: covered by V29's idx_flights_archived_dep_arrival
DROP INDEX idx_flights_dep_time_arr_airport ON flights;

-- 2. V5 redundant: departure_time is the second column in both V29 indexes
DROP INDEX idx_departure_time ON flights;
