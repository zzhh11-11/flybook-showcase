package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.config.WaitlistProperties;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.entity.FlightSeatSummary;
import com.flight.entity.Seat;
import com.flight.entity.WaitingQueue;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.SeatMapper;
import com.flight.mapper.WaitingQueueMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 候补队列服务（V8.0 合并版）。
 * <p>
 * 原 V1 版 WaitingService 与 V8.0 增强版 WaitlistService 已合并为单一 Service，
 * 用户自定义通知确认窗口持久化到 waiting_queue.notify_timeout_minutes 字段，
 * 不再依赖进程内 ConcurrentHashMap。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class WaitingService {

    private final WaitingQueueMapper waitingQueueMapper;
    private final FlightMapper flightMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final SeatMapper seatMapper;
    private final AirportMapper airportMapper;
    private final SeatService seatService;
    private final WaitlistProperties waitlistProperties;
    private final PushService pushService;
    private final NotificationService notificationService;

    /** 合法超时选项：15 分钟 */
    /** 候补记录展示窗口天数（含已过期记录）。 */
    private static final int WAITLIST_DISPLAY_WINDOW_DAYS = 7;
    private static final int TIMEOUT_OPTION_15 = 15;
    /** 合法超时选项：30 分钟 */
    private static final int TIMEOUT_OPTION_30 = 30;
    /** 合法超时选项：60 分钟 */
    private static final int TIMEOUT_OPTION_60 = 60;

    /** 机场 ID 转三字码；机场不存在或 ID 为空时返回空串。 */
    private static String resolveAirportCode(Map<Long, String> airportCodeMap, Long airportId) {
        return airportId != null ? airportCodeMap.getOrDefault(airportId, "") : "";
    }

    public WaitingQueue joinQueue(Long flightId, Long userId, Long cabinClassId) {
        Flight flight = flightMapper.selectById(flightId);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        // 队列容量校验：仅统计 WAITING 状态，避免历史 EXPIRED/BOOKED 记录占用配额
        Long waitingCount = waitingQueueMapper.selectCount(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId)
                        .eq(WaitingQueue::getStatus, "WAITING"));
        if (waitingCount != null && waitingCount >= waitlistProperties.getMaxQueueSize()) {
            throw new BadRequestException("候补队列已满");
        }

        // Check if already in queue for this flight
        Long existing = waitingQueueMapper.selectCount(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId)
                        .eq(WaitingQueue::getUserId, userId)
                        .eq(WaitingQueue::getStatus, "WAITING"));
        if (existing != null && existing > 0) {
            throw new BadRequestException("您已在该航班的候补队列中");
        }

        // Get current max position
        Long maxPos = waitingQueueMapper.selectCount(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId));
        int position = (maxPos != null ? maxPos.intValue() : 0) + 1;

        WaitingQueue wq = new WaitingQueue();
        wq.setFlightId(flightId);
        wq.setUserId(userId);
        wq.setCabinClassId(cabinClassId);
        wq.setStatus("WAITING");
        wq.setPosition(position);
        wq.setCreatedAt(LocalDateTime.now());
        waitingQueueMapper.insert(wq);
        return wq;
    }

    public List<WaitingQueue> myQueue(Long userId) {
        return waitingQueueMapper.selectList(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getUserId, userId)
                        .orderByDesc(WaitingQueue::getCreatedAt));
    }

    public WaitingQueue myStatus(Long userId, Long flightId) {
        // 查询条件扩展为 WAITING + NOTIFIED，按 id DESC 取最新一条
        // （NOTIFIED 记录包含 reservedSeatId，前端用于隐藏售罄 Alert + 座位图高亮）
        WaitingQueue wq = waitingQueueMapper.selectOne(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getUserId, userId)
                        .eq(WaitingQueue::getFlightId, flightId)
                        .in(WaitingQueue::getStatus, List.of("WAITING", "NOTIFIED"))
                        .orderByDesc(WaitingQueue::getId)
                        .last("LIMIT 1"));
        // 补充预留座位号（实体无此数据库字段，需从 seat 表查询）
        if (wq != null && wq.getReservedSeatId() != null) {
            Seat reservedSeat = seatMapper.selectById(wq.getReservedSeatId());
            if (reservedSeat != null) {
                wq.setReservedSeatNo(reservedSeat.getSeatNo());
            }
        }
        return wq;
    }

    @Transactional
    public void cancelQueue(Long queueId, Long userId) {
        WaitingQueue wq = waitingQueueMapper.selectById(queueId);
        if (wq == null || !wq.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("候补记录");
        }
        if (!"WAITING".equals(wq.getStatus())) {
            throw new BadRequestException("当前状态不允许取消");
        }
        wq.setStatus("EXPIRED");
        waitingQueueMapper.updateById(wq);

        // 取消后通知下一位候补用户；通过 afterCommit 回调避免事务内调用导致 FOR UPDATE 锁升级
        Long flightId = wq.getFlightId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyNext(flightId);
                }
            });
        } else {
            // 无事务上下文（如单元测试直接调用）时退化为直接调用
            notifyNext(flightId);
        }
    }

    /**
     * Expire any NOTIFIED reservation pointing at one of {@code seatIds}.
     *
     * <p>An admin seat operation (single/batch set-status, reset) can free or reassign a
     * seat that a waitlist entry currently reserves. Without this reconciliation the entry
     * stayed NOTIFIED and still claimed the seat while it was actually back on sale, so the
     * waitlist and the seat state disagreed. Marking those entries EXPIRED keeps them
     * consistent.</p>
     *
     * @return number of waitlist entries expired
     */
    @Transactional
    public int expireReservationsForSeats(Collection<Long> seatIds) {
        if (seatIds == null || seatIds.isEmpty()) {
            return 0;
        }
        List<WaitingQueue> reserved = waitingQueueMapper.selectList(
                new LambdaQueryWrapper<WaitingQueue>()
                        .in(WaitingQueue::getReservedSeatId, seatIds)
                        .eq(WaitingQueue::getStatus, "NOTIFIED"));
        return expireReserved(reserved);
    }

    /** Expire all NOTIFIED reservations for a flight (used when its seats are bulk-reset). */
    @Transactional
    public int expireReservationsForFlight(Long flightId) {
        if (flightId == null) {
            return 0;
        }
        List<WaitingQueue> reserved = waitingQueueMapper.selectList(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId)
                        .eq(WaitingQueue::getStatus, "NOTIFIED")
                        .isNotNull(WaitingQueue::getReservedSeatId));
        return expireReserved(reserved);
    }

    private int expireReserved(List<WaitingQueue> reserved) {
        int n = 0;
        for (WaitingQueue wq : reserved) {
            // Explicit UpdateWrapper: MyBatis-Plus skips null fields on updateById, so
            // reserved_seat_id must be cleared here explicitly.
            n += waitingQueueMapper.update(null, new LambdaUpdateWrapper<WaitingQueue>()
                    .eq(WaitingQueue::getId, wq.getId())
                    .set(WaitingQueue::getStatus, "EXPIRED")
                    .set(WaitingQueue::getReservedSeatId, null));
        }
        if (n > 0) {
            log.info("Waitlist reservations expired after admin seat change: {}", n);
        }
        return n;
    }

    /**
     * Called when a seat is released (refund/cancel). Notify the next person in queue.
     *
     * Uses SELECT ... FOR UPDATE to lock the row, preventing concurrent
     * notifyNext calls from selecting and notifying the same waiting entry.
     * 通知确认窗口从被通知记录的 notify_timeout_minutes 字段读取，
     * 不再硬编码 30 分钟。
     *
     * <p><b>事务传播策略（Task 6.1 修复）：</b>使用 {@code REQUIRES_NEW} 在独立事务中执行，
     * FOR UPDATE 行锁仅在 notifyNext 事务内持有，方法返回即提交释放，不再随外层
     * changeOrder / forceCancelOrder 长事务持有至外层提交。调用方须通过 afterCommit 回调
     * 调用本方法，确保座位释放等写入已提交可见，避免 REQUIRES_NEW 新事务读不到未提交座位。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyNext(Long flightId) {
        // SELECT ... FOR UPDATE locks the row so concurrent calls are serialized
        WaitingQueue next = waitingQueueMapper.selectOne(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId)
                        .eq(WaitingQueue::getStatus, "WAITING")
                        .orderByAsc(WaitingQueue::getPosition)
                        .last("LIMIT 1 FOR UPDATE"));
        if (next == null) {
            return;
        }

        // 座位预留锁定：从该航班下选一个 AVAILABLE 座位作为候补用户专属预留，
        // 防止其他用户在候补用户下单之前抢走座位。
        // 锁定失败或无 AVAILABLE 座位时，整个事务回滚，候补记录保持 WAITING。
        Seat reservedSeat = seatMapper.selectOne(
                new LambdaQueryWrapper<Seat>()
                        .eq(Seat::getFlightId, flightId)
                        .eq(Seat::getStatus, Seat.STATUS_AVAILABLE)
                        .orderByAsc(Seat::getId)
                        .last("LIMIT 1"));
        if (reservedSeat == null) {
            log.warn("notifyNext: no AVAILABLE seat for flightId={}", flightId);
            return;
        }

        try {
            seatService.lockSeat(reservedSeat.getId(), "LOCKED");
        } catch (Exception e) {
            log.warn("notifyNext: failed to lock seat {} for waitlist (flightId={}): {}",
                    reservedSeat.getId(), flightId, e.getMessage());
            // 抛出异常使事务回滚，候补记录保持 WAITING（下次触发会重试）
            throw e;
        }

        LocalDateTime now = LocalDateTime.now();
        int timeoutMinutes = next.getNotifyTimeoutMinutes() != null
                ? next.getNotifyTimeoutMinutes()
                : waitlistProperties.getDefaultTimeoutMinutes();
        next.setStatus("NOTIFIED");
        next.setNotifiedAt(now);
        next.setExpireAt(now.plusMinutes(timeoutMinutes));
        next.setReservedSeatId(reservedSeat.getId());
        waitingQueueMapper.updateById(next);

        // 触发用户感知通知（站内信 + Web Push），失败不阻塞主流程
        try {
            Flight flight = flightMapper.selectById(flightId);
            String flightNo = flight != null ? flight.getFlightNo() : String.valueOf(flightId);
            String title = "候补通知 - " + flightNo;
            String content = "您候补的航班 " + flightNo + " 已有空位，已为您预留座位 "
                    + reservedSeat.getSeatNo() + "，请在 " + timeoutMinutes
                    + " 分钟内完成下单，否则候补将自动失效。";
            notificationService.sendSystemNotification(next.getUserId(), title, content);
            final String pushTitle = title;
            final String pushBody = "您候补的航班 " + flightNo + " 已有空位，已为您预留座位 "
                    + reservedSeat.getSeatNo() + "，请在 " + timeoutMinutes + " 分钟内完成下单。";
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        pushService.sendPush(next.getUserId(), pushTitle, pushBody);
                    } catch (Exception e) {
                        log.warn("Failed to send push to user {} for waitlist: {}",
                                next.getUserId(), e.getMessage());
                    }
                }
            });
        } catch (Exception e) {
            log.warn("Failed to notify user {} for waitlist notification: {}",
                    next.getUserId(), e.getMessage());
        }
    }

    /**
     * Check if a notified user's window is still valid.
     */
    public boolean verifyNotification(Long queueId, Long userId) {
        WaitingQueue wq = waitingQueueMapper.selectById(queueId);
        if (wq == null || !wq.getUserId().equals(userId)) {
            return false;
        }
        return "NOTIFIED".equals(wq.getStatus())
                && wq.getExpireAt() != null
                && LocalDateTime.now().isBefore(wq.getExpireAt());
    }

    public void markBooked(Long queueId) {
        WaitingQueue wq = waitingQueueMapper.selectById(queueId);
        if (wq != null) {
            wq.setStatus("BOOKED");
            waitingQueueMapper.updateById(wq);
        }
    }

    // ──────────────────────── V8.0 Enhanced Methods ────────────────────────

    /**
     * 批量查询用户全部候补记录（WAITING / NOTIFIED），并补充航班信息、
     * 前方等待人数、预估等待时长、剩余确认秒数等展示字段。
     */
    public List<Map<String, Object>> getAllWaitlistStatus(Long userId) {
        // Get all user's queue entries (WAITING and NOTIFIED), 近 7 天 EXPIRED 也返回供 UI 重新加入
        LocalDateTime sevenDaysAgo = LocalDateTime.now().minusDays(WAITLIST_DISPLAY_WINDOW_DAYS);
        List<WaitingQueue> allEntries = waitingQueueMapper.selectList(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getUserId, userId)
                        .and(w -> w
                                .in(WaitingQueue::getStatus, List.of("WAITING", "NOTIFIED"))
                                .or()
                                .nested(n -> n
                                        .in(WaitingQueue::getStatus, List.of("EXPIRED", "BOOKED"))
                                        .ge(WaitingQueue::getCreatedAt, sevenDaysAgo)))
                        .orderByDesc(WaitingQueue::getCreatedAt));

        if (allEntries.isEmpty()) {
            return Collections.emptyList();
        }

        // Batch-fetch flight info
        Set<Long> flightIds = new HashSet<>();
        for (WaitingQueue wq : allEntries) {
            flightIds.add(wq.getFlightId());
        }
        List<Flight> flights = flightMapper.selectBatchIds(flightIds);
        Map<Long, Flight> flightMap = new HashMap<>();
        for (Flight f : flights) {
            flightMap.put(f.getId(), f);
        }

        // 收集所有机场 ID，构建 airportId → 三字码 Map（应用层内存 Map，避免 DB JOIN）
        Set<Long> airportIds = new HashSet<>();
        for (Flight f : flightMap.values()) {
            if (f.getDepartureAirportId() != null) {
                airportIds.add(f.getDepartureAirportId());
            }
            if (f.getArrivalAirportId() != null) {
                airportIds.add(f.getArrivalAirportId());
            }
        }
        Map<Long, String> airportCodeMap = new HashMap<>();
        if (!airportIds.isEmpty()) {
            List<Airport> airports = airportMapper.selectBatchIds(airportIds);
            for (Airport a : airports) {
                airportCodeMap.put(a.getId(), a.getCode());
            }
        }

        // Batch-fetch available seats per flight from flight_seat_summary (project hard constraint:
        // seat availability MUST come from pre-aggregated table, not seat detail table).
        // Aggregates across all cabin classes (e.g. economy + business + first).
        Map<Long, Integer> flightIdToAvailableSeats = new HashMap<>();
        if (!flightIds.isEmpty()) {
            List<FlightSeatSummary> summaries = flightSeatSummaryMapper.selectByFlightIds(flightIds);
            Set<Long> seenFlightIds = new HashSet<>();
            for (FlightSeatSummary s : summaries) {
                if (s.getAvailableSeats() == null) {
                    continue;
                }
                flightIdToAvailableSeats.merge(s.getFlightId(), s.getAvailableSeats(), Integer::sum);
                seenFlightIds.add(s.getFlightId());
            }
            // Log flights without seat_summary records (defensive — should not happen for active flights)
            for (Long fid : flightIds) {
                if (!seenFlightIds.contains(fid)) {
                    log.warn("Flight seat summary not found for flightId={}", fid);
                }
            }
        }

        // Batch-fetch reserved seat_no for NOTIFIED entries (let frontend display
        // "已预留座位 X"). Avoids N+1 query by collecting all reserved_seat_id first.
        Set<Long> reservedSeatIds = new HashSet<>();
        for (WaitingQueue wq : allEntries) {
            if (wq.getReservedSeatId() != null) {
                reservedSeatIds.add(wq.getReservedSeatId());
            }
        }
        Map<Long, String> seatIdToSeatNo = new HashMap<>();
        if (!reservedSeatIds.isEmpty()) {
            List<Seat> reservedSeats = seatMapper.selectBatchIds(reservedSeatIds);
            for (Seat s : reservedSeats) {
                seatIdToSeatNo.put(s.getId(), s.getSeatNo());
            }
        }

        // For each entry, compute waiting count ahead
        List<Map<String, Object>> result = new ArrayList<>();

        for (WaitingQueue wq : allEntries) {
            Flight flight = flightMap.get(wq.getFlightId());
            if (flight == null) {
                continue;
            }

            // People ahead = all WAITING entries with lower position
            int aheadCount;
            int estimatedWaitHours;
            if ("EXPIRED".equals(wq.getStatus()) || "BOOKED".equals(wq.getStatus())) {
                aheadCount = 0;
                estimatedWaitHours = 0;
            } else {
                Long strictlyBefore = waitingQueueMapper.selectCount(
                        new LambdaQueryWrapper<WaitingQueue>()
                                .eq(WaitingQueue::getFlightId, wq.getFlightId())
                                .eq(WaitingQueue::getStatus, "WAITING")
                                .lt(WaitingQueue::getPosition, wq.getPosition()));

                aheadCount = strictlyBefore != null ? strictlyBefore.intValue() : 0;

                // Estimated wait time (rough: 1 seat released per hour on average)
                estimatedWaitHours = aheadCount > 0 ? Math.max(1, aheadCount) : 0;
            }

            int timeoutMinutes = wq.getNotifyTimeoutMinutes() != null
                    ? wq.getNotifyTimeoutMinutes()
                    : waitlistProperties.getDefaultTimeoutMinutes();

            // Build status map
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("queueId", wq.getId());
            // 机场三字码兜底：机场不存在时返回空串，避免前端拿到 null
            entry.put("flightId", wq.getFlightId());
            entry.put("flightNo", flight.getFlightNo());
            entry.put("departureAirport", resolveAirportCode(airportCodeMap, flight.getDepartureAirportId()));
            entry.put("arrivalAirport", resolveAirportCode(airportCodeMap, flight.getArrivalAirportId()));
            entry.put("departureTime", flight.getDepartureTime() != null ? flight.getDepartureTime().toString() : null);
            entry.put("status", wq.getStatus());
            entry.put("position", wq.getPosition());
            entry.put("waitingAhead", aheadCount);
            entry.put("estimatedWaitHours", estimatedWaitHours);
            entry.put("timeoutMinutes", timeoutMinutes);
            entry.put("cabinClassId", wq.getCabinClassId());
            entry.put("createdAt", wq.getCreatedAt() != null ? wq.getCreatedAt().toString() : null);
            entry.put("notifiedAt", wq.getNotifiedAt() != null ? wq.getNotifiedAt().toString() : null);
            entry.put("expireAt", wq.getExpireAt() != null ? wq.getExpireAt().toString() : null);
            // Available seats aggregated across all cabin classes (from flight_seat_summary)
            // Default 0 if flight has no seat_summary record (defensive — treated as sold out by frontend)
            entry.put("availableSeats", flightIdToAvailableSeats.getOrDefault(flight.getId(), 0));
            // Reserved seat info (only for NOTIFIED entries with reserved_seat_id)
            // Let frontend show "已预留座位 X" tag
            entry.put("reservedSeatId", wq.getReservedSeatId());
            entry.put("reservedSeatNo", wq.getReservedSeatId() != null ? seatIdToSeatNo.get(wq.getReservedSeatId()) : null);

            // If NOTIFIED, compute remaining seconds
            if ("NOTIFIED".equals(wq.getStatus()) && wq.getExpireAt() != null) {
                long remainingSeconds = Duration.between(LocalDateTime.now(), wq.getExpireAt()).getSeconds();
                entry.put("remainingSeconds", Math.max(0, remainingSeconds));
            }

            result.add(entry);
        }

        return result;
    }

    /**
     * 更新指定候补记录的通知确认窗口（分钟），持久化到 notify_timeout_minutes 字段。
     * 合法取值：15、30、60。仅 WAITING / NOTIFIED 状态可修改。
     *
     * @param queueId        候补记录 ID
     * @param userId         归属用户 ID（权限校验）
     * @param timeoutMinutes 新超时分钟数（15 / 30 / 60）
     * @return 更新后的超时分钟数
     */
    public int updateTimeout(Long queueId, Long userId, Integer timeoutMinutes) {
        if (timeoutMinutes == null
                || (timeoutMinutes != TIMEOUT_OPTION_15
                && timeoutMinutes != TIMEOUT_OPTION_30
                && timeoutMinutes != TIMEOUT_OPTION_60)) {
            throw new BadRequestException("超时时间仅支持 15、30 或 60 分钟");
        }

        WaitingQueue wq = waitingQueueMapper.selectById(queueId);
        if (wq == null || !wq.getUserId().equals(userId)) {
            throw new ResourceNotFoundException("候补记录");
        }

        // 持久化超时配置；SQL 仅在状态为 WAITING/NOTIFIED 时生效
        int rows = waitingQueueMapper.updateNotifyTimeoutMinutes(queueId, userId, timeoutMinutes);
        if (rows == 0) {
            throw new BadRequestException("仅等待中或已通知的候补记录可以修改超时时间");
        }

        // 若已通知，按新窗口重新计算 expireAt，保证后续 verifyNotification 判定一致
        if ("NOTIFIED".equals(wq.getStatus()) && wq.getNotifiedAt() != null) {
            wq.setNotifyTimeoutMinutes(timeoutMinutes);
            wq.setExpireAt(wq.getNotifiedAt().plusMinutes(timeoutMinutes));
            waitingQueueMapper.updateById(wq);
        }

        return timeoutMinutes;
    }

    /**
     * 读取指定候补记录的通知确认窗口（分钟）。
     * 未显式设置时返回默认值 30 分钟。
     */
    public int getTimeoutMinutes(Long queueId) {
        WaitingQueue wq = waitingQueueMapper.selectById(queueId);
        if (wq == null || wq.getNotifyTimeoutMinutes() == null) {
            return waitlistProperties.getDefaultTimeoutMinutes();
        }
        return wq.getNotifyTimeoutMinutes();
    }
}