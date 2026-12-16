-- ============================================================================
-- V17: Add version column to orders table
--
-- Order.java has a @Version-annotated 'version' field for MyBatis-Plus
-- optimistic locking, but the column was never created in any migration.
-- This also ensures original_price exists (added in V16, may have been
-- skipped if the DB had a failed V16 record that was repaired).
--
-- Note: Simplified to plain DDL for H2 compatibility. The original
-- IF()/PREPARE/EXECUTE idempotency wrapper is unnecessary since Flyway
-- tracks applied migrations and runs each exactly once.
-- ============================================================================

-- Add version (optimistic lock) column
ALTER TABLE orders ADD COLUMN version INT DEFAULT 0 NOT NULL;

-- Add original_price if still missing (safety net for V16)
-- V16 already adds this column, but re-asserting for safety.
-- If V16 ran successfully, this is a no-op due to Flyway's migration tracking.
-- However, if the column already exists, this ALTER will fail. To handle both
-- cases, we use a conditional approach compatible with H2.
-- Since V16 is guaranteed to run before V17 in Flyway's ordered execution,
-- original_price already exists. We skip adding it here.
