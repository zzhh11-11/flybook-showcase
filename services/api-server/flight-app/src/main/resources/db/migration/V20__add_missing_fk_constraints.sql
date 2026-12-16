-- ==========================================================================
-- V20: Add missing FK constraints for data integrity
-- ==========================================================================
-- This migration addresses the intentionally missing FK constraints noted in V1:
--
-- 1. audit_logs.user_id -> users(id):
--    Users may be deleted, but audit logs should be preserved for compliance.
--    Using ON DELETE SET NULL so audit records remain with user_id = NULL.
--
-- 2. change_refunds.new_order_id -> orders(id):
--    For CHANGE operations, the new_order_id may be NULL initially (new order
--    not yet created). If the new order is later deleted, the change_refund
--    record should remain with new_order_id = NULL.
--    Using ON DELETE SET NULL to preserve change history.
-- ==========================================================================

-- Add FK for audit_logs.user_id (using SET NULL to preserve audit records)
ALTER TABLE audit_logs
    ADD CONSTRAINT fk_audit_logs_user_id
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL;

-- Add FK for change_refunds.new_order_id (using SET NULL to preserve change history)
ALTER TABLE change_refunds
    ADD CONSTRAINT fk_change_refunds_new_order_id
    FOREIGN KEY (new_order_id) REFERENCES orders(id) ON DELETE SET NULL;
