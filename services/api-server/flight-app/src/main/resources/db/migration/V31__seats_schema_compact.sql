-- ============================================================
-- V31: seats 表结构精简 - 枚举替代字符串 + 位图合并布尔字段
-- ============================================================
-- 优化点:
--   1. row_no INT(4B)        -> TINYINT UNSIGNED(1B)
--   2. col_no INT(4B)        -> TINYINT UNSIGNED(1B)
--   3. is_window BOOLEAN(1B) + is_aisle BOOLEAN(1B) + is_emergency_exit BOOLEAN(1B)
--      -> attrs TINYINT UNSIGNED(1B) 位图: bit0=window, bit1=aisle, bit2=emergency
--   4. status VARCHAR(20)(~10B) -> TINYINT UNSIGNED(1B) 枚举: 1=AVAILABLE, 2=LOCKED, 3=SOLD
-- 保留: seat_no VARCHAR(10) (UNIQUE约束 + API响应需要)
-- ============================================================
-- 幂等 + MySQL 8 兼容重写 (V31 原始版本因 `DROP INDEX IF EXISTS ... ON`
-- 语法在 MySQL 下报 1064 失败, 且非幂等无法在半迁移状态下重跑)。
-- 本版本对每个 DDL 用 information_schema 前置判断 + PREPARE/EXECUTE 动态执行,
-- 可安全运行于三种状态: 全新(pre-V31) / 半迁移 / 已完成。
-- ============================================================

-- ------------------------------------------------------------
-- 步骤1: 添加 status_new (仅当 status 仍为 VARCHAR 且 status_new 不存在)
-- ------------------------------------------------------------
SET @status_is_varchar := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats'
      AND column_name = 'status' AND data_type = 'varchar');
SET @has_status_new := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'status_new');
SET @ddl := IF(@status_is_varchar = 1 AND @has_status_new = 0,
    'ALTER TABLE seats ADD COLUMN status_new TINYINT UNSIGNED NOT NULL DEFAULT 1 AFTER status',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤2: 添加 attrs 位图列 (仅当不存在; 不依赖旧布尔列的位置)
-- ------------------------------------------------------------
SET @has_attrs := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'attrs');
SET @ddl := IF(@has_attrs = 0,
    'ALTER TABLE seats ADD COLUMN attrs TINYINT UNSIGNED NOT NULL DEFAULT 0',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤3: 数据迁移 - status 字符串 -> status_new 枚举 (仅当 status 仍为 VARCHAR)
-- ------------------------------------------------------------
SET @status_is_varchar := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats'
      AND column_name = 'status' AND data_type = 'varchar');
SET @ddl := IF(@status_is_varchar = 1,
    'UPDATE seats SET status_new = CASE
        WHEN status = ''AVAILABLE'' THEN 1
        WHEN status = ''LOCKED'' THEN 2
        WHEN status = ''SOLD'' THEN 3
        WHEN status = ''BOOKED'' THEN 3
        WHEN status = ''BLOCKED'' THEN 2
        ELSE 1 END',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤4: 数据迁移 - 3 个布尔列 -> attrs 位图 (仅当旧布尔列仍存在)
-- ------------------------------------------------------------
SET @has_is_window := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'is_window');
SET @ddl := IF(@has_is_window = 1,
    'UPDATE seats SET attrs =
        (CASE WHEN is_window = TRUE THEN 1 ELSE 0 END)
      + (CASE WHEN is_aisle = TRUE THEN 2 ELSE 0 END)
      + (CASE WHEN is_emergency_exit = TRUE THEN 4 ELSE 0 END)',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤5: row_no / col_no -> TINYINT UNSIGNED (仅当当前类型不是 tinyint)
-- ------------------------------------------------------------
SET @rn_not_tiny := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats'
      AND column_name = 'row_no' AND data_type <> 'tinyint');
SET @ddl := IF(@rn_not_tiny = 1,
    'ALTER TABLE seats MODIFY COLUMN row_no TINYINT UNSIGNED NOT NULL', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @cn_not_tiny := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats'
      AND column_name = 'col_no' AND data_type <> 'tinyint');
SET @ddl := IF(@cn_not_tiny = 1,
    'ALTER TABLE seats MODIFY COLUMN col_no TINYINT UNSIGNED NOT NULL', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤5.5: 删除引用旧 status(VARCHAR) 列的索引 (MySQL 无 DROP INDEX IF EXISTS,
--          用 information_schema 判断后动态删除)
-- ------------------------------------------------------------
SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_status');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_status ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_flight_status');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_flight_status ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_status_v5');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_status_v5 ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_flight_cabin');
SET @ddl := IF(@has_idx > 0, 'DROP INDEX idx_seats_flight_cabin ON seats', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤6: 删除旧列 is_window / is_aisle / is_emergency_exit / status(VARCHAR)
-- ------------------------------------------------------------
SET @c := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'is_window');
SET @ddl := IF(@c > 0, 'ALTER TABLE seats DROP COLUMN is_window', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'is_aisle');
SET @ddl := IF(@c > 0, 'ALTER TABLE seats DROP COLUMN is_aisle', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'is_emergency_exit');
SET @ddl := IF(@c > 0, 'ALTER TABLE seats DROP COLUMN is_emergency_exit', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 仅当 status 仍是 VARCHAR 才删除 (避免误删已重命名后的 TINYINT status)
SET @status_is_varchar := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats'
      AND column_name = 'status' AND data_type = 'varchar');
SET @ddl := IF(@status_is_varchar = 1, 'ALTER TABLE seats DROP COLUMN status', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤7: 重命名 status_new -> status (仅当 status_new 存在且 status 不存在)
-- ------------------------------------------------------------
SET @has_status_new := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'status_new');
SET @has_status := (SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND column_name = 'status');
SET @ddl := IF(@has_status_new = 1 AND @has_status = 0,
    'ALTER TABLE seats CHANGE COLUMN status_new status TINYINT UNSIGNED NOT NULL DEFAULT 1',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 步骤8: 重建必要索引 (仅当不存在)
-- ------------------------------------------------------------
SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_status');
SET @ddl := IF(@has_idx = 0, 'CREATE INDEX idx_seats_status ON seats (status)', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_flight_status');
SET @ddl := IF(@has_idx = 0, 'CREATE INDEX idx_seats_flight_status ON seats (flight_id, status)', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'seats' AND index_name = 'idx_seats_flight_cabin');
SET @ddl := IF(@has_idx = 0, 'CREATE INDEX idx_seats_flight_cabin ON seats (flight_id, cabin_class_id, status)', 'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
