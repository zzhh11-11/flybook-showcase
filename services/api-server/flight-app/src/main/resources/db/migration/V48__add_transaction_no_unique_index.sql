-- ============================================================================
-- V48: payment_records.transaction_no 唯一索引
--
-- transaction_no 为业务侧生成的交易号，需保证全局唯一以防止重复入账。
-- MySQL 唯一索引允许多个 NULL，未支付（未生成交易号）的记录不受影响。
-- ============================================================================

ALTER TABLE payment_records
    ADD UNIQUE INDEX uk_payment_records_transaction_no (transaction_no);
