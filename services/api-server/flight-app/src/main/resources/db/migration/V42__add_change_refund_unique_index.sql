-- V42: 为 change_refunds 增加 (order_id, type) 唯一索引，防止同一订单产生重复退款记录。
CREATE UNIQUE INDEX uk_change_refund_order_type ON change_refunds(order_id, type);
