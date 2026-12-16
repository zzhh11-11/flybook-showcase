-- ==========================================================================
-- V8: Add group_id column for human-readable multi-passenger group identifier
-- ==========================================================================
-- Purpose:
--   The existing group_order_no uses UUID fragments for internal tracking.
--   This migration adds a human-readable group_id column with format
--   GRP-{timestamp}-{random4digits} for customer-facing display and support
--   reference. Both columns coexist: group_order_no for internal joins,
--   group_id for external display.
--
--   Note: Simplified to plain DDL for H2 compatibility. The original MySQL
--   IF()/PREPARE/EXECUTE idempotency wrapper is unnecessary since Flyway
--   tracks applied migrations and runs each exactly once.
-- ==========================================================================

-- Add group_id column
ALTER TABLE orders ADD COLUMN group_id VARCHAR(30) DEFAULT NULL;

-- Create index on group_id
CREATE INDEX idx_orders_group_id ON orders(group_id);
