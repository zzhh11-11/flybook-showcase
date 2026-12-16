-- ============================================================
-- V71: 拆分 orders.price 的双重语义
-- ============================================================
-- 背景：orders.price 历史上同时承载两种含义
--   1) 本单实付金额：普通订单 = 票面价 - 优惠；改签订单 = 价差 + 改签费（可能为 0）
--   2) 票面价值：改签链上「当前这张票值多少钱」（改签订单存的是原票价，不是差价）
--
-- 由于两种含义混用，连续改签时把「上次补的差价」当成「票面价值」，导致
-- D-15（退款基数为 0）、D-16（退款超过渠道实收）、D-17（连续改签重复收费）
-- 三个资金缺陷。本迁移把两种语义拆成独立列，从数据模型上消除歧义。
--
-- 兼容策略：
--   * 保留 price 列（DEPRECATED），新代码不再读写，仅用于灰度回滚与旧版本兼容。
--   * paid_amount / ticket_value 均为 NOT NULL DEFAULT 0.00，避免存量代码写入失败。
--   * 回填：paid_amount = price；ticket_value = COALESCE(original_price, price)
--     —— 改签订单的 original_price 才是真实票面价；普通订单两者通常相等。
-- ============================================================

ALTER TABLE orders
    ADD COLUMN paid_amount DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '本单实付金额（普通订单=票面价-优惠；改签订单=价差+改签费）',
    ADD COLUMN ticket_value DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '票面价值（改签链上当前这张票的座位票价）';

-- 回填存量数据
UPDATE orders SET paid_amount = COALESCE(price, 0.00);
UPDATE orders SET ticket_value = COALESCE(original_price, price, 0.00);

-- 给新的收入统计口径补覆盖索引（原 idx_orders_status_price 随 price 列一并废弃）
CREATE INDEX idx_orders_status_paid_amount ON orders (status, paid_amount);

-- price 列标记废弃：等价于 paid_amount，新代码禁止再写
ALTER TABLE orders
    MODIFY COLUMN price DECIMAL(10,2) NOT NULL DEFAULT 0.00
    COMMENT 'DEPRECATED: 等价于 paid_amount，仅为兼容旧代码保留，新代码禁止读写';
