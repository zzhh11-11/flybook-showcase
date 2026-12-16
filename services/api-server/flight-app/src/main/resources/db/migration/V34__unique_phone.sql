-- V34: 为 users.phone 创建唯一索引，支持手机号验证码登录与唯一性校验
-- MySQL InnoDB 默认允许多个 NULL 值，不会影响尚未绑定手机号的用户。
-- phone 列已在 V1__init_schema.sql 中定义（VARCHAR(20)，可空），此处仅添加索引。

CREATE UNIQUE INDEX uk_users_phone ON users(phone);
