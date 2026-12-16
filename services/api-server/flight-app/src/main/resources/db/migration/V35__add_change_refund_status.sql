-- V35: 为 change_refunds 增加售后工单状态列，支持 PENDING / APPROVED / REJECTED 筛选。
-- 历史记录已完成的退款/改签均视为 APPROVED；原 REFUND_REJECT 类型统一归并为 REFUND 并标记为 REJECTED。

ALTER TABLE change_refunds ADD COLUMN status VARCHAR(20) DEFAULT 'APPROVED' COMMENT 'PENDING / APPROVED / REJECTED';

UPDATE change_refunds SET type = 'REFUND' WHERE type = 'REFUND_REJECT';
UPDATE change_refunds SET status = 'REJECTED' WHERE type = 'REFUND' AND refund_amount = 0 AND fee = 0;

CREATE INDEX idx_change_refunds_status ON change_refunds(status);
