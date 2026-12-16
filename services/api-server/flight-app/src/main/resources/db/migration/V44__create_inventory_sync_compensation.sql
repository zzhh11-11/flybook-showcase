-- ============================================================================
-- V44: 库存同步补偿表
--
-- 支付成功后触发 InventorySyncEvent，由 InventorySyncListener 异步消费。
-- 若同步失败，写入此表由 InventorySyncCompensationRunner 定时重试（每 5 分钟，
-- 最多 3 次），确保 Redis 库存与 DB 已售座位数最终一致。
--
-- 字段说明：
--   order_id      — 触发同步的订单 ID
--   flight_id     — 航班 ID
--   seat_id       — 座位 ID
--   status        — PENDING / SUCCESS / FAILED
--   retry_count   — 已重试次数
--   error_msg     — 最近一次失败原因
-- ============================================================================

CREATE TABLE inventory_sync_compensation (
    id           BIGINT       AUTO_INCREMENT PRIMARY KEY,
    order_id     BIGINT       NOT NULL                  COMMENT '触发同步的订单 ID',
    flight_id    BIGINT       NOT NULL                  COMMENT '航班 ID',
    seat_id      BIGINT       NULL                      COMMENT '座位 ID',
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / SUCCESS / FAILED',
    retry_count  INT          NOT NULL DEFAULT 0        COMMENT '已重试次数',
    error_msg    TEXT         NULL                      COMMENT '最近一次失败原因',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP                              COMMENT '创建时间',
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP    COMMENT '更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库存同步补偿表';

-- 扫描 PENDING 且未超重试次数的记录
CREATE INDEX idx_sync_comp_status_retry ON inventory_sync_compensation(status, retry_count);
-- 按航班查询历史同步记录
CREATE INDEX idx_sync_comp_flight_id    ON inventory_sync_compensation(flight_id);
