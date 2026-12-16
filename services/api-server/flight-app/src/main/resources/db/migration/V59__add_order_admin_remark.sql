-- 订单管理员备注字段
ALTER TABLE orders ADD COLUMN admin_remark VARCHAR(500) NULL COMMENT '管理员备注';
