CREATE TABLE IF NOT EXISTS exchange_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL COMMENT '商品名',
    miles_required INT NOT NULL COMMENT '所需里程',
    stock INT NOT NULL DEFAULT 0 COMMENT '库存',
    category VARCHAR(30) COMMENT '分类: UPGRADE/LOUNGE/BAGGAGE/PRIORITY',
    description VARCHAR(255) COMMENT '描述',
    icon VARCHAR(50) COMMENT '图标',
    active TINYINT NOT NULL DEFAULT 1 COMMENT '是否上架: 0下架 1上架',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='兑换商品表';

CREATE TABLE IF NOT EXISTS exchange_order (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_no VARCHAR(64) NOT NULL COMMENT '兑换订单号',
    user_id BIGINT NOT NULL COMMENT '用户ID',
    item_id BIGINT NOT NULL COMMENT '商品ID',
    quantity INT NOT NULL COMMENT '数量',
    miles_cost INT NOT NULL COMMENT '消耗里程',
    status VARCHAR(20) NOT NULL DEFAULT 'SUCCESS' COMMENT '状态: SUCCESS/FAILED',
    address VARCHAR(500) COMMENT '收货地址',
    idempotent_key VARCHAR(128) NOT NULL COMMENT '幂等键',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_no (order_no),
    KEY idx_user (user_id),
    KEY idx_idempotent (user_id, idempotent_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='兑换订单表';

-- 初始数据:原 4 个硬编码商品
INSERT INTO exchange_item (name, miles_required, stock, category, description, icon, active) VALUES
('经济舱升舱券', 2000, 50, 'UPGRADE', '经济舱升商务舱一次', 'RocketOutlined', 1),
('机场贵宾休息室券', 1500, 100, 'LOUNGE', '贵宾休息室准入一次', 'CoffeeOutlined', 1),
('额外行李额度10kg', 800, 200, 'BAGGAGE', '额外免费行李10kg一次', 'ShoppingOutlined', 1),
('优先登机服务', 500, 300, 'PRIORITY', '优先登机一次', 'FireOutlined', 1);
