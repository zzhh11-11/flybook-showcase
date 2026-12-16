-- ==========================================================================
-- V9: Performance Indexes — Round 2 (post-V5 audit)
-- ==========================================================================
-- Purpose:
--   V5 covered 21 index patterns.  This migration addresses gaps discovered
--   during the V7.5 performance audit:
--     1. seats(flight_id, cabin_class_id, status) — the most critical missing
--        composite.  V5 added (flight_id, status) but the cabin_class_id column
--        is the second most common filter in FlightService.toFlightVO.
--     2. flights(status) — flight list filtering by status in admin exports.
--     3. orders(group_order_no, created_at) — time-range pagination on group
--        booking queries.
--     4. orders(status, price) — covering index for dashboard revenue sum.
--
--   Removed from original V9 (already created by earlier migrations):
--     - idx_passengers_user_id  (created by V7 in CREATE TABLE)
--     - idx_cabin_classes_flight_id (created by V1)
--
--   Note: All index names are unique across all migrations and compatible with
--   both MySQL and H2. Flyway migrations run exactly once, so idempotency
--   checks are not needed.
-- ==========================================================================

-- ==========================================================================
-- 1. SEATS — composite for FlightService.toFlightVO cabin+status filtering:
--    seatMapper.selectList(.eq(Seat::getFlightId, flight.getId()))
--    then grouped by cabinClassId in-memory, filtered by status="AVAILABLE".
--    Adding cabin_class_id to the index allows the DB to pre-filter both
--    cabin and status, reducing in-memory work.
-- ==========================================================================
CREATE INDEX idx_seats_flight_cabin ON seats (flight_id, cabin_class_id, status);

-- ==========================================================================
-- 2. FLIGHTS — status-only index for AdminController flight listing filters.
--    e.g., .eq(Flight::getStatus, 'NORMAL') in export/admin list queries.
--    V5 covered search composite and flight_no, but no bare status index.
-- ==========================================================================
CREATE INDEX idx_flights_status ON flights (status);

-- ==========================================================================
-- 3. ORDERS — group-order list with time ordering (batch booking display).
--    OrderService.getOrdersByGroupNo already benefits from V5's
--    idx_group_order_no, but adding created_at supports DESC ordering
--    without a filesort on large group bookings.
-- ==========================================================================
CREATE INDEX idx_group_no_created ON orders (group_order_no, created_at);

-- ==========================================================================
-- 4. ORDERS — covering index for AdminService dashboard revenue sum.
--    Currently loads ALL PAID order entities into memory to sum prices:
--      orderMapper.selectList(.eq(Order::getStatus, "PAID"))
--    This index includes price so a future SQL-based SUM can use it.
-- ==========================================================================
CREATE INDEX idx_orders_status_price ON orders (status, price);
