-- 候补功能修复 Task 1：为 waiting_queue 增加用户自定义通知确认窗口字段。
-- 该字段持久化用户在 V8.0 中通过 ConcurrentHashMap 临时保存的超时配置，
-- 使得 WaitingService.notifyNext 在通知下一位候补用户时能读取到真实配置。
ALTER TABLE waiting_queue ADD COLUMN notify_timeout_minutes INT NOT NULL DEFAULT 30 COMMENT '用户自定义通知确认窗口（分钟）';

-- 索引提示：
-- 1. selectExpiredNotified() 查询条件为 status='NOTIFIED' AND expire_at < NOW()
--    已由 V23__index_optimization_v2.sql 中创建的 idx_status_expire (status, expire_at) 覆盖，无需新增。
-- 2. updateNotifyTimeoutMinutes() 查询条件为 id + user_id + status，
--    主键 id 已能定位记录，user_id/status 仅做权限与状态校验，无需额外索引。
