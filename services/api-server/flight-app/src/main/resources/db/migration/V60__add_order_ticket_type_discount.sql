-- V60__add_order_ticket_type_discount.sql
-- 添加订单票类型折扣字段，记录儿童(50%)/婴儿(10%)票类型折扣金额
-- 折扣顺序：票类型折扣 → 会员折扣 → 优惠券抵扣

ALTER TABLE orders ADD COLUMN ticket_type_discount DECIMAL(10,2) NOT NULL DEFAULT 0.00
  COMMENT '票类型折扣金额（CHILD 50%, INFANT 10%, ADULT 0）';

-- 为已存在的 CHILD/INFANT 订单回填折扣金额（基于 original_price 计算）
UPDATE orders
SET ticket_type_discount = original_price * 0.5
WHERE ticket_type = 'CHILD' AND ticket_type_discount = 0.00 AND original_price IS NOT NULL;

UPDATE orders
SET ticket_type_discount = original_price * 0.1
WHERE ticket_type = 'INFANT' AND ticket_type_discount = 0.00 AND original_price IS NOT NULL;
