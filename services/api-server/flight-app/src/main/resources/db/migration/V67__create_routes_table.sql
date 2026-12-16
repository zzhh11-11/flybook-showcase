/*
 * V67__create_routes_table.sql
 *
 * 动机：航线集合此前散落于多处（application.yml popular-routes 配置、
 * route_master_expanded.csv 运行时加载、HMM pkl keys、flights 表隐式聚合），
 * 无统一管理入口——想禁用一条航线或调整班次密度只能改配置/CSV 并重启。
 *
 * 本迁移建立 routes 表作为"哪些航线应该有航班"的唯一权威源：
 *   - preloader / coverage-fill / 启动预载 / 搜索按需生成 / ml_seed_db 统一读本表；
 *   - enabled=0 仅停止生成新航班，不影响已有航班与搜索结果；
 *   - priority 取 route_master_expanded.csv 中 DEP-ARR 出现行数（频次），
 *     daily_min_flights=0 表示使用全局默认 min-flights-per-route-day。
 *
 * 种子数据由 scripts/seed_routes_table.py 灌入（HMM 直达对 enabled=1 source=SEED，
 * 其余有序对 enabled=0 source=NO_DIRECT）。本迁移只建表不插数据——
 * 与 V66 后置收缩同一思路：DDL 与数据解耦，种子脚本可幂等重跑。
 * 不使用 airports 外键：preloader/CSV/HMM 均以 "DEP-ARR" 三字码为语言，
 * 机场数量级（35）下 join 开销可忽略。
 */

CREATE TABLE IF NOT EXISTS routes (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    from_code          VARCHAR(8)   NOT NULL COMMENT '出发机场 IATA 三字码',
    to_code            VARCHAR(8)   NOT NULL COMMENT '到达机场 IATA 三字码',
    enabled            TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '1=参与新航班生成；0=停止生成（不影响已有航班与搜索）',
    daily_min_flights  INT          NOT NULL DEFAULT 0 COMMENT '每航线每日最少航班数；0=使用全局默认 min-flights-per-route-day',
    priority           INT          NOT NULL DEFAULT 0 COMMENT '优先级（种子=CSV 频次），越大越优先补齐',
    source             VARCHAR(16)  NOT NULL DEFAULT 'MANUAL' COMMENT 'SEED=HMM直达 / NO_DIRECT=无直达 / MANUAL=手工',
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_routes_from_to (from_code, to_code),
    KEY idx_routes_enabled_priority (enabled, priority)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = '航线管理表（航班生成唯一权威源）';
