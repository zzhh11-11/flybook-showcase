-- V69: 删除 seats 表上可证明无用的两个索引
--
-- 依据（实测，非推测）：
--
--   1. idx_seats_status —— status 列全表只有 1 个不同取值
--        SELECT COUNT(DISTINCT status) FROM seats  =>  1
--      索引基数亦为 1。选择性问题使优化器不可能选用它，
--      它是纯粹的写入放大 + 磁盘 + buffer pool 开销。实测占用 1,189.4 MB。
--
--   2. idx_seats_flight_id —— 被下列三个索引的左前缀完全覆盖：
--        uk_flight_seat(flight_id, seat_no)
--        idx_seats_flight_cabin(flight_id, cabin_class_id, status)
--        idx_seats_flight_status(flight_id, status)
--      任何能用 idx_seats_flight_id(flight_id) 的查询都能改用 uk_flight_seat。
--      实测占用 1,764.3 MB。
--
-- 合计回收 2,953.7 MB（seats 表 19,546 MB 的 15.1%），
-- 并使 seats 每次 DML 需维护的 B 树从 8 个降到 6 个（-25%）。
--
-- 已确认代码库中不存在 FORCE INDEX / USE INDEX 对这些索引名的硬引用。
--
-- MySQL 不支持 DROP INDEX IF EXISTS，沿用 V31 的 information_schema 判断写法保证幂等。

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_status');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_status ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_flight_id');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_flight_id ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
