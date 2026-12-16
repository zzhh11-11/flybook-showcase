-- Transactional Outbox Table
-- Ensures atomic event publishing with database commits
--
-- This table is written to in the same transaction as business data.
-- A background scheduler (OutboxPublisher) polls this table and publishes
-- events to RabbitMQ. Once successfully published and confirmed by consumers,
-- events are marked as COMPLETED.
--
-- Status lifecycle: PENDING -> PUBLISHED -> COMPLETED
--                  PENDING -> PUBLISHED -> (on failure) -> PENDING (retry)
--                  PENDING -> PUBLISHED -> (max retries) -> FAILED

CREATE TABLE IF NOT EXISTS outbox_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL COMMENT 'Event type / routing key (e.g., order.created)',
    aggregate_id BIGINT COMMENT 'ID of the aggregate root (e.g., orderId) for correlation',
    payload TEXT NOT NULL COMMENT 'JSON payload of the event',
    message_id VARCHAR(64) NOT NULL COMMENT 'Unique message ID for idempotency',
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / PUBLISHED / COMPLETED / FAILED',
    retry_count INT DEFAULT 0 COMMENT 'Number of retry attempts',
    last_error TEXT COMMENT 'Last error message if failed',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'When event was created (within transaction)',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Last update timestamp',

    INDEX idx_outbox_status_created (status, created_at),
    INDEX idx_outbox_message_id (message_id),
    INDEX idx_outbox_aggregate (event_type, aggregate_id),
    INDEX idx_outbox_status_retry (status, retry_count)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
COMMENT='Transactional Outbox: ensures event publishing and DB commits are atomic';
