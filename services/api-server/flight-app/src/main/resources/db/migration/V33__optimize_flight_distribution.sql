-- V33: 优化航班分布 - 软删除每航线每日超过40班的多余航班
-- 目标：将热门航线从单日1000+班降至20-50班，提升数据合理性
-- 说明：只软删除 flights 并清理 flight_seat_summary，保留 seats/cabin_classes
--       避免 orders 表通过 seat_id 外键约束导致删除失败

-- 步骤1：创建辅助表存储需要删除的航班ID
DROP TABLE IF EXISTS tmp_flights_to_delete;
CREATE TABLE tmp_flights_to_delete (
    flight_id BIGINT PRIMARY KEY
);

-- 步骤2：找出每航线每日超过40班的航班ID（按id升序保留前40班）
INSERT INTO tmp_flights_to_delete (flight_id)
SELECT id FROM (
    SELECT
        f.id,
        ROW_NUMBER() OVER (
            PARTITION BY f.departure_airport_id, f.arrival_airport_id, f.dep_date
            ORDER BY f.id ASC
        ) AS rn
    FROM flights f
    WHERE f.is_archived = 0
) ranked
WHERE rn > 40;

-- 步骤3：删除预聚合表数据（flight_seat_summary 无外键约束指向它）
DELETE FROM flight_seat_summary WHERE flight_id IN (SELECT flight_id FROM tmp_flights_to_delete);

-- 步骤4：软删除多余航班（保留 seats/cabin_classes 避免 orders 外键约束冲突）
-- 注：flights 表无 updated_at 列，只更新 is_archived
UPDATE flights SET is_archived = 1
WHERE id IN (SELECT flight_id FROM tmp_flights_to_delete);

-- 步骤5：清理辅助表
DROP TABLE IF EXISTS tmp_flights_to_delete;
