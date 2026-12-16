-- V58: 优惠券系统 + 订单联系人字段 + 优惠券抵扣字段
-- enhance-booking-flow-v2 spec Task 1：新建 coupons / user_coupons 表，
-- 为 orders 增加联系人字段与优惠券抵扣字段，并预置测试优惠券。
-- 幂等：CREATE TABLE IF NOT EXISTS；INSERT 用 IGNORE/NOT EXISTS。
-- ALTER TABLE 遵循项目既有约定（参考 V57），由 Flyway 版本号保证仅执行一次。

-- 优惠券表
CREATE TABLE IF NOT EXISTS coupons (
  id BIGINT NOT NULL AUTO_INCREMENT,
  code VARCHAR(64) NOT NULL,
  name VARCHAR(128) NOT NULL,
  type VARCHAR(16) NOT NULL COMMENT 'FIXED|PERCENT',
  value DECIMAL(10,2) NOT NULL COMMENT '固定金额或百分比数值',
  min_amount DECIMAL(10,2) NOT NULL DEFAULT 0,
  valid_from DATETIME NOT NULL,
  valid_to DATETIME NOT NULL,
  applicable_routes VARCHAR(512) DEFAULT NULL COMMENT '适用航线如 PEK-SHA,PEK-CAN，NULL=全航线',
  total_count INT NOT NULL DEFAULT 0,
  issued_count INT NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE|EXPIRED|DISABLED',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_code (code),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 用户优惠券表
CREATE TABLE IF NOT EXISTS user_coupons (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  coupon_id BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED|USED|EXPIRED',
  used_order_id BIGINT DEFAULT NULL,
  used_at DATETIME DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_user_coupon (user_id, coupon_id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 订单表新增字段（遵循 V57 既有约定，由 Flyway 版本号保证仅执行一次）
ALTER TABLE orders ADD COLUMN contact_name VARCHAR(64) DEFAULT NULL AFTER passenger_phone;
ALTER TABLE orders ADD COLUMN contact_phone VARCHAR(20) DEFAULT NULL AFTER contact_name;
ALTER TABLE orders ADD COLUMN contact_email VARCHAR(128) DEFAULT NULL AFTER contact_phone;
ALTER TABLE orders ADD COLUMN coupon_id BIGINT DEFAULT NULL AFTER contact_email;
ALTER TABLE orders ADD COLUMN coupon_amount DECIMAL(10,2) NOT NULL DEFAULT 0.00 AFTER coupon_id;

-- 插入 5 张测试优惠券（INSERT IGNORE 保证幂等，依赖 uk_code）
INSERT IGNORE INTO coupons (code, name, type, value, min_amount, valid_from, valid_to, applicable_routes, total_count, issued_count, status) VALUES
('NEWUSER50', '新用户立减50元', 'FIXED', 50.00, 200.00, '2026-01-01 00:00:00', '2026-12-31 23:59:59', NULL, 1000, 0, 'ACTIVE'),
('SAVE10', '满500减10', 'FIXED', 10.00, 500.00, '2026-01-01 00:00:00', '2026-12-31 23:59:59', NULL, 500, 0, 'ACTIVE'),
('PEKSHA20', 'PEK-SHA航线专享20元', 'FIXED', 20.00, 100.00, '2026-01-01 00:00:00', '2026-12-31 23:59:59', 'PEK-SHA', 200, 0, 'ACTIVE'),
('PCT5', '满1000享95折', 'PERCENT', 5.00, 1000.00, '2026-01-01 00:00:00', '2026-12-31 23:59:59', NULL, 300, 0, 'ACTIVE'),
('WEEKEND15', '周末通用15元', 'FIXED', 15.00, 100.00, '2026-01-01 00:00:00', '2026-12-31 23:59:59', NULL, 800, 0, 'ACTIVE');

-- 为现有用户发放 NEWUSER50 与 WEEKEND15（NOT EXISTS 保证幂等）
INSERT INTO user_coupons (user_id, coupon_id, status)
SELECT u.id, c.id, 'UNUSED' FROM users u
CROSS JOIN coupons c
WHERE c.code IN ('NEWUSER50', 'WEEKEND15')
AND NOT EXISTS (
  SELECT 1 FROM user_coupons uc WHERE uc.user_id = u.id AND uc.coupon_id = c.id
);
