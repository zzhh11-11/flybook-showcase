-- ============================================================================
-- V53: Add foreign key constraints to payment_records table
--
-- payment_records.order_id -> orders(id) ON DELETE CASCADE
-- payment_records.user_id  -> users(id)  ON DELETE CASCADE
--
-- NOTE: If orphan records exist (order_id / user_id pointing to non-existent
-- rows), adding the FK constraint would fail. We clean them up first.
-- ============================================================================

-- Clean orphan records before adding constraints
DELETE FROM payment_records WHERE order_id NOT IN (SELECT id FROM orders);
DELETE FROM payment_records WHERE user_id NOT IN (SELECT id FROM users);

-- order_id references orders(id)
ALTER TABLE payment_records
ADD CONSTRAINT fk_payment_records_order_id
FOREIGN KEY (order_id) REFERENCES orders(id) ON DELETE CASCADE;

-- user_id references users(id)
ALTER TABLE payment_records
ADD CONSTRAINT fk_payment_records_user_id
FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE;
