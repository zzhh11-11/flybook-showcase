-- ==========================================================================
-- V19: Clean up data quality issues in flights table
--
-- Fixes:
--   1. Remove flights with invalid flight_no (e.g., 'KN' without digits)
--      Found 30 records: KN-2026-06-01 through KN-2026-06-30
--
-- NOTE: If V10/V11 migrations re-run (e.g., flyway_schema_history cleared),
-- the INSERT IGNORE statements produce ~4,622 duplicate-key warnings.
-- These are EXPECTED and harmless — INSERT IGNORE silently skips existing
-- rows. The warnings do not affect data integrity.
-- ==========================================================================

-- 1. Remove flights where flight_no has no digits (e.g., 'KN' only)
--    Valid format: airline_code + digits (e.g., 'CA1234', 'MU2482')
DELETE FROM flights WHERE flight_no NOT REGEXP '[0-9]';

-- 2. Remove flights with obviously bad departure times (year < 2020)
DELETE FROM flights WHERE departure_time < '2020-01-01';
