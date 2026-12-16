ALTER TABLE orders ADD COLUMN segment_id BIGINT NULL COMMENT '下单时扣减的航班库存段ID，取消/退款时用于回补库存';

CREATE INDEX idx_orders_segment_id ON orders(segment_id);
