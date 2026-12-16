package com.flight.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Transactional Outbox entity for ensuring event publishing and database commits are atomic.
 *
 * <p>This table is written to in the same transaction as the business data.
 * A background scheduler polls this table and publishes events to RabbitMQ.
 * Once successfully published, the event is marked as COMPLETED.
 *
 * <h3>Usage</h3>
 * <pre>
 * // In service method (within transaction):
 * outboxEventMapper.insert(new OutboxEvent("order.created", orderId, payload));
 *
 * // Background scheduler (OutboxPublisher):
 * // 1. SELECT * FROM outbox_events WHERE status = 'PENDING' ORDER BY created_at
 * // 2. Publish to RabbitMQ
 * // 3. UPDATE outbox_events SET status = 'COMPLETED' WHERE id = ?
 * </pre>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("outbox_events")
public class OutboxEvent {

    /** Primary key */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * Event type / routing key.
     * Examples: "order.created", "order.paid", "order.refunded"
     */
    private String eventType;

    /**
     * ID of the aggregate root (e.g., orderId, flightId).
     * Used for correlation and debugging.
     */
    private Long aggregateId;

    /**
     * JSON payload of the event.
     */
    private String payload;

    /**
     * Unique message ID for idempotency.
     * Set to UUID.randomUUID().toString().replace("-", "") when creating.
     */
    private String messageId;

    /**
     * Processing status.
     * - PENDING: not yet published to RabbitMQ
     * - PUBLISHED: successfully published, waiting for consumer ACK
     * - COMPLETED: consumer confirmed, event fully processed
     * - FAILED: publication failed after max retries
     */
    private String status;

    /**
     * Number of retry attempts.
     */
    private Integer retryCount;

    /**
     * Last error message if status is FAILED.
     */
    private String lastError;

    /**
     * When the event was created (within the business transaction).
     */
    private LocalDateTime createdAt;

    /**
     * When the event was last updated (published / failed).
     */
    private LocalDateTime updatedAt;
}
