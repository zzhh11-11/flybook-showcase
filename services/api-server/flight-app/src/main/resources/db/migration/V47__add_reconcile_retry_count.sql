-- ============================================================================
-- V47: payment_records 增加对账重试次数字段
--
-- 对账任务在发现 payment_records 与渠道侧状态不一致时进行重试，超过
-- 最大重试次数后将该记录写入支付死信表（payment_dead_letter）由人工
-- 或定时任务处理，避免对账任务无限重试占用资源。
--
-- 字段说明：
--   reconcile_retry_count — 对账重试次数，达到 maxRetry 后写死信
-- ============================================================================

ALTER TABLE payment_records
    ADD COLUMN reconcile_retry_count INT NOT NULL DEFAULT 0 COMMENT '对账重试次数';

-- 便于对账查询过滤待重试记录
CREATE INDEX idx_payment_records_reconcile ON payment_records(reconcile_retry_count);
