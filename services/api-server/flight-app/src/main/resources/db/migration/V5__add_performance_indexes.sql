-- V5: Add performance indexes for common query patterns
-- Analysis based on Java service query patterns (FlightService, OrderService,
-- AdminController, PaymentService, WaitingService, NotificationService, etc.)
--
-- Note: All index names are unique and do not conflict with V1's indexes.
-- Flyway migrations run exactly once, so idempotency checks are not needed.
-- This plain CREATE INDEX syntax is compatible with both MySQL and H2.

-- ==========================================================================
-- 1. FLIGHTS — composite index for the primary search query:
--    FlightService.searchFlights lines 107-111:
--      .eq(Flight::getDepartureAirportId, ...)
--      .eq(Flight::getArrivalAirportId, ...)
--      .ge(Flight::getDepartureTime, dayStart)
--      .le(Flight::getDepartureTime, dayEnd)
-- ==========================================================================
CREATE INDEX idx_dep_arr_time ON flights (departure_airport_id, arrival_airport_id, departure_time);

-- ==========================================================================
-- 2. FLIGHTS — flight_no lookup (FlightService line 84):
--      flightMapper.selectOne(.eq(Flight::getFlightNo, ...))
-- ==========================================================================
CREATE INDEX idx_flight_no ON flights (flight_no);

-- ==========================================================================
-- 3. FLIGHTS — departure_time for date-range and ORDER BY DESC in admin exports
--    ExportService.exportFlightsToCsv: orderByDesc(Flight::getDepartureTime)
-- ==========================================================================
CREATE INDEX idx_departure_time ON flights (departure_time);

-- ==========================================================================
-- 4. ORDERS — composite index for dashboard stats and user order listing:
--    AdminService.getDashboardStats line 156:
--      .eq(Order::getStatus, 'PAID')  -- scans all PAID orders
--    OrderService.getMyOrders line 272:
--      .eq(Order::getUserId, userId)
--      .orderByDesc(Order::getCreatedAt)
--    OrderStatsService.getStats line 30:
--      .eq(Order::getUserId, userId)  -- fetches ALL user orders
-- ==========================================================================
CREATE INDEX idx_user_status_created ON orders (user_id, status, created_at);

-- ==========================================================================
-- 5. ORDERS — for notification broadcast (NotificationService line 42-44):
--      .eq(Order::getFlightId, flightId)
--      .in(Order::getStatus, 'PAID', 'PENDING')
-- ==========================================================================
CREATE INDEX idx_flight_status ON orders (flight_id, status);

-- ==========================================================================
-- 6. ORDERS — group booking queries (OrderService.getOrdersByGroupNo line 316):
--      .eq(Order::getGroupOrderNo, groupOrderNo)
--    Missing from current DB indexes.
-- ==========================================================================
CREATE INDEX idx_group_order_no ON orders (group_order_no);

-- ==========================================================================
-- 7. ORDERS — status-only filter for dashboard (AdminService line 156):
--      selectCount(.eq(Order::getStatus, 'PAID'))
-- ==========================================================================
CREATE INDEX idx_status ON orders (status);

-- ==========================================================================
-- 8. SEATS — composite index for available seat count inside toFlightVO:
--    FlightService.toFlightVO lines 360-378:
--      seatMapper.selectList(.eq(Seat::getFlightId, flight.getId()))
--      then filters in memory: filter(s -> "AVAILABLE".equals(s.getStatus()))
--    EXPLAIN confirmed: uses uk_flight_seat but "Using where" filter on 208 rows
-- ==========================================================================
-- Renamed from idx_flight_status to avoid H2 schema-unique name conflict with
-- the orders table index of the same name (H2 requires globally unique index names).
CREATE INDEX idx_seats_flight_status ON seats (flight_id, status);

-- ==========================================================================
-- 9. SEATS — status-only index for filtering (missing from current DB):
--    V1 had CREATE INDEX idx_seats_status but it didn't survive in actual DB
-- Renamed from idx_status to idx_seats_status_v5 to avoid H2 schema-unique name
-- conflict with the orders table index of the same name.
-- ==========================================================================
CREATE INDEX idx_seats_status_v5 ON seats (status);

-- ==========================================================================
-- 10. WAITING QUEUE — composite for notifyNext query:
--     WaitingService.notifyNext lines 93-97:
--       .eq(WaitingQueue::getFlightId, flightId)
--       .eq(WaitingQueue::getStatus, 'WAITING')
--       .orderByAsc(WaitingQueue::getPosition)
--       .last("LIMIT 1")
--     EXPLAIN confirmed: "Using where; Using filesort"
-- ==========================================================================
CREATE INDEX idx_flight_status_pos ON waiting_queue (flight_id, status, position);

-- ==========================================================================
-- 11. WAITING QUEUE — duplicate check in joinQueue (WaitingService line 36):
--       .eq(WaitingQueue::getFlightId, flightId)
--       .eq(WaitingQueue::getUserId, userId)
--       .eq(WaitingQueue::getStatus, 'WAITING')
-- ==========================================================================
CREATE INDEX idx_flight_user_status ON waiting_queue (flight_id, user_id, status);

-- ==========================================================================
-- 12. PAYMENT RECORDS — composite for payment status polling:
--     PaymentService.queryPaymentStatus lines 173-177:
--       .eq(PaymentRecord::getOrderId, orderId)
--       .orderByDesc(PaymentRecord::getCreatedAt)
--     PaymentService.processRefund lines 202-207:
--       .eq(PaymentRecord::getOrderId, orderId)
--       .eq(PaymentRecord::getStatus, 'SUCCESS')
-- ==========================================================================
CREATE INDEX idx_order_status_created ON payment_records (order_id, status, created_at);

-- ==========================================================================
-- 13. PAYMENT RECORDS — user-level payment queries (missing from current DB):
--     V1 had idx_payment_records_user but missing from current DB
-- ==========================================================================
CREATE INDEX idx_user_id ON payment_records (user_id);

-- ==========================================================================
-- 14. NOTIFICATIONS — composite for unread count and mark-all-as-read:
--     NotificationService.getUnreadCount lines 82-85:
--       .eq(Notification::getUserId, userId)
--       .eq(Notification::getIsRead, false)
--     NotificationService.markAllAsRead lines 97-100:
--       .eq(Notification::getUserId, userId)
--       .eq(Notification::getIsRead, false)
--     V1 had idx_notifications_user_read but missing from current DB
-- ==========================================================================
CREATE INDEX idx_user_read ON notifications (user_id, is_read);

-- ==========================================================================
-- 15. NOTIFICATIONS — for ordered listing (NotificationService.getMyNotifications):
--       .eq(Notification::getUserId, userId)
--       .orderByDesc(Notification::getCreatedAt)
-- ==========================================================================
CREATE INDEX idx_user_created ON notifications (user_id, created_at);

-- ==========================================================================
-- 16. AUDIT LOGS — time-range filtering for admin query:
--     AdminController.getAuditLogs lines 162-169:
--       .ge(AuditLog::getCreatedAt, startTime)
--       .le(AuditLog::getCreatedAt, endTime)
--       .orderByDesc(AuditLog::getCreatedAt)
--     Missing from current DB.
-- ==========================================================================
CREATE INDEX idx_created_at ON audit_logs (created_at);

-- ==========================================================================
-- 17. AUDIT LOGS — user filtering (AdminController line 164):
--       .eq(AuditLog::getUserId, userId)
--     Missing from current DB.
-- Renamed from idx_user_id to idx_audit_logs_user_v5 to avoid H2 schema-unique
-- name conflict with the payment_records table index of the same name.
-- ==========================================================================
CREATE INDEX idx_audit_logs_user_v5 ON audit_logs (user_id);

-- ==========================================================================
-- 18. AUDIT LOGS — action filtering (AdminController line 163):
--       .eq(AuditLog::getAction, action)
-- ==========================================================================
CREATE INDEX idx_action ON audit_logs (action);

-- ==========================================================================
-- 19. SEARCH HISTORY — recent searches by user:
--     SearchHistoryService.getRecentSearches lines 35-41:
--       .eq(SearchHistory::getUserId, userId)
--       .orderByDesc(SearchHistory::getCreatedAt)
--       .last("LIMIT 10")
-- ==========================================================================
CREATE INDEX idx_search_user_created ON search_history (user_id, created_at);

-- ==========================================================================
-- 20. FLIGHT INVENTORY SEGMENTS — inventory query (InventoryService lines 59-63):
--       .eq(FlightInventorySegment::getFlightId, flightId)
--       .eq(FlightInventorySegment::getCabinClassId, cabinClassId)
--       .gt(FlightInventorySegment::getAvailableSeats, 0)
--     UNIQUE KEY already covers (flight_id, cabin_class_id, segment_no),
--     but not (flight_id, cabin_class_id, available_seats).
--     This composite speeds up the have-availability check and the Redis fallback.
-- ==========================================================================
CREATE INDEX idx_flight_cabin_avail ON flight_inventory_segments (flight_id, cabin_class_id, available_seats);

-- ==========================================================================
-- 21. CHANGE REFUNDS — refund history by order for audits:
--     OrderService.refundOrder and changeOrder insert into change_refunds,
--     but there's no query by type+order. Future-proofing for admin queries.
-- ==========================================================================
CREATE INDEX idx_order_type ON change_refunds (order_id, type);
