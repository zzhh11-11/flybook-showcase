package com.flight.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.flight.dto.response.FlightVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 航线维度 Redis 缓存服务。
 *
 * <p>缓存「出发地-目的地-日期」维度的航班列表（未过滤、未排序的原始 FlightVO 列表），
 * 搜索时先查 Redis，命中后在内存中完成 filter/sort，避免重复查库。</p>
 *
 * <p>Key 设计：{@code flight:list:{dep_code}:{arr_code}:{dep_date}}，
 * TTL 24 小时（模拟系统航班数据静态稳定）。</p>
 */
@Slf4j
@Service
public class FlightRouteCacheService {

    /** Redis key 前缀 */
    /** SCAN 游标单批返回上限。 */
    private static final int SCAN_BATCH_COUNT = 200;
    private static final String KEY_PREFIX = "flight:list:";

    /**
     * 索引集合键：记录所有 {@code flight:list:*} 键名。
     *
     * <p>批量清理航线缓存时，若直接 SCAN 匹配 {@code flight:list:*}，SCAN 会对整个
     * Redis 键空间做全量遍历（O(键空间)），在生产级实例（百万级键）上单次可达数十秒。
     * 改为维护索引集合后，清理成本降为 O(缓存条目数)。</p>
     */
    private static final String INDEX_KEY = KEY_PREFIX + "__index__";

    /** 缓存 TTL：24 小时 */
    private static final Duration CACHE_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public FlightRouteCacheService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
    }

    /**
     * 构建缓存 key。
     *
     * @param depCode 出发机场三字码（大写）
     * @param arrCode 到达机场三字码（大写）
     * @param date    出发日期（yyyy-MM-dd）
     * @return 形如 {@code flight:list:PEK:SHA:2026-07-01}
     */
    public String buildKey(String depCode, String arrCode, LocalDate date) {
        return KEY_PREFIX + depCode.toUpperCase(java.util.Locale.ROOT) + ":"
                + arrCode.toUpperCase(java.util.Locale.ROOT) + ":" + date.toString();
    }

    /**
     * 从 Redis 读取航线缓存。
     *
     * @param depCode 出发机场三字码
     * @param arrCode 到达机场三字码
     * @param date    出发日期
     * @return 命中返回航班列表（可能为空列表），未命中返回 null
     */
    public List<FlightVO> get(String depCode, String arrCode, LocalDate date) {
        String key = buildKey(depCode, arrCode, date);
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null) {
                return null;
            }
            return objectMapper.readValue(json, new TypeReference<List<FlightVO>>() {});
        } catch (Exception e) {
            log.warn("Failed to read flight route cache {}: {}", key, e.getMessage());
            return null;
        }
    }

    /**
     * 从 L2 航线缓存中读取直飞最低价（经济舱）。
     * 用于中转方案与直飞比价，避免重复调用搜索服务。
     *
     * @param depCode 出发机场三字码
     * @param arrCode 到达机场三字码
     * @param date    出发日期
     * @return 最低价，缓存未命中或航班列表为空时返回 null
     */
    public BigDecimal getDirectMinPrice(String depCode, String arrCode, LocalDate date) {
        List<FlightVO> flights = get(depCode, arrCode, date);
        if (flights == null || flights.isEmpty()) {
            return null;
        }
        return flights.stream()
                .filter(f -> f.getEconomyPrice() != null)
                .map(FlightVO::getEconomyPrice)
                .min(Comparator.naturalOrder())
                .orElse(null);
    }

    /**
     * 写入航线缓存（TTL 24h）。
     */
    public void put(String depCode, String arrCode, LocalDate date, List<FlightVO> flights) {
        if (flights == null) {
            return;
        }
        String key = buildKey(depCode, arrCode, date);
        try {
            String json = objectMapper.writeValueAsString(flights);
            redisTemplate.opsForValue().set(key, json, CACHE_TTL);
            // 登记索引集合，使后续批量清理不必对全键空间做 SCAN
            redisTemplate.opsForSet().add(INDEX_KEY, key);
            log.debug("Flight route cache populated: {} ({} flights)", key, flights.size());
        } catch (Exception e) {
            log.warn("Failed to write flight route cache {}: {}", key, e.getMessage());
        }
    }

    /**
     * 清除指定航线的缓存（航班变更时调用）。
     */
    public void evict(String depCode, String arrCode, LocalDate date) {
        String key = buildKey(depCode, arrCode, date);
        redisTemplate.delete(key);
        redisTemplate.opsForSet().remove(INDEX_KEY, key);
        log.debug("Flight route cache evicted: {}", key);
    }

    /**
     * 清除所有航线缓存（基于索引集合，成本与缓存条目数成正比）。
     *
     * <p>替代对全键空间做 {@code SCAN flight:list:*} 的做法：SCAN 即使无匹配键也会
     * 遍历整个键空间，在百万级键实例上单次数十秒，且该清理被放在座位状态变更的
     * afterCommit 中同步执行，会直接拖慢取消/改签等写请求。</p>
     *
     * @return 实际删除的缓存条目数
     */
    public int evictAllIndexed() {
        try {
            Set<String> keys = redisTemplate.opsForSet().members(INDEX_KEY);
            int cacheKeys = keys == null ? 0 : keys.size();

            // 一次性删除：索引集合 + 其登记的全部航线缓存键
            Set<String> toDelete = new HashSet<>();
            toDelete.add(INDEX_KEY);
            if (keys != null) {
                toDelete.addAll(keys);
            }
            redisTemplate.delete(toDelete);

            if (cacheKeys > 0) {
                log.info("Flight route cache evicted all (indexed): {} keys removed", cacheKeys);
            }
            return cacheKeys;
        } catch (Exception e) {
            log.warn("Failed to evict all flight route caches (indexed): {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 清除所有航线缓存（前缀批量删除）。
     * 使用 SCAN 避免阻塞 Redis，仅在批量归档/重建时调用。
     */
    public void evictAll() {
        try {
            var factory = redisTemplate.getConnectionFactory();
            if (factory == null) {
                return;
            }
            int deleted = 0;
            try (var conn = factory.getConnection();
                 var cursor = conn.keyCommands().scan(
                         org.springframework.data.redis.core.ScanOptions.scanOptions()
                                 .match(KEY_PREFIX + "*").count(SCAN_BATCH_COUNT).build())) {
                while (cursor.hasNext()) {
                    byte[] key = cursor.next();
                    redisTemplate.delete(new String(key, java.nio.charset.StandardCharsets.UTF_8));
                    deleted++;
                }
            }
            if (deleted > 0) {
                log.info("Flight route cache evicted all: {} keys removed", deleted);
            }
        } catch (Exception e) {
            log.warn("Failed to evict all flight route caches: {}", e.getMessage());
        }
    }

    /**
     * 判断 Redis 是否可用（用于预热时跳过未连接场景）。
     */
    public boolean isAvailable() {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(KEY_PREFIX + "__probe__"))
                    || redisTemplate.getConnectionFactory() != null;
        } catch (Exception e) {
            return false;
        }
    }
}
