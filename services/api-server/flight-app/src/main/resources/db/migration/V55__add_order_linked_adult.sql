-- V55: 订单表记录儿童/婴儿票关联的成人乘客
-- 在 orders 表增加 linked_adult_id 列，指向关联的 ADULT 乘客（常用乘客ID或同组乘客ID）。
ALTER TABLE orders
    ADD COLUMN linked_adult_id BIGINT DEFAULT NULL COMMENT '关联成人乘客ID（儿童/婴儿票）';

CREATE INDEX idx_orders_linked_adult ON orders (linked_adult_id);
