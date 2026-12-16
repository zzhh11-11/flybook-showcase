-- V57: 为 change_refunds 增加 updated_at 列，支持售后审核统计/趋势/SLA 等查询。
-- 历史数据 updated_at 兜底为 created_at；后续 update 自动刷新（ON UPDATE CURRENT_TIMESTAMP）。
-- enhance-after-sales-audit-v2 spec 的 getAfterSalesStats / getAfterSalesTrend 等方法依赖此列。

ALTER TABLE change_refunds ADD COLUMN updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP;

UPDATE change_refunds SET updated_at = created_at WHERE updated_at IS NULL;

CREATE INDEX idx_change_refunds_updated_at ON change_refunds(updated_at);
