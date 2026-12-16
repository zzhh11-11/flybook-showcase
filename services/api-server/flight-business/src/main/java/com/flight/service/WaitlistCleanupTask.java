package com.flight.service;

import com.flight.entity.WaitingQueue;
import com.flight.mapper.WaitingQueueMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 候补队列过期记录清理任务。
 *
 * <p>每分钟扫描 status='NOTIFIED' 且 expire_at 小于当前时间的候补记录，
 * 释放预留座位（reserved_seat_id）、置为 EXPIRED 并对涉及的 flight_id 去重后
 * 触发 notifyNext 通知下一位候补用户。</p>
 *
 * <p>cron 表达式由 application.yml 中 {@code waitlist.cleanup-cron} 配置项控制。</p>
 *
 * <p>事务策略：本方法不标注 {@code @Transactional}，每条 {@code updateById} 走
 * MyBatis-Plus 默认自动提交；{@link WaitingService#notifyNext} 自带 {@code @Transactional}
 * 独立执行，避免长事务与 FOR UPDATE 锁升级。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitlistCleanupTask {

    private final WaitingQueueMapper waitingQueueMapper;
    private final WaitingService waitingService;
    private final SeatService seatService;

    /**
     * 定时清理过期的 NOTIFIED 记录。
     *
     * <p>cron 通过 {@code ${waitlist.cleanup-cron}} 占位符从配置读取
     * （{@code @Scheduled} 的 cron 属性必须为编译期常量，故使用占位符而非 SpEL）。</p>
     */
    @Scheduled(cron = "${waitlist.cleanup-cron}")
    public void cleanupExpiredNotified() {
        List<WaitingQueue> expired = waitingQueueMapper.selectExpiredNotified();
        if (expired.isEmpty()) {
            return;
        }
        log.info("Waitlist cleanup: found {} expired NOTIFIED records", expired.size());

        // 收集去重的 flight_id，后续按航班触发通知下一位
        Set<Long> flightIds = new LinkedHashSet<>();
        for (WaitingQueue q : expired) {
            // 释放候补用户预留的座位（若有），让其他候补用户能再次锁定
            if (q.getReservedSeatId() != null) {
                try {
                    seatService.releaseSeat(q.getReservedSeatId());
                    log.info("Waitlist cleanup: released reserved seat {} for expired queue {}",
                            q.getReservedSeatId(), q.getId());
                } catch (Exception e) {
                    log.warn("Waitlist cleanup: failed to release reserved seat {} for queue {}: {}",
                            q.getReservedSeatId(), q.getId(), e.getMessage());
                }
                q.setReservedSeatId(null);
            }
            // 置为 EXPIRED
            q.setStatus("EXPIRED");
            waitingQueueMapper.updateById(q);
            if (q.getFlightId() != null) {
                flightIds.add(q.getFlightId());
            }
        }
        log.info("Waitlist cleanup: marked {} records as EXPIRED, will notify {} flights",
                expired.size(), flightIds.size());

        // 对每个涉及航班通知下一位候补；notifyNext 自带 @Transactional 独立事务
        for (Long flightId : flightIds) {
            try {
                waitingService.notifyNext(flightId);
                log.info("Waitlist cleanup: notified next waitlist for flightId={}", flightId);
            } catch (Exception e) {
                log.warn("Waitlist cleanup: failed to notify next for flightId={}: {}",
                        flightId, e.getMessage());
            }
        }
    }
}