-- V41: Widen users PII columns to store AES-GCM ciphertext with enc: prefix.
-- Actual encryption of existing plaintext rows is performed at application
-- startup by PiiMigrationRunner, because the AES key is injected via the
-- PII_ENCRYPTION_KEY environment variable and is not available to pure SQL.

ALTER TABLE users MODIFY COLUMN real_name VARCHAR(255);
ALTER TABLE users MODIFY COLUMN id_card VARCHAR(255);
ALTER TABLE users MODIFY COLUMN phone VARCHAR(255);
ALTER TABLE users MODIFY COLUMN email VARCHAR(255);
