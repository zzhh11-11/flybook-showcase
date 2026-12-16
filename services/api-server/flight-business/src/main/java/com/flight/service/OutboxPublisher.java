package com.flight.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flight.config.RabbitConfig;
import com.flight.entity.OutboxEvent;
import com.flight.mapper.OutboxEventMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Transactional Outbox Publisher.
 *
 * <p>Polls the outbox_events table and publishes pending events to RabbitMQ.
 * Events are processed in order (FIFO) based on created_at timestamp.
 *
 * <h3>Processing Flow</h3>
 * <pre>
 * 1. SELECT * FROM outbox_events WHERE status IN ('PENDING', 'PUBLISHED')
 *    AND retry_count < 5 ORDER BY created_at LIMIT 100
 *
 * 2. For each event:
 *    a. Send to RabbitMQ with CorrelationData (messageId)
 *    b. On confirm callback:
 *       - If ACK: markAsCompleted()
 *       - If NACK: incrementRetryCount()
 *
 * 3. Cleanup: DELETE completed events older than 7 days (daily)
 * </pre>
 *
 * <h3>Idempotency</h3>
 * Consumers should use the messageId (correlationId) to detect duplicates.
 * The publisher never re-sends an event that was already PUBLISHED (awaiting confirm).
 *
 * @see OutboxEvent for event lifecycle
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxPublisher {

    private final OutboxEventMapper outboxEventMapper;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final RedissonClient redissonClient;

    /** Maximum events to process per poll cycle */
    private static final int BATCH_SIZE = 100;
    /** Number of days to retain completed events before cleanup. */
    private static final long COMPLETED_EVENT_RETENTION_DAYS = 7;

    /**
     * Poll outbox table every 500ms and publish pending events.
     * This is the core of the Transactional Outbox pattern.
     */
    @Scheduled(fixedDelayString = "${flight.outbox.poll-interval-ms:500}")
    public void pollAndPublish() {
        RLock lock = redissonClient.getLock("lock:outbox:publish");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running outbox publish, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("Outbox publish lock acquisition interrupted, skipping");
            return;
        }
        try {
            List<OutboxEvent> pendingEvents = outboxEventMapper.selectPendingEvents(BATCH_SIZE);

            if (pendingEvents.isEmpty()) {
                return;
            }

            log.debug("Outbox: processing {} pending events", pendingEvents.size());

            for (OutboxEvent event : pendingEvents) {
                publishEvent(event);
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Publish a single event to RabbitMQ.
     *
     * @param event the outbox event to publish
     */
    private void publishEvent(OutboxEvent event) {
        try {
            // Mark as PUBLISHED first to prevent duplicate sends
            int updated = outboxEventMapper.markAsPublished(event.getId(), LocalDateTime.now());
            if (updated == 0) {
                // Already being processed by another instance
                log.debug("Outbox event {} already being processed, skipping", event.getId());
                return;
            }

            // Build routing key from event type
            String routingKey = event.getEventType();
            CorrelationData correlationData = new CorrelationData(event.getMessageId());

            // Publish to RabbitMQ
            rabbitTemplate.convertAndSend(
                    RabbitConfig.EXCHANGE,
                    routingKey,
                    event.getPayload(),
                    message -> {
                        message.getMessageProperties().setCorrelationId(event.getMessageId());
                        message.getMessageProperties().setContentType("application/json");
                        return message;
                    },
                    correlationData
            );

            log.info("Outbox: published event id={}, type={}, messageId={}",
                    event.getId(), event.getEventType(), event.getMessageId());

            // Handle confirm callback asynchronously
            correlationData.getFuture().whenComplete((ack, ex) -> {
                if (ex != null) {
                    log.warn("Outbox: publish failed for event {}, reason: {}",
                            event.getId(), ex.getMessage());
                    handlePublishFailure(event, ex.getMessage());
                } else if (!ack.isAck()) {
                    log.warn("Outbox: RabbitMQ NACK for event {} (broker rejected)",
                            event.getId());
                    handlePublishFailure(event, "RabbitMQ NACK");
                } else {
                    log.debug("Outbox: confirmed event {} (messageId={})",
                            event.getId(), event.getMessageId());
                    markAsCompleted(event.getId());
                }
            });

        } catch (Exception e) {
            log.error("Outbox: unexpected error publishing event id={}: {}",
                    event.getId(), e.getMessage(), e);
            handlePublishFailure(event, e.getMessage());
        }
    }

    /**
     * Handle publish failure: increment retry count.
     */
    private void handlePublishFailure(OutboxEvent event, String error) {
        try {
            outboxEventMapper.incrementRetryCount(event.getId(), error, LocalDateTime.now());
        } catch (Exception e) {
            log.error("Outbox: failed to increment retry count for event {}: {}",
                    event.getId(), e.getMessage());
        }
    }

    /**
     * Mark event as completed after consumer confirms receipt.
     */
    private void markAsCompleted(Long eventId) {
        try {
            int updated = outboxEventMapper.markAsCompleted(eventId, LocalDateTime.now());
            if (updated > 0) {
                log.debug("Outbox: event {} marked as COMPLETED", eventId);
            }
        } catch (Exception e) {
            log.error("Outbox: failed to mark event {} as completed: {}", eventId, e.getMessage());
        }
    }

    /**
     * Cleanup old completed events once per day.
     * Keeps completed events for 7 days for audit and debugging.
     */
    @Scheduled(cron = "${flight.outbox.cleanup-cron:0 0 3 * * ?}")
    public void cleanupOldEvents() {
        LocalDateTime sevenDaysAgo = LocalDateTime.now().minusDays(COMPLETED_EVENT_RETENTION_DAYS);
        int deleted = outboxEventMapper.deleteOldCompletedEvents(sevenDaysAgo);
        if (deleted > 0) {
            log.info("Outbox: cleaned up {} completed events older than 7 days", deleted);
        }
    }

    // ---- Utility method for writing to outbox ----

    /**
     * Write an event to the outbox table.
     * Call this INSIDE your @Transactional method to ensure atomicity.
     *
     * <p>Example usage in OrderService:
     * <pre>
     * &#64;Transactional
     * public OrderVO createOrder(...) {
     *     // Business logic...
     *     orderMapper.insert(order);
     *
     *     // Write to outbox (same transaction as order creation)
     *     outboxPublisher.saveToOutbox("order.created", order.getId(), orderVO);
     *     return orderVO;
     * }
     * </pre>
     *
     * @param eventType routing key (e.g., "order.created")
     * @param aggregateId ID of the aggregate (e.g., orderId)
     * @param payload the event payload as an object (will be serialized to JSON)
     * @param <T> payload type
     */
    public <T> void saveToOutbox(String eventType, Long aggregateId, T payload) {
        try {
            String jsonPayload = objectMapper.writeValueAsString(payload);
            String messageId = UUID.randomUUID().toString().replace("-", "");

            OutboxEvent event = new OutboxEvent();
            event.setEventType(eventType);
            event.setAggregateId(aggregateId);
            event.setPayload(jsonPayload);
            event.setMessageId(messageId);
            event.setStatus("PENDING");
            event.setRetryCount(0);
            event.setCreatedAt(LocalDateTime.now());

            outboxEventMapper.insert(event);
            log.debug("Outbox: saved event type={}, aggregateId={}, messageId={}",
                    eventType, aggregateId, messageId);

        } catch (Exception e) {
            // This should NOT happen if called within a transaction
            // because the transaction will be rolled back
            throw new RuntimeException("Failed to save event to outbox: " + eventType, e);
        }
    }
}