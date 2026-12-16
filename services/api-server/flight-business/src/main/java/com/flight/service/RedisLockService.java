package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Redisson-based distributed lock service.
 *
 * <p>Provides non-blocking tryLock/unlock semantics backed by Redisson {@link RLock}.
 * Compared to the previous SETNX implementation, Redisson locks are:</p>
 * <ul>
 *   <li>Reentrant — the same thread can acquire the same lock multiple times.</li>
 *   <li>Owner-safe — only the lock holder can release it.</li>
 *   <li>Watchdog-capable — locks with no explicit lease time are auto-renewed.
 *       Here we keep the explicit lease time to match the previous 5-second expiry.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedisLockService {

    /**
     * Prefix applied to every lock key stored in Redis.
     */
    private static final String LOCK_KEY_PREFIX = "seat:lock:";

    private final RedissonClient redissonClient;

    /**
     * Attempt to acquire a distributed lock.
     *
     * @param key            the logical resource to lock (will be prefixed
     *                       with {@link #LOCK_KEY_PREFIX})
     * @param value          identifier of the lock holder (e.g. user id as
     *                       string); used for logging only under Redisson
     * @param timeoutSeconds lock auto-expire time
     * @return {@code true} if the lock was acquired, {@code false} otherwise
     */
    public boolean tryLock(String key, String value, long timeoutSeconds) {
        String lockKey = buildLockKey(key);
        RLock lock = redissonClient.getLock(lockKey);

        try {
            boolean acquired = lock.tryLock(0, timeoutSeconds, TimeUnit.SECONDS);
            if (acquired) {
                log.debug("Redis lock acquired: key={}, value={}", lockKey, value);
            } else {
                log.debug("Redis lock acquisition failed (already held): key={}, value={}", lockKey, value);
            }
            return acquired;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Redis lock acquisition interrupted: key={}, value={}", lockKey, value);
            return false;
        }
    }

    /**
     * Release a distributed lock, but only if the caller is still the
     * current holder.
     *
     * @param key   the logical resource to unlock
     * @param value the expected lock holder identifier (used for logging)
     */
    public void unlock(String key, String value) {
        String lockKey = buildLockKey(key);
        RLock lock = redissonClient.getLock(lockKey);

        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
            log.debug("Redis lock released: key={}, value={}", lockKey, value);
        } else {
            // This can happen when the lock has already expired
            // (auto-release) or was acquired by a different holder.
            log.warn("Redis unlock skipped (lock not held by caller or "
                    + "already expired): key={}, value={}", lockKey, value);
        }
    }

    private static String buildLockKey(String key) {
        return LOCK_KEY_PREFIX + key;
    }
}