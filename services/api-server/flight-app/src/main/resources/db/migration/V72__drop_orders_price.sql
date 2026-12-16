-- ============================================================
-- V72: 删除 orders.price（V71 双写过渡期结束）
-- ============================================================
-- 背景：V71 把 orders.price 的双重语义拆成 paid_amount（本单实付）与
-- ticket_value（票面价值）两列，并保留 price 作为 DEPRECATED 双写列，
-- 以支持灰度期旧代码与回滚。
--
-- 现状（删除前已核对）：
--   * 全仓库 main 代码中 Order::getPrice / Order::setPrice 引用数 = 0；
--   * 数据库 paid_amount <> price 的行数 = 0，ticket_value <> COALESCE(original_price, price) 的行数 = 0，
--     即两列数据完全一致，删除 price 不丢失任何信息；
--   * 运行中的 backend 实例只有一个（无灰度双版本混跑）。
--
-- 因此本迁移把「双写兼容」收尾为「单一真相」：
--   1. 删除随 price 列一起失效的覆盖索引 idx_orders_status_price；
--   2. 删除 price 列本身。
--
-- 回滚：V71 的 paid_amount 已完整保存 price 的数值，若需回滚可用
--   ALTER TABLE orders ADD COLUMN price DECIMAL(10,2) NOT NULL DEFAULT 0.00;
--   UPDATE orders SET price = paid_amount;
-- ============================================================

-- 先删索引：MySQL 不允许删除仍被索引引用的列
DROP INDEX idx_orders_status_price ON orders;

-- 再删列
ALTER TABLE orders DROP COLUMN price;
