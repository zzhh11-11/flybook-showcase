CREATE TABLE IF NOT EXISTS mileage_record (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '明细ID',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    type VARCHAR(20) NOT NULL COMMENT '变动类型: EARN/REDEEM/EXPIRE',
    miles INT NOT NULL COMMENT '变动里程数(正数,类型由 type 区分)',
    balance_after INT NOT NULL COMMENT '变动后余额',
    description VARCHAR(255) COMMENT '描述',
    order_no VARCHAR(64) COMMENT '关联订单号',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_user_created (user_id, created_at DESC),
    KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='里程明细记录表';
