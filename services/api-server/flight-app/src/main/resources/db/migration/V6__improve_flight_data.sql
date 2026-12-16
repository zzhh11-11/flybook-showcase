-- ==========================================================================
-- V6: Flight Data Quality Improvement
-- ==========================================================================
-- Purpose:
--   1. Ensure core airlines (IATA codes) exist in the airlines table
--   2. Add missing Chinese airports to the airports table
--   3. Clean invalid future flights where departure_airport_id == arrival_airport_id
-- ==========================================================================

-- ==========================================================================
-- 1. Airlines: ensure all 10 major Chinese carriers are present
--    (V2 already seeded most; INSERT IGNORE ensures idempotency)
-- ==========================================================================
INSERT IGNORE INTO airlines (code, name) VALUES ('CA', '中国国航');
INSERT IGNORE INTO airlines (code, name) VALUES ('MU', '东方航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('CZ', '南方航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('HU', '海南航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('3U', '四川航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('MF', '厦门航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('ZH', '深圳航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('SC', '山东航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('9C', '春秋航空');
INSERT IGNORE INTO airlines (code, name) VALUES ('HO', '吉祥航空');

-- ==========================================================================
-- 2. Airports: add airports present in OpenFlights dataset but missing from V2
--    Uses INSERT IGNORE to skip duplicates.
--    V2 already has: PEK, SHA, CAN, SZX, CTU, HGH, WUH, CKG, XIY, KMG,
--                     PKX, PVG, TFU, NKG, CSX, CGO, SYX, TAO, DLC, XMN
-- ==========================================================================
INSERT IGNORE INTO airports (code, name, city) VALUES ('FOC', '福州长乐国际机场', '福州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('KWE', '贵阳龙洞堡国际机场', '贵阳');
INSERT IGNORE INTO airports (code, name, city) VALUES ('LHW', '兰州中川国际机场', '兰州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('NNG', '南宁吴圩国际机场', '南宁');
INSERT IGNORE INTO airports (code, name, city) VALUES ('SHE', '沈阳桃仙国际机场', '沈阳');
INSERT IGNORE INTO airports (code, name, city) VALUES ('TSN', '天津滨海国际机场', '天津');
INSERT IGNORE INTO airports (code, name, city) VALUES ('TYN', '太原武宿国际机场', '太原');
INSERT IGNORE INTO airports (code, name, city) VALUES ('WNZ', '温州龙湾国际机场', '温州');
INSERT IGNORE INTO airports (code, name, city) VALUES ('YNT', '烟台蓬莱国际机场', '烟台');
INSERT IGNORE INTO airports (code, name, city) VALUES ('ZUH', '珠海金湾机场', '珠海');
INSERT IGNORE INTO airports (code, name, city) VALUES ('TNA', '济南遥墙国际机场', '济南');
INSERT IGNORE INTO airports (code, name, city) VALUES ('LJG', '丽江三义国际机场', '丽江');
INSERT IGNORE INTO airports (code, name, city) VALUES ('INC', '银川河东国际机场', '银川');
INSERT IGNORE INTO airports (code, name, city) VALUES ('URC', '乌鲁木齐地窝堡国际机场', '乌鲁木齐');
INSERT IGNORE INTO airports (code, name, city) VALUES ('HRB', '哈尔滨太平国际机场', '哈尔滨');
INSERT IGNORE INTO airports (code, name, city) VALUES ('CGQ', '长春龙嘉国际机场', '长春');
INSERT IGNORE INTO airports (code, name, city) VALUES ('HET', '呼和浩特白塔国际机场', '呼和浩特');
INSERT IGNORE INTO airports (code, name, city) VALUES ('NGB', '宁波栎社国际机场', '宁波');
INSERT IGNORE INTO airports (code, name, city) VALUES ('HAK', '海口美兰国际机场', '海口');
INSERT IGNORE INTO airports (code, name, city) VALUES ('LZO', '泸州云龙机场', '泸州');

-- ==========================================================================
-- 3. Clean invalid future flights where departure == arrival
--    Delete dependent records in correct FK dependency order
--    (child tables first, parent tables last).
--    Only targets future flights to avoid touching historical data.
--
--    Note: Uses standard SQL subqueries instead of MySQL multi-table DELETE
--    syntax (DELETE alias FROM ...) for H2 compatibility.
-- ==========================================================================

-- FK dependency order:
--   change_refunds → orders → seats → flights
--   change_refunds → orders → flights (direct)
--   flight_inventory_segments → flights
--   waiting_queue → flights
--   cabin_classes → flights

-- 3a. Delete change/refund records linked via orders to invalid flights (deepest child)
DELETE FROM change_refunds
WHERE order_id IN (
    SELECT o.id FROM orders o
    INNER JOIN flights f ON o.flight_id = f.id
    WHERE f.departure_airport_id = f.arrival_airport_id
      AND f.departure_time > NOW()
);

-- 3b. Delete orders for invalid flights (references both seats and flights)
DELETE FROM orders
WHERE flight_id IN (
    SELECT id FROM flights
    WHERE departure_airport_id = arrival_airport_id
      AND departure_time > NOW()
);

-- 3c. Delete flight inventory segments for invalid flights
DELETE FROM flight_inventory_segments
WHERE flight_id IN (
    SELECT id FROM flights
    WHERE departure_airport_id = arrival_airport_id
      AND departure_time > NOW()
);

-- 3d. Delete waiting queue entries for invalid flights
DELETE FROM waiting_queue
WHERE flight_id IN (
    SELECT id FROM flights
    WHERE departure_airport_id = arrival_airport_id
      AND departure_time > NOW()
);

-- 3e. Delete seats for invalid flights (now safe — orders have been deleted)
DELETE FROM seats
WHERE flight_id IN (
    SELECT id FROM flights
    WHERE departure_airport_id = arrival_airport_id
      AND departure_time > NOW()
);

-- 3f. Delete cabin classes for invalid flights
DELETE FROM cabin_classes
WHERE flight_id IN (
    SELECT id FROM flights
    WHERE departure_airport_id = arrival_airport_id
      AND departure_time > NOW()
);

-- 3g. Finally, delete the invalid flights themselves
DELETE FROM flights
WHERE departure_airport_id = arrival_airport_id
  AND departure_time > NOW();

-- ==========================================================================
-- Note: Aircraft types (B737-800, A320-200, A330-300, B787-9, A350-900)
-- are stored as free-text in flights.aircraft_type and are assigned
-- dynamically at runtime by OpenFlightsDataLoader.getRandomAircraftType()
-- from planes_cn.csv. No separate aircraft_types table is needed.
-- ==========================================================================
