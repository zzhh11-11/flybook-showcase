-- Add avatar URL column to users table.
-- Stores the relative URL returned by POST /api/user/avatar (e.g. /api/user/avatar/file/123/abc.jpg).
-- Nullable so existing rows are unaffected.

ALTER TABLE users ADD COLUMN avatar_url VARCHAR(255) DEFAULT NULL;
