-- V28: Flight data sustainability.
-- Adds an archive flag to flights so that expired flights can be soft-deleted
-- without breaking foreign keys from orders / waiting_queue / notifications.
-- Also adds helper indexes for preload idempotency checks and archive cleanup.

-- 1. Soft-delete / archive flag. Default FALSE for existing rows.
ALTER TABLE flights
    ADD COLUMN is_archived BOOLEAN NOT NULL DEFAULT FALSE;

-- 2. Track how the flight record was originally created (ML / LOCAL / AVIATIONSTACK).
ALTER TABLE flights
    ADD COLUMN data_source VARCHAR(20) NULL;

-- 3. Normalize existing rows as locally generated.
UPDATE flights
SET data_source = 'LOCAL'
WHERE data_source IS NULL;

-- 4. Index to speed up "active flights for route + date" checks used by preloader.
CREATE INDEX idx_flights_route_date_active
    ON flights(departure_airport_id, arrival_airport_id, departure_time, is_archived);

-- 5. Index to speed up archive cleanup scans.
CREATE INDEX idx_flights_arrival_archived
    ON flights(arrival_time, is_archived);
