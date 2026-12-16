-- V15__add_passenger_seat_id.sql
-- Purpose: Add seat_id column to passengers table so the backend can persist
--          the seat preference sent by the frontend (previously silently dropped).

ALTER TABLE passengers
    ADD COLUMN seat_id BIGINT DEFAULT NULL
    COMMENT 'Preferred seat ID (optional). Foreign-key to seats.id.';

-- Index for lookups by seat preference
CREATE INDEX idx_passengers_seat_id ON passengers(seat_id);
