-- Add token_version column to users table for JWT token invalidation.
-- When a user changes their password, token_version is incremented,
-- causing all previously issued JWTs to be rejected.
ALTER TABLE users ADD COLUMN token_version INT NOT NULL DEFAULT 1;
