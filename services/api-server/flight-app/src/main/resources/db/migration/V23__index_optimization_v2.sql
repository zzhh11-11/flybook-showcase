-- ==========================================================================
-- V23: Database Index Optimization — Round 3
-- ==========================================================================
-- Purpose:
--   Optimizations for V8.9 feature additions and common slow query patterns:
--     1. Flight tracking queries (flight_no + departure_date)
--     2. Price alerts queries (user_id + target_price + date range)
--     3. Passenger queries (user_id + is_default + created_at)
--     4. Audit logs composite (user + action + created_at)
--     5. Order stats aggregation (status + created_at for date range sums)
--     6. Outbox event processing (status + created_at for polling)
--     7. Notification batching (user_id + is_read + created_at)
--
--   Note: All index names are unique across all migrations and compatible with
--   both MySQL and H2. Flyway migrations run exactly once, so idempotency
--   checks are not needed.
--
--   Renamed from original V23:
--     - idx_user_created on orders → idx_orders_user_created
--       (H2 requires schema-unique index names; V5 already used idx_user_created
--        on notifications)
-- ==========================================================================

-- ==========================================================================
-- 1. FLIGHTS — Flight tracking: flight_no + departure_time for date range
--    FlightTrackerService.trackFlight():
--      .eq(Flight::getFlightNo, flightNo)
--      .ge(Flight::getDepartureTime, dateStart)
--      .le(Flight::getDepartureTime, dateEnd)
--    This composite allows index-only scan for tracking queries.
-- ==========================================================================
CREATE INDEX idx_flight_no_departure ON flights (flight_no, departure_time);

-- ==========================================================================
-- 2. ORDERS — User order stats with date aggregation
--    AdminService.getOrderStats():
--      .eq(Order::getStatus, status)
--      .ge(Order::getCreatedAt, startDate)
--      .le(Order::getCreatedAt, endDate)
--    Enables efficient date-range aggregation for dashboard metrics.
-- ==========================================================================
CREATE INDEX idx_status_created ON orders (status, created_at);

-- ==========================================================================
-- 3. ORDERS — User order listing with status filter
--    OrderService.getMyOrders():
--      .eq(Order::getUserId, userId)
--      .eq(Order::getStatus, status)
--      .orderByDesc(Order::getCreatedAt)
--    Existing idx_user_status_created covers this, but adding for explicit
--    composite to ensure optimal query plan for status-filtered lists.
--    Renamed from idx_user_created to idx_orders_user_created to avoid H2
--    schema-unique name conflict with V5's idx_user_created on notifications.
-- ==========================================================================
CREATE INDEX idx_orders_user_created ON orders (user_id, created_at);

-- ==========================================================================
-- 4. OUTBOX EVENTS — Polling query for pending events
--    OutboxPublisher.pollPendingEvents():
--      .eq(OutboxEvent::getStatus, 'PENDING')
--      .orderByAsc(OutboxEvent::getCreatedAt)
--      .last("LIMIT 100")
--    High-frequency query (every 500ms) needs efficient index.
--    NOTE: Already created by V22 (idx_outbox_status_created) in CREATE TABLE.
--    Removed from V23 to avoid duplicate index error.
-- ==========================================================================

-- ==========================================================================
-- 5. OUTBOX EVENTS — Cleanup query for old completed events
--    OutboxPublisher.cleanup():
--      .eq(OutboxEvent::getStatus, 'COMPLETED')
--      .lt(OutboxEvent::getCreatedAt, cutoffDate)
--    NOTE: Already covered by V22's idx_outbox_status_created (status, created_at).
--    Removed from V23 to avoid redundant index.
-- ==========================================================================

-- ==========================================================================
-- 6. NOTIFICATIONS — Efficient batch mark-as-read
--    NotificationService.markAllAsRead():
--      .eq(Notification::getUserId, userId)
--      .eq(Notification::getIsRead, false)
--      .lt(Notification::getCreatedAt, beforeDate)
-- ==========================================================================
CREATE INDEX idx_user_unread_created ON notifications (user_id, is_read, created_at);

-- ==========================================================================
-- 7. AUDIT LOGS — Composite for admin audit filtering
--    AdminController.getAuditLogs():
--      .eq(AuditLog::getUserId, userId)  -- optional
--      .eq(AuditLog::getAction, action)  -- optional
--      .ge(AuditLog::getCreatedAt, startTime)
--      .le(AuditLog::getCreatedAt, endTime)
--      .orderByDesc(AuditLog::getCreatedAt)
-- ==========================================================================
CREATE INDEX idx_action_created ON audit_logs (action, created_at);

CREATE INDEX idx_user_action_created ON audit_logs (user_id, action, created_at);

-- ==========================================================================
-- 8. SEARCH HISTORY — Deduplication query for recent searches
--    SearchHistoryService.addSearch():
--      .eq(SearchHistory::getUserId, userId)
--      .eq(SearchHistory::getFromCode, fromCode)
--      .eq(SearchHistory::getToCode, toCode)
--      .eq(SearchHistory::getSearchDate, searchDate)
-- ==========================================================================
CREATE INDEX idx_user_route_date ON search_history (user_id, from_code, to_code, search_date);

-- ==========================================================================
-- 9. WAITING QUEUE — Expiry cleanup
--    WaitingService.cleanupExpired():
--      .eq(WaitingQueue::getStatus, 'WAITING')
--      .lt(WaitingQueue::getExpireAt, now)
-- ==========================================================================
CREATE INDEX idx_status_expire ON waiting_queue (status, expire_at);

-- ==========================================================================
-- 10. PAYMENT RECORDS — Channel-level reconciliation
--     PaymentService.getChannelStats():
--       .eq(PaymentRecord::getChannel, channel)
--       .eq(PaymentRecord::getStatus, 'SUCCESS')
--       .ge(PaymentRecord::getCreatedAt, startDate)
-- ==========================================================================
CREATE INDEX idx_channel_status_created ON payment_records (channel, status, created_at);

-- ==========================================================================
-- 11. USERS — Member level queries for VIP promotions
--     MemberService.getMembersByLevel():
--       .eq(User::getMemberLevel, level)
--       .ge(User::getMiles, minMiles)
-- ==========================================================================
CREATE INDEX idx_member_level_miles ON users (member_level, miles);

-- ==========================================================================
-- 12. USERS — OAuth user lookup
--     UserService.findByOAuth():
--       .eq(User::getOauthProvider, provider)
--       .eq(User::getOauthId, oauthId)
-- ==========================================================================
CREATE INDEX idx_oauth_provider_id ON users (oauth_provider, oauth_id);

-- ==========================================================================
-- 13. AIRPORTS — City search for autocomplete
--     AirportService.searchByCity():
--       .like(Airport::getCity, keyword)
-- ==========================================================================
CREATE INDEX idx_city ON airports (city);

-- ==========================================================================
-- 14. CABIN CLASSES — Multi-flight price comparison
--     FlightService.getPriceComparison():
--       .in(CabinClass::getFlightId, flightIds)
-- ==========================================================================
CREATE INDEX idx_flight_price ON cabin_classes (flight_id, price_multiplier);
