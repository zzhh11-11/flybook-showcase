/*
 * V66__shrink_airport_set.sql
 *
 * 动机：airports 表现有 188 个机场（V2/V10/V11 历史迁移种入），数据规模远超演示与开发所需。
 * 本迁移将机场集合收缩为 35 个精选核心机场，并清空全部航班派生业务数据，以减少运行空间、
 * 提升环境加载与维护效率。
 *
 * 35 机场设计原则摘要：
 *   - 覆盖华北、东北、华东、华中、华南、西南、西北、青藏 8 大区域，地理多样性充分；
 *   - 保留 10 个近满连通的大型枢纽（PEK/PVG/CAN/CTU/XIY 等），保证中转场景可用；
 *   - JHG/SWA/DNH 等支线机场刻意保留低连通度，天然产生"无直达需中转"城市对（52 对）；
 *   - 保留同城双机场：北京（PEK/PKX）、上海（PVG/SHA）、成都（TFU/CTU）；
 *   - TNA（济南）因 preloader 配置依赖而保留；
 *   - NGQ（阿里昆莎）因 HMM 模型 0 条路线而被剔除（保留即"永远无航班的死机场"）。
 *
 * 业务数据重置声明：清空全部订单、乘客、支付、航班库存等派生业务数据的操作
 * 已获得用户明确批准（仅保留机场/航司/机型基础数据与账号体系，开发环境重置）。
 *
 * 历史迁移保持不动的原因：V1-V65（含 V10/V11 机场种子数据）遵守 Flyway checksum 纪律，
 * 一经发布不得改写，否则已执行环境校验失败。因此本迁移以"后置收缩"方式执行，
 * 全新环境仍会先执行 V10/V11 的插入、再由本迁移删除多余机场，最终状态一致。
 *
 * v2 修订（2026-09-16，DELETE -> TRUNCATE）：
 *   v1 使用逐表 DELETE 全表清零。实测 flights 表经 coverage-fill/preloader 长期累积
 *   至 ~44.6 万行、seats 表 ~9,100 万行（22.6GB），在 2GB 内存限制的 MySQL 容器中
 *   单语句 DELETE 速率仅 ~4.4K 行/s，预计总耗时 ~7 小时，无法接受。v1 执行被中止，
 *   且未写入 flyway_schema_history（无 checksum 记录），故修订本文件是安全的。
 *   v2 改用 TRUNCATE TABLE：瞬时清空，且 InnoDB 立即回收表空间（drop+recreate 数据
 *   文件，等效且优于 v1 预留的 ALTER TABLE ... ENGINE=InnoDB 空间回收段，故不再需要）。
 *   FOREIGN_KEY_CHECKS=0 允许对存在外键引用定义的表执行 TRUNCATE；所有派生业务表
 *   清空后统一恢复检查。保留表（users/airlines/aircrafts/coupons/user_coupons/
 *   exchange_item/exchange_order/audit_logs/email_failures）不受本迁移影响。
 */

-- ============================================================
-- 1. 业务数据清零（TRUNCATE 瞬时清空并回收表空间；
--    子表先于父表排列；外键检查期间临时关闭）
-- ============================================================
SET FOREIGN_KEY_CHECKS = 0;

-- 乘客信息（依附订单，最底层子表）
TRUNCATE TABLE passengers;

-- 改签/退工单
TRUNCATE TABLE change_refunds;

-- 支付死信
TRUNCATE TABLE payment_dead_letter;

-- 支付记录
TRUNCATE TABLE payment_records;

-- 库存同步补偿任务
TRUNCATE TABLE inventory_sync_compensation;

-- 候补队列
TRUNCATE TABLE waiting_queue;

-- 站内通知
TRUNCATE TABLE notifications;

-- 事务发件箱事件
TRUNCATE TABLE outbox_events;

-- 里程流水
TRUNCATE TABLE mileage_record;

-- 里程补偿记录
TRUNCATE TABLE miles_compensation_record;

-- 订单主表
TRUNCATE TABLE orders;

-- 座位明细
TRUNCATE TABLE seats;

-- 舱位定义
TRUNCATE TABLE cabin_classes;

-- 舱位余量汇总
TRUNCATE TABLE flight_seat_summary;

-- 航班库存航段
TRUNCATE TABLE flight_inventory_segments;

-- 航班主表
TRUNCATE TABLE flights;

-- 搜索历史
TRUNCATE TABLE search_history;

SET FOREIGN_KEY_CHECKS = 1;

-- ============================================================
-- 2. 机场收缩：保留 35 个核心机场，删除其余（188 -> 35）
--    （188 行的小表用 DELETE 白名单即可，保留 35 行原数据）
-- ============================================================
DELETE FROM airports WHERE code NOT IN (
    -- 华北
    'PEK', 'PKX', 'TSN', 'HET',
    -- 东北
    'HRB', 'SHE', 'DLC',
    -- 华东
    'PVG', 'SHA', 'HGH', 'NKG', 'NGB', 'TAO', 'XMN', 'TNA',
    -- 华中
    'WUH', 'CGO', 'CSX',
    -- 华南
    'CAN', 'SZX', 'HAK', 'SYX', 'SWA',
    -- 西南
    'TFU', 'CTU', 'CKG', 'KMG', 'KWE', 'LJG', 'JHG',
    -- 西北
    'XIY', 'LHW', 'URC', 'DNH', 'LXA'
);
