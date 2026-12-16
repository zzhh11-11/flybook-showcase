-- V61__fix_dep_date_generated_column.sql
-- 修复 dep_date 字段：从普通 DATE 列转换为 STORED GENERATED 列
-- 根因：V32 迁移注释意图创建 STORED 生成列，但实际 SQL 使用 ADD COLUMN dep_date DATE，
-- 仅创建了普通 DATE 列而非 GENERATED 列。导致应用层（FieldStrategy.NEVER）和数据库层
-- 都不写入 dep_date，所有通过 LocalFlightService 生成的航班 dep_date 为 NULL，
-- 在按 dep_date 过滤的搜索中被排除，表现为新航班无法被搜索到。

-- Step 1: 回填所有 NULL dep_date 数据（必须在转换为 GENERATED 列之前完成，
--         且回填值须与生成表达式 DATE(departure_time) 一致，否则转换校验失败）
UPDATE flights SET dep_date = DATE(departure_time)
  WHERE dep_date IS NULL AND departure_time IS NOT NULL;

-- Step 2: 删除依赖 dep_date 的索引（GENERATED 列转换需要先删除索引）
DROP INDEX idx_flights_search ON flights;

-- Step 3: 将 dep_date 转换为 STORED GENERATED 列
-- MySQL 8.0 支持 MODIFY COLUMN 将普通列转换为 GENERATED 列
ALTER TABLE flights MODIFY COLUMN dep_date DATE
  GENERATED ALWAYS AS (DATE(departure_time)) STORED NOT NULL;

-- Step 4: 重建搜索覆盖索引
CREATE INDEX idx_flights_search ON flights
  (departure_airport_id, arrival_airport_id, dep_date, is_archived);

-- Step 5: 验证
SELECT
    (SELECT COUNT(*) FROM flights) AS total_flights,
    (SELECT COUNT(*) FROM flights WHERE dep_date IS NULL) AS null_dep_date_count,
    (SELECT COUNT(*) FROM flights WHERE dep_date IS NOT NULL) AS valid_dep_date_count;
