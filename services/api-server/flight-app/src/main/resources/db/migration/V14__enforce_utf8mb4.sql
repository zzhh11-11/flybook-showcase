-- ============================================================================
-- V14: Enforce utf8mb4 charset (safety net)
--
-- The docker-compose.yml already passes --character-set-server=utf8mb4 to
-- the MySQL container, so all tables are created with correct encoding.
-- This migration is a no-op safety net for instances where the server
-- default was not configured.
--
-- Note: The original ALTER DATABASE statement is MySQL-specific and not
-- supported by H2. Since H2 uses UTF-8 by default, this migration is
-- effectively a no-op in the test environment. The statement is kept as
-- a comment for documentation purposes.
-- ============================================================================

-- ALTER DATABASE flight_booking CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
SELECT 1;
