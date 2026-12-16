-- Add before_value, after_value, status columns to audit_logs for change tracking.
-- Uses plain ALTER TABLE (standard SQL, compatible with both MySQL and H2).
-- Flyway tracks applied migrations, so idempotency checks are not needed.

ALTER TABLE audit_logs ADD COLUMN before_value TEXT;
ALTER TABLE audit_logs ADD COLUMN after_value TEXT;
ALTER TABLE audit_logs ADD COLUMN status VARCHAR(20) DEFAULT 'SUCCESS';

-- Add index for action type queries
CREATE INDEX idx_audit_logs_action ON audit_logs(action);
