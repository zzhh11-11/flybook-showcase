-- 候补座位预留锁定 Task 1：为 waiting_queue 增加预留座位 ID 字段。
-- 当 notifyNext 通知下一位候补用户前，会先锁定一个 AVAILABLE 座位作为预留，
-- 防止该座位在候补用户下单之前被其他用户抢走。该字段记录预留的 seat_id。
-- 兼容旧数据：字段允许 NULL，迁移前的 NOTIFIED 记录无预留座位。
ALTER TABLE waiting_queue ADD COLUMN reserved_seat_id BIGINT NULL COMMENT '候补用户预留座位ID（NOTIFIED时锁定）';

-- 索引提示：
-- 1. OrderService.createOrder 预留冲突检查查询条件为
--    reserved_seat_id=? AND status='NOTIFIED'，预计候补 NOTIFIED 记录数较少（<100），
--    且 status='NOTIFIED' 已由 idx_status_expire 覆盖，无需额外索引。
-- 2. WaitlistCleanupTask 通过 selectExpiredNotified 查询已包含本字段，
--    无需新增查询路径。
