-- ============================================================================
-- V45: 退款里程扣减补偿表
--
-- 退款成功后调用 memberService.deductMiles 扣减里程，若扣减失败（如数据库
-- 瞬时故障），写入此表由 MilesCompensationRunner 定时重试（每 5 分钟，
-- 最多 3 次），确保用户里程最终正确扣减，不影响主退款事务。
--
-- 字段说明：
--   order_id      — 退款订单 ID
--   user_id       — 用户 ID
--   miles         — 需扣减的里程金额（订单原始支付金额）
--   status        — PENDING / SUCCESS / FAILED
--   retry_count   — 已重试次数
--   error_msg     — 最近一次失败原因
-- ============================================================================

CREATE TABLE miles_compensation_record (
    id           BIGINT       AUTO_INCREMENT PRIMARY KEY,
    order_id     BIGINT       NOT NULL                  COMMENT '退款订单 ID',
    user_id      BIGINT       NOT NULL                  COMMENT '用户 ID',
    miles        DECIMAL(10,2) NOT NULL                 COMMENT '需扣减的里程金额',
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / SUCCESS / FAILED',
    retry_count  INT          NOT NULL DEFAULT 0        COMMENT '已重试次数',
    error_msg    TEXT         NULL                      COMMENT '最近一次失败原因',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP                              COMMENT '创建时间',
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP    COMMENT '更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款里程扣减补偿表';

-- 扫描 PENDING 且未超重试次数的记录
CREATE INDEX idx_miles_comp_status_retry ON miles_compensation_record(status, retry_count);
-- 按用户查询历史补偿记录
CREATE INDEX idx_miles_comp_user_id      ON miles_compensation_record(user_id);
