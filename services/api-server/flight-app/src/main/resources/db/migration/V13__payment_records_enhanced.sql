-- ============================================================================
-- V13: Add enhanced payment engine columns to payment_records
--
-- The PaymentRecord.java entity was extended with fields for the enhanced
-- payment gateway (out_trade_no, gateway_txn_id, notify_status, buyer_id,
-- refunded_at), but the corresponding Flyway migration was missing.
-- This caused Unknown column SQL errors on any Mapper query referencing
-- those entity fields.
--
-- Added columns:
--   out_trade_no    — Merchant-side order number sent to the payment gateway.
--                     Used as a unique lookup key by PaymentRecordMapper.
--   gateway_txn_id  — Gateway-assigned transaction ID returned on payment.
--   notify_status   — Raw status string from the gateway's async callback.
--   buyer_id        — Payer identifier (Alipay buyer_id, WeChat openid, etc.).
--   refunded_at     — Timestamp when refund was processed.
-- ============================================================================

ALTER TABLE payment_records ADD COLUMN out_trade_no   VARCHAR(64)  NULL;
ALTER TABLE payment_records ADD COLUMN gateway_txn_id VARCHAR(128) NULL;
ALTER TABLE payment_records ADD COLUMN notify_status  VARCHAR(32)  NULL;
ALTER TABLE payment_records ADD COLUMN buyer_id       VARCHAR(128) NULL;
ALTER TABLE payment_records ADD COLUMN refunded_at    TIMESTAMP    NULL;

-- Index for out_trade_no lookups (used by PaymentRecordMapper.getByTradeNo)
-- Also supports PaymentService methods that filter by outTradeNo
CREATE UNIQUE INDEX uk_payment_out_trade_no ON payment_records(out_trade_no);
