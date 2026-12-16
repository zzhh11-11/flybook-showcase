package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Idempotency service for message deduplication.
 *
 * <p>Consumers should call {@link #tryAcquire(String)} before processing
 * a message. If the method returns false, the message was already processed
 * and should be acknowledged (not re-processed).
 *
 * <h3>Usage in RabbitMQ Consumer</h3>
 * <pre>
 * &#64;RabbitListener(queues = "order.created.queue")
 * public void onOrderCreated(Message message, OrderVO order) {
 *     String messageId = message.getMessageProperties().getCorrelationId();
 *
 *     // Idempotency check - skip if already processed
 *     if (!idempotencyService.tryAcquire(messageId)) {
 *         log.info("Duplicate message ignored: messageId={}", messageId);
 *         return;
 *     }
 *
 *     // Process the message...
 * }
 * </pre>
 *
 * <h3>Key Expiration</h3>
 * Processed message IDs are kept in Redis for 7 days.
 * This is sufficient for most use cases while avoiding unbounded growth.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private static final String KEY_PREFIX = "idempotency:";

    /** How long to keep processed message IDs in Redis */
    private static final Duration TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;

    /**
     * Try to acquire an idempotency lock for the given message ID.
     *
     * <p>If the message ID is new, this method returns true and records the lock.
     * If the message ID was already processed, this method returns false.
     *
     * @param messageId the correlation/ idempotency ID
     * @return true if this is a new message (can be processed), false if duplicate
     */
    public boolean tryAcquire(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            log.warn("Idempotency check called with null/blank messageId, allowing through");
            return true;
        }

        String key = KEY_PREFIX + messageId;
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, "1", TTL);

        if (Boolean.TRUE.equals(acquired)) {
            log.debug("Idempotency: acquired lock for messageId={}", messageId);
            return true;
        } else {
            log.debug("Idempotency: messageId={} already processed, skipping", messageId);
            return false;
        }
    }

    /**
     * Check if a message has already been processed (without acquiring lock).
     *
     * @param messageId the correlation/idempotency ID
     * @return true if already processed, false if new
     */
    public boolean isProcessed(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(KEY_PREFIX + messageId));
    }

    /**
     * Manually release an idempotency lock (for testing or manual intervention).
     *
     * @param messageId the correlation/idempotency ID
     */
    public void release(String messageId) {
        if (messageId != null && !messageId.isBlank()) {
            redisTemplate.delete(KEY_PREFIX + messageId);
            log.debug("Idempotency: released lock for messageId={}", messageId);
        }
    }
}