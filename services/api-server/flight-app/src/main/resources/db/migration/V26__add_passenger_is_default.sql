-- ==========================================================================
-- V26: Add is_default column to passengers table
-- ==========================================================================
-- Purpose:
--   Allows users to mark one of their frequently-used passengers as the
--   default, so it is pre-selected during booking. Only one passenger per
--   user can be the default at any time (enforced at the application layer
--   by PassengerService.setDefault).
-- ==========================================================================

ALTER TABLE passengers
    ADD COLUMN is_default TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否为默认乘客（0=否，1=是）' AFTER ticket_type;

-- Index to speed up "find current default for user" queries
CREATE INDEX idx_passengers_user_default ON passengers(user_id, is_default);
