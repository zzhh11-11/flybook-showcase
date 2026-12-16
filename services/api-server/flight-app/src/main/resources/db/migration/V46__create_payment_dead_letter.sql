-- ============================================================================
-- V46: 支付回调死信记录表
--
-- 支付回调处理失败（金额不匹配、记录不存在、签名校验失败、卡在
-- PROCESSING 状态等）时，将原始回调参数与失败原因写入此表，由
-- PaymentDeadLetterRunner 定时重放，确保回调最终被正确处理，避免
-- 漏单或资金损失。
--
-- 字段说明：
--   out_trade_no     — 业务侧订单号（out_trade_no）
--   channel          — 支付渠道（ALIPAY / WECHAT 等）
--   raw_params       — 原始回调参数 JSON 字符串
--   failure_reason   — 失败原因枚举（AMOUNT_MISMATCH / RECORD_NOT_FOUND
--                      / SIGN_VERIFY_FAILED / STUCK_PROCESSING）
--   callback_amount  — 回调中的金额（DECIMAL，便于核对）
--   record_amount    — 业务记录中的金额（DECIMAL，便于核对）
--   replay_count     — 已重放次数
--   replay_status    — 重放状态（PENDING / SUCCESS / FAILED）
--   replay_error     — 最近一次重放失败原因
--   replayed_at      — 最近一次重放时间
-- ============================================================================

CREATE TABLE payment_dead_letter (
    id              BIGINT        AUTO_INCREMENT PRIMARY KEY,
    out_trade_no    VARCHAR(64)   NOT NULL                                COMMENT '业务侧订单号 out_trade_no',
    channel         VARCHAR(20)   NOT NULL                                COMMENT '支付渠道 ALIPAY / WECHAT 等',
    raw_params      TEXT          NOT NULL                                COMMENT '原始回调参数 JSON 字符串',
    failure_reason  VARCHAR(20)   NOT NULL                                COMMENT '失败原因 AMOUNT_MISMATCH / RECORD_NOT_FOUND / SIGN_VERIFY_FAILED / STUCK_PROCESSING',
    callback_amount DECIMAL(10,2) NULL                                    COMMENT '回调中的金额',
    record_amount   DECIMAL(10,2) NULL                                    COMMENT '业务记录中的金额',
    replay_count    INT           NOT NULL DEFAULT 0                      COMMENT '已重放次数',
    replay_status   VARCHAR(20)   NULL                                    COMMENT '重放状态 PENDING / SUCCESS / FAILED',
    replay_error    TEXT          NULL                                    COMMENT '最近一次重放失败原因',
    replayed_at     DATETIME      NULL                                    COMMENT '最近一次重放时间',
    created_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP                              COMMENT '创建时间',
    updated_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP    COMMENT '更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付回调死信记录表';

-- 按订单号查询死信记录
CREATE INDEX idx_pdl_out_trade_no   ON payment_dead_letter(out_trade_no);
-- 按失败原因筛选（用于分类统计与排查）
CREATE INDEX idx_pdl_failure_reason ON payment_dead_letter(failure_reason);
-- 按重放状态筛选（用于扫描待重放记录）
CREATE INDEX idx_pdl_replay_status  ON payment_dead_letter(replay_status);
