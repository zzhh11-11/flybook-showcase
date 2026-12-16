-- V52: Normalize flights.aircraft_type to match aircrafts.code, then add FK constraint.
-- Step 1: Map common free-text aircraft types to standard codes.
UPDATE flights SET aircraft_type = '320' WHERE aircraft_type IN ('A320', 'a320', 'A320-200', 'A320NEO');
UPDATE flights SET aircraft_type = '321' WHERE aircraft_type IN ('A321', 'a321', 'A321-200', 'A321NEO');
UPDATE flights SET aircraft_type = '738' WHERE aircraft_type IN ('B738', 'b738', '737-800', '737', 'B737-800', 'B737');
UPDATE flights SET aircraft_type = '73M' WHERE aircraft_type IN ('B73M', '737 MAX', '737 MAX 8', 'B737 MAX');
UPDATE flights SET aircraft_type = '772' WHERE aircraft_type IN ('B772', '777-200', '777', 'B777');
UPDATE flights SET aircraft_type = '773' WHERE aircraft_type IN ('B773', '777-300', 'B777-300', 'B777-300ER');
UPDATE flights SET aircraft_type = '787' WHERE aircraft_type IN ('B787', '787-8', 'B787-8');
UPDATE flights SET aircraft_type = '332' WHERE aircraft_type IN ('A330', 'A330-200', 'a330');
UPDATE flights SET aircraft_type = 'C91' WHERE aircraft_type IN ('C919', 'c919');
UPDATE flights SET aircraft_type = 'ARJ' WHERE aircraft_type IN ('ARJ21', 'ARJ21-700');
UPDATE flights SET aircraft_type = '789' WHERE aircraft_type IN ('B789', '787-9', 'B787-9');
UPDATE flights SET aircraft_type = '350' WHERE aircraft_type IN ('A350', 'A350-900');
UPDATE flights SET aircraft_type = '333' WHERE aircraft_type IN ('A330-300');
UPDATE flights SET aircraft_type = 'E90' WHERE aircraft_type IN ('E190', 'EMBRAER');
UPDATE flights SET aircraft_type = 'E95' WHERE aircraft_type IN ('E195', 'E195-E2');

-- Step 2: Set remaining non-matching aircraft_types to NULL.
-- Note: flights.aircraft_type uses utf8mb4_unicode_ci while aircrafts.code uses utf8mb4_0900_ai_ci.
-- Use explicit COLLATE to avoid ERROR 1267 (Illegal mix of collations) on the NOT IN subquery.
UPDATE flights SET aircraft_type = NULL
WHERE aircraft_type IS NOT NULL
  AND aircraft_type NOT IN (SELECT code COLLATE utf8mb4_unicode_ci FROM aircrafts);

-- Step 3: Unify collation of flights.aircraft_type to match aircrafts.code (utf8mb4_0900_ai_ci).
-- This is required for the FK constraint: MySQL requires parent and child columns to share
-- the exact same collation, otherwise ALTER TABLE ADD CONSTRAINT fails with
-- ERROR 3780 (HY000): Referencing column 'aircraft_type' and referenced column 'code' have
-- incompatible column types/collations.
ALTER TABLE flights MODIFY aircraft_type VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL;

-- Step 4: Add a proper index and FK constraint.
CREATE INDEX idx_flights_aircraft_type ON flights(aircraft_type);
ALTER TABLE flights ADD CONSTRAINT fk_flights_aircraft
    FOREIGN KEY (aircraft_type) REFERENCES aircrafts(code)
    ON DELETE SET NULL ON UPDATE CASCADE;
