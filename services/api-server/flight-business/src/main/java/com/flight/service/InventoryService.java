package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.FlightInventorySegment;
import com.flight.entity.FlightSeatSummary;
import com.flight.exception.OptimisticLockException;
import com.flight.mapper.FlightInventorySegmentMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryService {

    private final FlightInventorySegmentMapper segmentMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final StringRedisTemplate redisTemplate;

    private static final String REDIS_INVENTORY_KEY = "inv:seg:";

    /**
     * Redis 库存 key TTL（天）。<=0 表示不设 TTL（旧行为）。
     * 航班 key 最长生命周期 = days-ahead(7) + 当天(1) + retention-days(3) + hard-delete-after-days(7) ≈ 18 天，
     * 45 天留两倍余量；TTL 过期后 key 缺失走 MySQL 回退，正确性无损。
     */
    @Value("${flight.inventory.redis-key-ttl-days:45}")
    private long redisKeyTtlDays;

    /** Maximum retry attempts for optimistic lock conflicts. */
    private static final int MAX_RETRY_ATTEMPTS = 3;

    /**
     * 初始化航班库存段（每个舱位分前舱/后舱两段）。
     * Redis 写入带 TTL（{@link #setWithTtl}），避免 key 永不过期堆积为孤儿 key。
     */
    @Transactional
    public void initializeSegments(Long flightId, Long cabinClassId, int totalSeats) {
        int halfSeats = totalSeats / 2;
        int remainingSeats = totalSeats - halfSeats;

        createSegment(flightId, cabinClassId, "FRONT", halfSeats);
        createSegment(flightId, cabinClassId, "BACK", remainingSeats);

        // 同步到 Redis
        setWithTtl(REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":FRONT", String.valueOf(halfSeats));
        setWithTtl(REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":BACK", String.valueOf(remainingSeats));
    }

    private void createSegment(Long flightId, Long cabinClassId, String segmentNo, int seats) {
        FlightInventorySegment segment = new FlightInventorySegment();
        segment.setFlightId(flightId);
        segment.setCabinClassId(cabinClassId);
        segment.setSegmentNo(segmentNo);
        segment.setTotalSeats(seats);
        segment.setAvailableSeats(seats);
        segment.setVersion(0);
        segmentMapper.insert(segment);
    }

    /**
     * TTL 感知写入：redisKeyTtlDays > 0 时带过期时间写入，否则保持无 TTL 旧行为。
     */
    private void setWithTtl(String key, String value) {
        if (redisKeyTtlDays > 0) {
            redisTemplate.opsForValue().set(key, value, Duration.ofDays(redisKeyTtlDays));
        } else {
            redisTemplate.opsForValue().set(key, value);
        }
    }

    /**
     * 清理指定航班的 Redis 分段库存 key（hard-delete purge 时调用）。
     *
     * <p>必须在 MySQL 行删除<b>之前</b>调用：key 列表由 flight_inventory_segments
     * 表的 (flightId, cabinClassId, segmentNo) 构建得出，purge 会删除这些行。
     * key 缺失或提前过期均安全：tryDeduct/getRedisInventory 回退 MySQL。</p>
     */
    public void cleanupInventoryKeys(Collection<Long> flightIds) {
        if (flightIds == null || flightIds.isEmpty()) {
            return;
        }
        List<FlightInventorySegment> segments = segmentMapper.selectList(
                new LambdaQueryWrapper<FlightInventorySegment>()
                        .in(FlightInventorySegment::getFlightId, flightIds));
        if (segments.isEmpty()) {
            return;
        }
        List<String> keys = new ArrayList<>(segments.size());
        for (FlightInventorySegment segment : segments) {
            keys.add(REDIS_INVENTORY_KEY + segment.getFlightId() + ":"
                    + segment.getCabinClassId() + ":" + segment.getSegmentNo());
        }
        redisTemplate.delete(keys);
    }

    /**
     * Lua script: atomically check-and-decrement Redis inventory across
     * FRONT and BACK segments. Returns the segment name (FRONT/BACK)
     * or nil if both are at zero.
     *
     * Atomic because Lua scripts execute as a single serialized operation
     * in Redis — no read-check-write race between concurrent clients.
     */
    private static final String ATOMIC_DEDUCT_LUA =
        "local f = tonumber(redis.call('GET', KEYS[1]) or '0')\n"
        + "local b = tonumber(redis.call('GET', KEYS[2]) or '0')\n"
        + "if f + b == 0 then return nil end\n"
        + "if f >= b and f > 0 then\n"
        + "  redis.call('DECR', KEYS[1])\n"
        + "  return 'FRONT'\n"
        + "elseif b > 0 then\n"
        + "  redis.call('DECR', KEYS[2])\n"
        + "  return 'BACK'\n"
        + "end\n"
        + "return nil";

    /**
     * Try to deduct inventory for a flight + cabin class.
     *
     * Uses a Redis Lua script for an atomic check-then-decrement,
     * eliminating the read-check-write race. Falls back to MySQL
     * with optimistic locking as the authoritative source.
     *
     * @return segmentId if deduction succeeded, null if no inventory
     */
    @Transactional
    public Long tryDeduct(Long flightId, Long cabinClassId) {
        // Loop-limited retry (max 3 attempts) to prevent StackOverflow from recursion
        for (int attempt = 0; attempt < MAX_RETRY_ATTEMPTS; attempt++) {
            Long result = tryDeductOnce(flightId, cabinClassId);
            if (result != null) {
                return result;
            }
            if (attempt < 2) {
                log.debug("Inventory optimistic lock conflict flight={} cabin={}, retry {}/3",
                        flightId, cabinClassId, attempt + 1);
            }
        }
        return null;
    }

    private Long tryDeductOnce(Long flightId, Long cabinClassId) {
        String frontKey = REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":FRONT";
        String backKey  = REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":BACK";

        // Record preValues for precise rollback (avoid INCR/DECR accumulation errors)
        String preFront = redisTemplate.opsForValue().get(frontKey);
        String preBack  = redisTemplate.opsForValue().get(backKey);

        String selectedSegment = redisTemplate.execute(
                new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                        ATOMIC_DEDUCT_LUA, String.class),
                java.util.List.of(frontKey, backKey));

        // Whether Redis was actually decremented by the Lua script
        final boolean redisDecremented = (selectedSegment != null);

        try {
            // Fallback: Redis empty → check MySQL directly
            if (selectedSegment == null) {
                List<FlightInventorySegment> segments = segmentMapper.selectList(
                        new LambdaQueryWrapper<FlightInventorySegment>()
                                .eq(FlightInventorySegment::getFlightId, flightId)
                                .eq(FlightInventorySegment::getCabinClassId, cabinClassId)
                                .gt(FlightInventorySegment::getAvailableSeats, 0));
                if (segments.isEmpty()) {
                    return null;
                }
                FlightInventorySegment fb = segments.get(
                        ThreadLocalRandom.current().nextInt(segments.size()));
                selectedSegment = fb.getSegmentNo();
            }

            // MySQL optimistic-lock deduction (authoritative)
            FlightInventorySegment target = segmentMapper.selectOne(
                    new LambdaQueryWrapper<FlightInventorySegment>()
                            .eq(FlightInventorySegment::getFlightId, flightId)
                            .eq(FlightInventorySegment::getCabinClassId, cabinClassId)
                            .eq(FlightInventorySegment::getSegmentNo, selectedSegment));
            if (target == null || target.getAvailableSeats() <= 0) {
                // No available seats in this segment, tell caller to retry.
                // Only compensate when the Lua script actually decremented: on the
                // Redis-miss path (redisDecremented == false) this key need not exist,
                // and INCR would fabricate inventory that was never there -- with no
                // TTL, so it would never expire.
                if (redisDecremented) {
                    redisTemplate.opsForValue().increment(
                            REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":" + selectedSegment);
                }
                return null; // caller will retry
            }

            int affected = segmentMapper.decrementSeats(target.getId(), target.getVersion());
            if (affected > 0) {
                // 同步扣减预聚合表余票，保证搜索结果实时准确
                decrementSeatSummary(flightId, cabinClassId);
                // The Lua script already decremented Redis, but this DB transaction has
                // NOT committed yet. tryDeduct() normally joins the CALLER's transaction,
                // so the caller can still fail afterwards: the DB decrement rolls back
                // while the Redis decrement survives, leaking inventory. Nothing repairs
                // it either -- InventorySyncListener only reconciles from paid orders, so
                // a segment that never reaches zero stays permanently short. Compensate
                // on rollback; leave Redis untouched when the transaction commits.
                if (redisDecremented) {
                    registerRedisRollbackCompensation(
                            REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":" + selectedSegment,
                            "FRONT".equals(selectedSegment) ? preFront : preBack);
                }
                return target.getId();
            }

            // Optimistic lock failed → compensate Redis, caller will retry.
            // Guarded for the same reason as above: only undo a real decrement.
            if (redisDecremented) {
                redisTemplate.opsForValue().increment(
                        REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":" + selectedSegment);
            }
            return null; // caller will retry
        } catch (RuntimeException e) {
            // DB transaction failed → roll back Redis decrement to preValue
            if (redisDecremented) {
                String rollbackKey = REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":" + selectedSegment;
                String preValue = "FRONT".equals(selectedSegment) ? preFront : preBack;
                rollbackRedisToPreValue(rollbackKey, preValue, "deduct");
            }
            throw e;
        }
    }

    /**
     * 回补库存（取消/退款时调用）。
     *
     * Redis 恢复 → DB 事务 → 失败时 Redis 重新扣减（try-catch 模式）。
     * Redis increment happens first; if the DB transaction then throws, the
     * Redis key is restored to its preValue so Redis does not over-count.
     */
    @Transactional
    public void restore(Long segmentId) {
        FlightInventorySegment segment = segmentMapper.selectById(segmentId);
        if (segment == null) {
            return;
        }
        String redisKey = REDIS_INVENTORY_KEY + segment.getFlightId() + ":" + segment.getCabinClassId() + ":" + segment.getSegmentNo();
        // Record preValue for precise rollback (avoid INCR/DECR accumulation errors)
        String preValue = redisTemplate.opsForValue().get(redisKey);
        // Redis restore first
        redisTemplate.opsForValue().increment(redisKey);
        try {
            if (restoreDbWithRetry(segmentId)) {
                return; // DB success — Redis increment stays
            }
            // Segment disappeared mid-restore → roll back Redis increment
            rollbackRedisToPreValue(redisKey, preValue, "restore");
        } catch (RuntimeException e) {
            // DB transaction failed → re-deduct Redis (restore to preValue)
            rollbackRedisToPreValue(redisKey, preValue, "restore");
            throw e;
        }
    }

    /**
     * Optimistic-lock retry loop for the DB side of inventory restore.
     * @return true if seats were incremented, false if the segment disappeared
     */
    private boolean restoreDbWithRetry(Long segmentId) {
        for (int attempt = 0; attempt < MAX_RETRY_ATTEMPTS; attempt++) {
            FlightInventorySegment fresh = segmentMapper.selectById(segmentId);
            if (fresh == null) {
                return false;
            }
            int affected = segmentMapper.incrementSeats(fresh.getId(), fresh.getVersion());
            if (affected > 0) {
                // 同步回补预聚合表余票，保证搜索结果实时准确
                incrementSeatSummary(fresh.getFlightId(), fresh.getCabinClassId());
                return true;
            }
            if (attempt < MAX_RETRY_ATTEMPTS - 1) {
                log.debug("Inventory restore optimistic lock conflict segmentId={}, retry {}/{}",
                        segmentId, attempt + 1, MAX_RETRY_ATTEMPTS);
            }
        }
        throw new com.flight.exception.OptimisticLockException(
                "库存回补失败，segmentId=" + segmentId + " 乐观锁冲突");
    }

    /**
     * Compensate a Redis inventory decrement if the surrounding DB transaction
     * does not commit.
     *
     * <p>{@link #tryDeductOnce} only compensates failures it observes itself. It
     * cannot see a rollback that happens <em>later</em>: because {@link #tryDeduct}
     * is {@code @Transactional} with default propagation, it usually joins the
     * caller's transaction, and that caller can still fail after the deduction
     * succeeded. The DB decrement then rolls back while the Redis decrement survives,
     * permanently overstating how many seats are sold.</p>
     *
     * <p>Registering a transaction synchronization closes that window. The
     * compensation runs only when the outermost transaction did not commit, and it
     * reuses {@link #rollbackRedisToPreValue} so the key's original TTL (or absence)
     * is restored exactly.</p>
     *
     * @param key      Redis inventory key that the Lua script decremented
     * @param preValue value the key held before the decrement, or {@code null} if absent
     */
    private void registerRedisRollbackCompensation(String key, String preValue) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // No active transaction means nothing can roll back; the decrement stands.
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    rollbackRedisToPreValue(key, preValue, "deduct-outer-rollback");
                }
            }
        });
    }

    /**
     * Restore a Redis inventory key to its pre-transaction value after a DB
     * transaction failure. Uses a TTL-aware set() (or delete() when the key
     * was absent) for precise rollback, avoiding INCR/DECR accumulation drift
     * and re-applying the TTL so the key is not reset to permanent.
     */
    private void rollbackRedisToPreValue(String key, String preValue, String operation) {
        try {
            if (preValue != null) {
                setWithTtl(key, preValue);
            } else {
                redisTemplate.delete(key);
            }
            log.warn("Redis inventory rolled back after DB failure: key={}, preValue={}, op={}",
                    key, preValue, operation);
        } catch (RuntimeException e) {
            log.error("Failed to roll back Redis inventory after DB failure: key={}, op={}",
                    key, operation, e);
        }
    }

    /**
     * 扣减 flight_seat_summary 预聚合表余票（乐观锁重试）。
     * 与 flight_inventory_segment 扣减保持同事务，确保搜索结果余票实时准确。
     */
    private void decrementSeatSummary(Long flightId, Long cabinClassId) {
        for (int attempt = 0; attempt < MAX_RETRY_ATTEMPTS; attempt++) {
            FlightSeatSummary summary = flightSeatSummaryMapper.selectOne(
                    new LambdaQueryWrapper<FlightSeatSummary>()
                            .eq(FlightSeatSummary::getFlightId, flightId)
                            .eq(FlightSeatSummary::getCabinClassId, cabinClassId));
            if (summary == null) {
                log.warn("FlightSeatSummary not found for flightId={}, cabinClassId={}", flightId, cabinClassId);
                return;
            }
            // available_seats=0 时静默返回：候补用户用 LOCKED 预留座位下单（LOCKED→SOLD），
            // 不应扣减 available_seats（LOCKED 不计入 available）。预聚合表会在下次 recomputeByFlightId 时修正。
            // fix-waitlist-seat-summary-optimistic-lock：避免乐观锁冲突异常阻塞候补用户下单
            if (summary.getAvailableSeats() <= 0) {
                log.info("FlightSeatSummary available_seats=0, skip decrement "
                        + "(likely LOCKED→SOLD for waitlist), flightId={}, cabinClassId={}", flightId, cabinClassId);
                return;
            }
            int affected = flightSeatSummaryMapper.decrementAvailableSeats(
                    flightId, cabinClassId, summary.getVersion());
            if (affected > 0) {
                return;
            }
            if (attempt < MAX_RETRY_ATTEMPTS - 1) {
                log.debug("FlightSeatSummary deduct optimistic lock conflict flight={}, cabin={}, retry {}/{}",
                        flightId, cabinClassId, attempt + 1, MAX_RETRY_ATTEMPTS);
            }
        }
        throw new OptimisticLockException(
                "预聚合表余票扣减失败，flightId=" + flightId + "，cabinClassId=" + cabinClassId + " 乐观锁冲突");
    }

    /**
     * 回补 flight_seat_summary 预聚合表余票（乐观锁重试）。
     * 与 flight_inventory_segment 回补保持同事务，确保取消/退款后搜索结果余票 +1。
     */
    private void incrementSeatSummary(Long flightId, Long cabinClassId) {
        for (int attempt = 0; attempt < MAX_RETRY_ATTEMPTS; attempt++) {
            FlightSeatSummary summary = flightSeatSummaryMapper.selectOne(
                    new LambdaQueryWrapper<FlightSeatSummary>()
                            .eq(FlightSeatSummary::getFlightId, flightId)
                            .eq(FlightSeatSummary::getCabinClassId, cabinClassId));
            if (summary == null) {
                log.warn("FlightSeatSummary not found for flightId={}, cabinClassId={}", flightId, cabinClassId);
                return;
            }
            int affected = flightSeatSummaryMapper.incrementAvailableSeats(
                    flightId, cabinClassId, summary.getVersion());
            if (affected > 0) {
                return;
            }
            if (attempt < MAX_RETRY_ATTEMPTS - 1) {
                log.debug("FlightSeatSummary restore optimistic lock conflict flight={}, cabin={}, retry {}/{}",
                        flightId, cabinClassId, attempt + 1, MAX_RETRY_ATTEMPTS);
            }
        }
        throw new OptimisticLockException(
                "预聚合表余票回补失败，flightId=" + flightId + "，cabinClassId=" + cabinClassId + " 乐观锁冲突");
    }

    /**
     * 获取实时库存 — Redis 优先，无数据时回退 DB。
     *
     * Uses segment-level prefix keys ({FRONT,BACK}) instead of KEYS *
     * to avoid O(N) full Redis keyspace scan.
     */
    public int getRedisInventory(Long flightId, Long cabinClassId) {
        // Try known segment keys instead of scanning with KEYS *
        String[] segmentNos = {"FRONT", "BACK"};
        int total = 0;
        boolean anyInRedis = false;
        for (String segNo : segmentNos) {
            String key = REDIS_INVENTORY_KEY + flightId + ":" + cabinClassId + ":" + segNo;
            String v = redisTemplate.opsForValue().get(key);
            if (v != null) {
                anyInRedis = true;
                total += Integer.parseInt(v);
            }
        }
        if (anyInRedis) {
            return total;
        }

        // Fallback: sum from DB
        List<FlightInventorySegment> segments = segmentMapper.selectList(
                new LambdaQueryWrapper<FlightInventorySegment>()
                        .eq(FlightInventorySegment::getFlightId, flightId)
                        .eq(FlightInventorySegment::getCabinClassId, cabinClassId));
        return segments.stream().mapToInt(FlightInventorySegment::getAvailableSeats).sum();
    }
}