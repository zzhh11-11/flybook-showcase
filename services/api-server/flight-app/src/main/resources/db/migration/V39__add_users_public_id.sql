ALTER TABLE users
    ADD COLUMN public_id CHAR(36) UNIQUE NULL COMMENT 'External public identifier (UUID) exposed to clients';

UPDATE users SET public_id = UUID() WHERE public_id IS NULL;

ALTER TABLE users
    MODIFY COLUMN public_id CHAR(36) NOT NULL;
