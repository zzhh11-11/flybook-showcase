-- V53: Normalize remaining ICAO aircraft codes in flights.aircraft_type to IATA codes.
-- V52 already did this once, but LocalFlightService was still generating ICAO codes
-- (e.g. B738, A320) after V52, causing FK violations. This migration cleans up any
-- remaining ICAO codes so the FK constraint fk_flights_aircraft is satisfied.
--
-- Note: flights.aircraft_type collation was unified to utf8mb4_0900_ai_ci by V52,
-- matching aircrafts.code, so no explicit COLLATE is required on the subquery below.

-- Step 1: Map ICAO codes to IATA codes (matching aircrafts.code values).
UPDATE flights SET aircraft_type = '320' WHERE aircraft_type IN ('A320', 'A320N', 'A320-200', 'A320NEO', 'a320');
UPDATE flights SET aircraft_type = '321' WHERE aircraft_type IN ('A321', 'A321N', 'A21N', 'A321-200', 'A321NEO', 'a321');
UPDATE flights SET aircraft_type = '319' WHERE aircraft_type IN ('A319', 'A319-100', 'a319');
UPDATE flights SET aircraft_type = '332' WHERE aircraft_type IN ('A332', 'A330', 'A330-200', 'a330', 'a332');
UPDATE flights SET aircraft_type = '333' WHERE aircraft_type IN ('A333', 'A330-300');
UPDATE flights SET aircraft_type = '350' WHERE aircraft_type IN ('A350', 'A359', 'A350-900', 'a350');
UPDATE flights SET aircraft_type = '738' WHERE aircraft_type IN ('B738', 'B737', 'B737-800', '737-800', '737', 'b738', 'b737');
UPDATE flights SET aircraft_type = '73M' WHERE aircraft_type IN ('B73M', 'B737MAX', '737 MAX', '737 MAX 8', 'B737M');
UPDATE flights SET aircraft_type = '772' WHERE aircraft_type IN ('B772', 'B777', '777-200', '777', 'b777');
UPDATE flights SET aircraft_type = '773' WHERE aircraft_type IN ('B773', 'B77W', 'B777-300', 'B777-300ER', '777-300');
UPDATE flights SET aircraft_type = '787' WHERE aircraft_type IN ('B787', 'B788', 'B787-8', '787-8', 'b787');
UPDATE flights SET aircraft_type = '789' WHERE aircraft_type IN ('B789', 'B787-9', '787-9');
UPDATE flights SET aircraft_type = 'C91' WHERE aircraft_type IN ('C919', 'c919');
UPDATE flights SET aircraft_type = 'ARJ' WHERE aircraft_type IN ('ARJ21', 'ARJ21-700');
UPDATE flights SET aircraft_type = 'E90' WHERE aircraft_type IN ('E190', 'EMBRAER', 'e190');
UPDATE flights SET aircraft_type = 'E95' WHERE aircraft_type IN ('E195', 'E195-E2');

-- Step 2: Set remaining non-matching aircraft_types to NULL.
-- Any value with no IATA mapping in aircrafts (e.g. B739 / 737-900, CRJ, CR9 / CRJ900)
-- falls through here and is set to NULL so the FK constraint stays satisfied.
UPDATE flights SET aircraft_type = NULL
WHERE aircraft_type IS NOT NULL
  AND aircraft_type NOT IN (SELECT code FROM aircrafts);

-- Step 3: Verify (optional diagnostic query, commented out).
-- SELECT aircraft_type, COUNT(*) FROM flights WHERE aircraft_type IS NOT NULL GROUP BY aircraft_type;
