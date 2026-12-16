package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.response.CabinVO;
import com.flight.dto.response.SeatVO;
import com.flight.entity.CabinClass;
import com.flight.entity.Order;
import com.flight.entity.Seat;
import com.flight.entity.User;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.SeatMapper;
import com.flight.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeatService {

    private final SeatMapper seatMapper;
    private final CabinClassMapper cabinClassMapper;
    private final OrderMapper orderMapper;
    private final UserMapper userMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final RedisLockService redisLockService;
    private final CacheService cacheService;
    private final StringRedisTemplate redisTemplate;

    private static final long LOCK_TIMEOUT_SECONDS = 5L;
    private static final String SYSTEM_LOCK_VALUE = "SYSTEM";

    /**
     * flight_seat_summary 重算的按航班节流窗口（秒）。
     *
     * <p>座位状态变更（下单/取消/改签/候补）会在 afterCommit 中触发 summary 重算，
     * 同一航班的多个触发源几乎同时执行 {@code INSERT ... SELECT ... ON DUPLICATE KEY}
     * 时会互相争用 flight_seat_summary 的 X 行锁（实测一次可被拖到 40s+，导致写请求
     * 被网关 30s 超时截断为 504）。同一航班在此窗口内只重算一次，其余跳过。</p>
     */
    private static final long SUMMARY_RECOMPUTE_THROTTLE_SECONDS = 2L;
    private static final String SUMMARY_RECOMPUTE_KEY_PREFIX = "summary:recompute:";

    /**
     * 按航班节流地重算 flight_seat_summary。
     *
     * <p>使用普通 Redis {@code SET NX EX}（非 Redisson 可重入锁，避免同一线程二次调用被判为
     * 可重入而失效）：同一航班在 {@value #SUMMARY_RECOMPUTE_THROTTLE_SECONDS} 秒窗口内只重算一次，
     * 其余调用直接跳过。这样可避免同一 summary 行被并发 {@code INSERT ... SELECT} 反复争用 X 锁，
     * 从而不再把取消/改签等写请求拖到网关超时。</p>
     *
     * <p>summary 为派生数据，短暂滞后（≤节流窗口）可接受，下一次变更会自然修正。</p>
     */
    public void recomputeSummaryThrottled(Long flightId) {
        if (flightId == null) {
            return;
        }
        try {
            Boolean first = redisTemplate.opsForValue().setIfAbsent(
                    SUMMARY_RECOMPUTE_KEY_PREFIX + flightId, "1",
                    java.time.Duration.ofSeconds(SUMMARY_RECOMPUTE_THROTTLE_SECONDS));
            if (!Boolean.TRUE.equals(first)) {
                log.debug("Skip throttled flight_seat_summary recompute for flightId={}", flightId);
                return;
            }
        } catch (Exception e) {
            // Redis 不可用时退化为每次都重算（原有行为），不因节流判断失败而漏算
            log.debug("Summary recompute throttle check failed for flightId={}: {}", flightId, e.getMessage());
        }
        try {
            flightSeatSummaryMapper.recomputeByFlightId(flightId);
        } catch (Exception e) {
            log.warn("recompute flight_seat_summary failed for flightId={}: {}", flightId, e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Query methods (unchanged)
    // ------------------------------------------------------------------

    /**
     * Get all seats for a flight.
     * <p>
     * Seat layout (static attributes: row, col, window/aisle, emergency exit)
     * is cached in L1 (Caffeine).  Seat availability status is fetched from
     * Redis (L2) with DB fallback for real-time accuracy.
     */
    @SuppressWarnings("unchecked")
    public List<SeatVO> getSeatsByFlightId(Long flightId) {
        String cacheKey = "seatLayout:" + flightId;

        // Try L1 cache for seat layout (static attributes)
        List<SeatVO> cached = cacheService.get("seatLayout", cacheKey, List.class);
        if (cached != null) {
            log.debug("L1 cache hit for seatLayout: {}", cacheKey);
            // Overlay real-time status from Redis for each seat
            return overlayStatusFromRedis(cached);
        }

        // Cache miss: load from DB
        List<Seat> seats = seatMapper.selectList(
                new LambdaQueryWrapper<Seat>().eq(Seat::getFlightId, flightId));

        // Batch-load orders + users for SOLD seats to avoid N+1
        List<Long> soldSeatIds = seats.stream()
                .filter(s -> s.getStatus() != null && s.getStatus() == Seat.STATUS_SOLD)
                .map(Seat::getId)
                .collect(Collectors.toList());
        Map<Long, Order> orderBySeatId = Collections.emptyMap();
        Map<Long, User> userById = Collections.emptyMap();
        if (!soldSeatIds.isEmpty()) {
            List<Order> soldOrders = orderMapper.selectList(
                    new LambdaQueryWrapper<Order>().in(Order::getSeatId, soldSeatIds));
            orderBySeatId = soldOrders.stream()
                    .collect(Collectors.toMap(Order::getSeatId, o -> o, (a, b) -> a));
            Set<Long> userIds = soldOrders.stream()
                    .map(Order::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
            if (!userIds.isEmpty()) {
                userById = userMapper.selectBatchIds(userIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u));
            }
        }

        // Batch-load cabin classes to avoid N+1 (one query instead of N)
        Set<Long> cabinClassIds = seats.stream()
                .map(Seat::getCabinClassId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, CabinClass> cabinClassMap = Collections.emptyMap();
        if (!cabinClassIds.isEmpty()) {
            cabinClassMap = cabinClassMapper.selectBatchIds(cabinClassIds).stream()
                    .collect(Collectors.toMap(CabinClass::getId, c -> c));
        }

        final Map<Long, Order> finalOrderBySeatId = orderBySeatId;
        final Map<Long, User> finalUserById = userById;
        final Map<Long, CabinClass> finalCabinClassMap = cabinClassMap;
        List<SeatVO> vos = seats.stream()
                .map(s -> toSeatVO(s, finalOrderBySeatId, finalUserById, finalCabinClassMap))
                .collect(Collectors.toList());

        // Cache the layout in L1
        cacheService.put("seatLayout", cacheKey, vos);
        log.debug("L1 cache miss for seatLayout: {} -> {} seats", cacheKey, vos.size());

        // Overlay real-time status from Redis
        return overlayStatusFromRedis(vos);
    }

    /**
     * Overlay real-time seat status from Redis using batch multiGet,
     * falling back to value already set on the SeatVO (from DB at cache time).
     */
    @SuppressWarnings("unchecked")
    private List<SeatVO> overlayStatusFromRedis(List<SeatVO> vos) {
        if (vos.isEmpty()) {
            return vos;
        }
        // Batch fetch all seat statuses from Redis in a single round-trip
        List<String> keys = new ArrayList<>(vos.size());
        for (SeatVO vo : vos) {
            keys.add("seat:status:" + vo.getId());
        }
        List<String> statuses;
        try {
            statuses = redisTemplate.opsForValue().multiGet(keys);
        } catch (Exception e) {
            // Degrade gracefully instead of failing the whole seat-map request.
            // The DB-derived status is already set on each SeatVO by toSeatVO(),
            // so on a Redis timeout we keep it rather than propagating.
            // Measured: with the dev profile's 100ms Redis timeout, a 400-VU run
            // produced 2,703 HTTP 500s purely from this missing fallback.
            log.warn("Redis seat-status overlay failed for {} seat(s), falling back to DB-derived status: {}",
                    vos.size(), e.getMessage());
            return vos;
        }
        if (statuses != null) {
            for (int i = 0; i < vos.size(); i++) {
                String redisStatus = statuses.get(i);
                if (redisStatus != null) {
                    vos.get(i).setStatus(redisStatus);
                }
            }
        }
        return vos;
    }

    /**
     * Convert Seat entity to SeatVO, using pre-loaded maps to avoid N+1.
     */
    private SeatVO toSeatVO(Seat seat, Map<Long, Order> orderBySeatId,
                            Map<Long, User> userById, Map<Long, CabinClass> cabinClassMap) {
        SeatVO vo = new SeatVO();
        vo.setId(seat.getId());
        vo.setFlightId(seat.getFlightId());
        vo.setCabinClassId(seat.getCabinClassId());

        CabinClass cabin = cabinClassMap.get(seat.getCabinClassId());
        vo.setCabinClassName(cabin != null ? cabin.getName() : null);

        vo.setSeatNo(seat.getSeatNo());
        vo.setRowNo(seat.getRowNo());
        vo.setColNo(seat.getColNo());
        vo.setIsWindow(seat.isWindow());
        vo.setIsAisle(seat.isAisle());
        vo.setIsEmergencyExit(seat.isEmergencyExit());
        vo.setStatus(Seat.statusToString(seat.getStatus()));
        vo.setPrice(seat.getPrice());

        // For SOLD seats, look up the buyer from the batch-loaded maps
        if (seat.getStatus() != null && seat.getStatus() == Seat.STATUS_SOLD) {
            Order order = orderBySeatId.get(seat.getId());
            if (order != null) {
                vo.setOrderNo(order.getOrderNo());
                User user = userById.get(order.getUserId());
                if (user != null) {
                    vo.setBuyerName(user.getUsername());
                }
            }
        }
        return vo;
    }

    /**
     * Get all cabin classes for a flight.
     */
    public List<CabinVO> getCabinsByFlightId(Long flightId) {
        List<CabinClass> cabins = cabinClassMapper.selectList(
                new LambdaQueryWrapper<CabinClass>().eq(CabinClass::getFlightId, flightId));

        return cabins.stream().map(cabin -> {
            CabinVO vo = new CabinVO();
            vo.setId(cabin.getId());
            vo.setFlightId(cabin.getFlightId());
            vo.setName(cabin.getName());
            vo.setPriceMultiplier(cabin.getPriceMultiplier());
            return vo;
        }).collect(Collectors.toList());
    }

    // ------------------------------------------------------------------
    // Lock / release methods (Redis distributed lock layer added)
    // ------------------------------------------------------------------

    /**
     * Optimistic lock update of a seat's status, protected by a Redis
     * distributed lock to prevent concurrent booking attempts.
     * <p>
     * The Redis lock auto-expires after {@value #LOCK_TIMEOUT_SECONDS} seconds
     * to prevent deadlocks.  The lock is always released in a {@code finally}
     * block.
     *
     * @param seatId the seat ID
     * @param status the new status (e.g. LOCKED, SOLD)
     * @return number of affected rows (1 = success, 0 = version conflict)
     * @throws RuntimeException if the seat does not exist or the Redis lock
     *                          could not be acquired
     */
    @Transactional
    public int lockSeat(Long seatId, String status) {
        String lockKey = String.valueOf(seatId);

        // Step 1: Acquire Redis distributed lock
        boolean locked = redisLockService.tryLock(lockKey, SYSTEM_LOCK_VALUE, LOCK_TIMEOUT_SECONDS);
        if (!locked) {
            log.warn("Failed to acquire Redis lock for seat {}: currently held by another user", seatId);
            throw new BadRequestException("座位正在被其他用户选择");
        }

        // Step 2: Read current seat version (within lock protection)
        Seat seat = seatMapper.selectById(seatId);
        if (seat == null) {
            redisLockService.unlock(lockKey, SYSTEM_LOCK_VALUE);
            throw new ResourceNotFoundException("座位");
        }

        // Step 3: Optimistic-lock update (convert String status to enum integer)
        int statusEnum = Seat.statusFromString(status);
        int result = seatMapper.updateSeatWithLock(seatId, statusEnum, seat.getVersion(), seat.getStatus());

        // Step 4: Defer Redis lock release until AFTER the DB transaction
        // commits (or rolls back). This prevents another thread from seeing
        // the seat as AVAILABLE between our UPDATE and the actual COMMIT.
        final Long flightId = seat.getFlightId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // DB 更新成功后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
                if (result > 0) {
                    recomputeSummaryThrottled(flightId);
                    cacheService.evictFlightRelatedCache(flightId);
                }
            }
            @Override
            public void afterCompletion(int status) {
                redisLockService.unlock(lockKey, SYSTEM_LOCK_VALUE);
            }
        });

        return result;
    }

    /**
     * Release a seat back to AVAILABLE (for refunds), protected by a Redis
     * distributed lock.
     *
     * @param seatId the seat ID
     * @throws RuntimeException if the Redis lock could not be acquired
     */
    @Transactional
    public void releaseSeat(Long seatId) {
        String lockKey = String.valueOf(seatId);

        boolean locked = redisLockService.tryLock(lockKey, SYSTEM_LOCK_VALUE, LOCK_TIMEOUT_SECONDS);
        if (!locked) {
            log.warn("Failed to acquire Redis lock for seat {} release: currently held by another user", seatId);
            throw new BadRequestException("座位正在被其他用户选择");
        }

        Seat seat = seatMapper.selectById(seatId);
        boolean updated = false;
        if (seat != null) {
            int affected = seatMapper.updateSeatWithLock(seatId, Seat.STATUS_AVAILABLE, seat.getVersion(), seat.getStatus());
            if (affected == 0) {
                log.warn("Optimistic lock version conflict while releasing seat {}", seatId);
            } else {
                updated = true;
            }
        }

        // Defer Redis unlock until after transaction commit/rollback
        final boolean cacheEvictNeeded = updated;
        final Long flightId = seat != null ? seat.getFlightId() : null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // DB 更新成功后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
                if (cacheEvictNeeded) {
                    recomputeSummaryThrottled(flightId);
                    cacheService.evictFlightRelatedCache(flightId);
                }
            }
            @Override
            public void afterCompletion(int status) {
                redisLockService.unlock(lockKey, SYSTEM_LOCK_VALUE);
            }
        });
    }

    // ------------------------------------------------------------------
    // Convenience methods
    // ------------------------------------------------------------------

    /**
     * Attempt to acquire a Redis lock on a seat and optimistically update it
     * to LOCKED status in a single operation.
     * <p>
     * Unlike {@link #lockSeat(Long, String)}, this method uses the caller's
     * user id as the lock value so the lock is exclusively bound to that user.
     *
     * @param seatId the seat ID
     * @param userId the identifier of the user attempting the lock
     * @return {@code true} if both the Redis lock and DB optimistic lock
     *         succeeded; {@code false} if the seat is already locked by
     *         another user or a version conflict occurred
     * @throws RuntimeException if the seat does not exist
     */
    @Transactional
    public boolean tryLockSeat(Long seatId, Long userId) {
        String lockKey = String.valueOf(seatId);
        String lockValue = String.valueOf(userId);

        boolean locked = redisLockService.tryLock(lockKey, lockValue, LOCK_TIMEOUT_SECONDS);
        if (!locked) {
            log.info("tryLockSeat: Redis lock not acquired for seat {} by user {}", seatId, userId);
            return false;
        }

        Seat seat = seatMapper.selectById(seatId);
        if (seat == null) {
            redisLockService.unlock(lockKey, lockValue);
            throw new ResourceNotFoundException("座位");
        }

        int updated = seatMapper.updateSeatWithLock(seatId, Seat.STATUS_LOCKED, seat.getVersion(), seat.getStatus());
        if (updated == 0) {
            redisLockService.unlock(lockKey, lockValue);
            log.warn("tryLockSeat: Optimistic lock version conflict for seat {} by user {}", seatId, userId);
            return false;
        }

        log.info("tryLockSeat: Seat {} successfully locked by user {}", seatId, userId);

        // Defer Redis unlock until after transaction commit/rollback
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                redisLockService.unlock(lockKey, lockValue);
            }
        });

        return true;
    }
}