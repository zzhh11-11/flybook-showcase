package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Manual cache operations supporting Cache-Aside + delayed double-delete patterns.
 *
 * <p>Architecture: L1 (Caffeine) -> L2 (Redis) -> MySQL (fallback)</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CacheService {

    private final CacheManager caffeineCacheManager;
    private final StringRedisTemplate redisTemplate;
    private final FlightRouteCacheService flightRouteCacheService;

    /** Delay in milliseconds before delayed cache eviction. */
    private static final long DELAYED_EVICT_DELAY_MS = 500;

    /**
     * Read from cache (L1 only; L2 is handled at service level or via
     * RedisCacheManager when {@code @Cacheable} is used).
     */
    @SuppressWarnings("unchecked")
    public <T> T get(String cacheName, String key, Class<T> type) {
        Cache l1 = caffeineCacheManager.getCache(cacheName);
        if (l1 != null) {
            Cache.ValueWrapper wrapper = l1.get(key);
            if (wrapper != null) {
                log.debug("L1 cache hit: {}/{}", cacheName, key);
                return (T) wrapper.get();
            }
        }
        return null;
    }

    /**
     * Write to L1 cache.
     */
    public void put(String cacheName, String key, Object value) {
        Cache l1 = caffeineCacheManager.getCache(cacheName);
        if (l1 != null) {
            l1.put(key, value);
        }
    }

    /**
     * Delayed double-delete for cache consistency.
     *
     * <ol>
     *   <li>Immediate eviction from L1 (all cache names)</li>
     *   <li>Async eviction from L1 + L2 after 500ms delay</li>
     * </ol>
     */
    public void evictWithDelay(String... keys) {
        for (String key : keys) {
            evictAll(key);
            delayedEvict(key);
        }
    }

    /**
     * Asynchronous delayed eviction (L1 + L2) using the project's
     * {@code eventExecutor} thread pool.
     *
     * Uses {@link CacheManager#getCache(String)} to evict from all
     * registered caches (Caffeine + Redis) rather than hard-coding
     * a key pattern that may not match the actual Redis key format.
     */
    @Async("eventExecutor")
    public void delayedEvict(String cacheKey) {
        try {
            TimeUnit.MILLISECONDS.sleep(DELAYED_EVICT_DELAY_MS);
            evictAll(cacheKey);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Evict key from all registered caches (L1 + L2).
     */
    private void evictAll(String key) {
        caffeineCacheManager.getCacheNames().forEach(name -> {
            Cache cache = caffeineCacheManager.getCache(name);
            if (cache != null) {
                cache.evict(key);
            }
        });
    }

    /**
     * Clear all entries in a named L1 (Caffeine) cache.
     * Use when the underlying data changes broadly (e.g. flight deletion)
     * and precise key eviction is impractical.
     */
    public void clearCache(String cacheName) {
        Cache cache = caffeineCacheManager.getCache(cacheName);
        if (cache != null) {
            cache.clear();
            log.debug("L1 cache cleared: {}", cacheName);
        }
    }

    /**
     * Evict all Redis keys matching a prefix.
     *
     * Uses SCAN (cursor-based iteration) instead of KEYS to avoid
     * blocking Redis on large datasets in production.
     */
    public void evictByPrefix(String prefix) {
        String pattern = prefix + "*";
        try {
            var factory = redisTemplate.getConnectionFactory();
            if (factory == null) {
                return;
            }
            try (var conn = factory.getConnection();
                 var cursor = conn.keyCommands().scan(
                         org.springframework.data.redis.core.ScanOptions.scanOptions()
                                 .match(pattern).count(100).build())) {
                while (cursor.hasNext()) {
                    byte[] key = cursor.next();
                    redisTemplate.delete(new String(key, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            log.warn("Failed to evict cache by prefix '{}': {}", prefix, e.getMessage());
        }
    }

    /**
     * 航班状态变更（NORMAL/DELAYED/CANCELLED）或航班信息更新后清理相关缓存。
     *
     * <p>清理范围：</p>
     * <ol>
     *   <li>L1 {@code flightDetail} 单条记录（key: {@code "flight:{id}"})</li>
     *   <li>L1 {@code flightSearch} 全量清理（key 为 MD5 哈希，无法精确匹配前缀）</li>
     *   <li>L1 {@code seatLayout}（状态变更可能影响可订座位）</li>
     *   <li>L1 {@code popularDestinations} / {@code popularRoutes} 热门推荐缓存</li>
     *   <li>L2 Redis {@code flight:list:*} 航线维度缓存（SCAN + DELETE，避免 KEYS 阻塞）</li>
     * </ol>
     *
     * <p>缓存清理失败仅记录 WARN 日志，不向上抛出 —— Redis/Caffeine 都有 TTL 兜底，
     * 主业务事务不应因缓存清理失败而回滚。</p>
     *
     * @param flightId 航班 ID（可为 null，此时跳过单条 flightDetail 清理，仅做全量清理）
     */
    public void evictFlightRelatedCache(Long flightId) {
        try {
            // 1. 精确清理 L1 flightDetail 单条记录
            if (flightId != null) {
                Cache flightDetailCache = caffeineCacheManager.getCache("flightDetail");
                if (flightDetailCache != null) {
                    flightDetailCache.evict("flight:" + flightId);
                }
            }
            // 2. 清理 L1 flightSearch 全量缓存（key 为 MD5 哈希，无法前缀匹配）
            clearCache("flightSearch");
            // 3. 清理 L1 seatLayout 缓存（状态变更可能影响可订座位展示）
            clearCache("seatLayout");
            // 4. 清理 L1 热门推荐缓存（航班状态变更会影响推荐排序结果）
            clearCache("popularDestinations");
            clearCache("popularRoutes");
            // 5. 清理 L2 Redis 航线维度缓存（flight:list:*）。
            //    改用索引集合删除：原先的 SCAN 会对整个键空间做全量遍历（O(键空间)），
            //    在百万级键实例上单次数十秒，且本方法在座位状态变更的 afterCommit 中
            //    同步执行，直接把取消/改签等写请求拖到网关超时（504）。
            flightRouteCacheService.evictAllIndexed();
            log.info("Flight-related cache evicted for flightId={}", flightId);
        } catch (Exception e) {
            // 缓存清理失败不影响主业务，仅记录 WARN
            log.warn("Failed to evict flight-related cache for flightId={}: {}", flightId, e.getMessage());
        }
    }
}