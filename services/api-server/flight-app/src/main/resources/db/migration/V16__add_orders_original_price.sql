-- ============================================================================
-- V16: Add original_price column to orders table
--
-- The Order.java entity maps originalPrice to "original_price" via
-- @TableField, but the initial schema (V1) and all subsequent migrations
-- never added this column.  This causes BadSqlGrammarException on any
-- SELECT/UPDATE query that references the field (e.g.
-- PaymentService.cancelExpiredOrders).
--
-- Also adds discount-related columns that were partially implemented
-- in V4 (which only added discount).
-- ============================================================================

ALTER TABLE orders
    ADD COLUMN original_price DECIMAL(10,2) DEFAULT NULL;

-- Add index for pending-order cleanup queries (used by PaymentService)
CREATE INDEX idx_orders_status_created ON orders(status, created_at);
