-- V43: Change token_version and refresh_token_version from INT to VARCHAR(36).
-- Using UUID v4 instead of sequential integers prevents attackers from
-- predicting the next valid version number after a password reset.
-- Existing integer values are simply cast to their string representation
-- (they will be replaced with UUIDs on the next password change/reset).
ALTER TABLE users MODIFY COLUMN token_version VARCHAR(36) NOT NULL DEFAULT '';
ALTER TABLE users MODIFY COLUMN refresh_token_version VARCHAR(36) NOT NULL DEFAULT '';
