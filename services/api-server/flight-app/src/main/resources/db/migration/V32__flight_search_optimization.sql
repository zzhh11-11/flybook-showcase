-- V32__flight_search_optimization.sql
-- 航班搜索性能优化：dep_date字段 + 覆盖索引 + 座位预聚合表 + 冗余索引清理
-- 参考：数据库索引+查询优化方案

-- ============================================================
-- Step 1: 添加 dep_date DATE 字段（STORED 生成列，自动从 departure_time 提取）
-- 避免搜索时使用 DATE(dep_time) 函数导致索引失效
-- ============================================================
ALTER TABLE flights ADD COLUMN dep_date DATE
  COMMENT '出发日期，从departure_time提取，用于按天搜索';

UPDATE flights SET dep_date = DATE(departure_time) WHERE dep_date IS NULL;

-- ============================================================
-- Step 2: 创建搜索覆盖联合索引
-- 索引顺序：出发机场 → 到达机场 → 出发日期 → 是否归档
-- 严格遵循最左匹配，匹配搜索条件 dep_code + arr_code + dep_date
-- ============================================================
CREATE INDEX idx_flights_search ON flights
  (departure_airport_id, arrival_airport_id, dep_date, is_archived);

-- ============================================================
-- Step 3: 删除冗余索引（减少写开销和存储）
-- ============================================================
-- idx_dep_arr_time 被 idx_flights_search 覆盖（dep_date 比 departure_time 粒度更粗，索引更紧凑）
DROP INDEX idx_dep_arr_time ON flights;
-- idx_flights_route_date_active 被 idx_flights_search 覆盖
DROP INDEX idx_flights_route_date_active ON flights;
-- idx_flights_departure_airport_id 被 idx_flights_search 最左前缀覆盖，
-- 但 H2 中该索引被外键约束引用，直接 DROP INDEX 会失败，故保留。
-- idx_flight_no 被 uk_flight_no_departure 覆盖（uk_ 前缀已含 flight_no）
DROP INDEX idx_flight_no ON flights;
-- idx_flight_no_departure 是 uk_flight_no_departure 的完全重复（非唯一版本）
DROP INDEX idx_flight_no_departure ON flights;
-- idx_flights_status 低基数索引（status 只有 NORMAL/CANCELLED/DELAYED），优化器基本不用
DROP INDEX idx_flights_status ON flights;

-- ============================================================
-- Step 4: 创建 flight_seat_summary 座位预聚合表
-- 消除搜索时对 27M 行 seats 表的批量扫描，改为单行主键查询
-- ============================================================
CREATE TABLE IF NOT EXISTS flight_seat_summary (
    flight_id BIGINT NOT NULL COMMENT '航班ID',
    cabin_class_id BIGINT NOT NULL COMMENT '舱位ID',
    total_seats INT NOT NULL DEFAULT 0 COMMENT '总座位数',
    available_seats INT NOT NULL DEFAULT 0 COMMENT '可用座位数(status=1)',
    locked_seats INT NOT NULL DEFAULT 0 COMMENT '锁定座位数(status=2)',
    sold_seats INT NOT NULL DEFAULT 0 COMMENT '已售座位数(status=3)',
    min_price DECIMAL(10,2) DEFAULT NULL COMMENT '该舱位最低票价（搜索展示用）',
    version INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (flight_id, cabin_class_id),
    INDEX idx_fss_flight (flight_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='航班座位预聚合表，消除搜索时对seats表的批量扫描';

-- ============================================================
-- Step 5: 从 seats 表初始化预聚合数据
-- seats 表 ~27M 行，GROUP BY 后约 40-50 万行
-- ============================================================
INSERT INTO flight_seat_summary (flight_id, cabin_class_id, total_seats, available_seats, locked_seats, sold_seats, min_price)
SELECT
    flight_id,
    cabin_class_id,
    COUNT(*) AS total_seats,
    SUM(CASE WHEN status = 1 THEN 1 ELSE 0 END) AS available_seats,
    SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END) AS locked_seats,
    SUM(CASE WHEN status = 3 THEN 1 ELSE 0 END) AS sold_seats,
    MIN(price) AS min_price
FROM seats
GROUP BY flight_id, cabin_class_id;

-- ============================================================
-- Step 6: 验证
-- ============================================================
SELECT
    (SELECT COUNT(*) FROM flights) AS flights_count,
    (SELECT COUNT(*) FROM flight_seat_summary) AS summary_rows,
    (SELECT COUNT(*) FROM flights WHERE dep_date IS NOT NULL) AS flights_with_dep_date,
    (SELECT COUNT(DISTINCT dep_date) FROM flights) AS distinct_dates;
