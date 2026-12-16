ALTER TABLE users
    ADD COLUMN refresh_token_version INT NOT NULL DEFAULT 1 COMMENT 'Refresh token version; increment to invalidate all issued refresh tokens for this user.';
