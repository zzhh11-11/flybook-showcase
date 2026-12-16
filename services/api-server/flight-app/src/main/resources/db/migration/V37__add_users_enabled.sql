-- Add enabled/status column to users table for admin user management.
-- Existing users default to enabled so current accounts remain active.

ALTER TABLE users ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE;
