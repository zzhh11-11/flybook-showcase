-- ==========================================================================
-- V7: Add passengers table for frequently-used passenger management
-- ==========================================================================
-- Purpose:
--   Allows users to save frequently-used passenger information
--   in their profile, so they can quickly select passengers when booking.
--   Each user is limited to 10 saved passengers.
-- ==========================================================================

CREATE TABLE IF NOT EXISTS passengers (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(50) NOT NULL COMMENT '乘客姓名',
    id_card VARCHAR(18) NOT NULL COMMENT '身份证号',
    phone VARCHAR(20) COMMENT '手机号（选填）',
    ticket_type VARCHAR(10) DEFAULT 'ADULT' COMMENT '默认票类型：ADULT/CHILD/INFANT',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_passengers_user_id (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
