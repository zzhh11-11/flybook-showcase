package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.entity.MilesCompensationRecord;
import com.flight.entity.Order;
import com.flight.mapper.MilesCompensationRecordMapper;
import com.flight.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 退款里程扣减补偿定时任务。
 *
 * <p>每 5 分钟扫描 {@code miles_compensation_record} 表中 status=PENDING
 * 且 retry_count < 3 的记录，重新执行里程扣减。</p>
 *
 * <ul>
 *   <li>扣减成功：status 置为 SUCCESS</li>
 *   <li>扣减失败：retry_count + 1，更新 error_msg；retry_count 达到 3 后置为 FAILED</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MilesCompensationRunner {

    private final MilesCompensationRecordMapper compensationMapper;
    private final MemberService memberService;
    private final OrderMapper orderMapper;
    private final RedissonClient redissonClient;

    /** 最大重试次数，超过后标记为 FAILED。 */
    private static final int MAX_RETRY_COUNT = 3;

    /** 扫描间隔：5 分钟。 */
    private static final long SCAN_INTERVAL_MS = 300_000L;

    @Scheduled(fixedDelay = SCAN_INTERVAL_MS)
    public void retryPendingCompensations() {
        RLock lock = redissonClient.getLock("lock:miles:compensation");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running miles compensation, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("Miles compensation lock acquisition interrupted, skipping");
            return;
        }
        try {
            List<MilesCompensationRecord> pendingList = compensationMapper.selectList(
                    new LambdaQueryWrapper<MilesCompensationRecord>()
                            .eq(MilesCompensationRecord::getStatus, "PENDING")
                            .lt(MilesCompensationRecord::getRetryCount, MAX_RETRY_COUNT));

            if (pendingList.isEmpty()) {
                return;
            }

            log.info("Found {} pending miles compensation records, retrying", pendingList.size());

            int successCount = 0;
            int failCount = 0;
            for (MilesCompensationRecord record : pendingList) {
                try {
                    Order order = orderMapper.selectById(record.getOrderId());
                    String orderNo = order != null ? order.getOrderNo() : String.valueOf(record.getOrderId());
                    memberService.deductMiles(record.getUserId(), record.getMiles(), orderNo);
                    markSuccess(record);
                    successCount++;
                    log.info("Miles compensation retry succeeded: id={}, orderId={}, userId={}",
                            record.getId(), record.getOrderId(), record.getUserId());
                } catch (Exception e) {
                    failCount++;
                    int newRetryCount = record.getRetryCount() + 1;
                    String errorMsg = e.getMessage();
                    if (errorMsg != null && errorMsg.length() > 1000) {
                        errorMsg = errorMsg.substring(0, 1000);
                    }
                    String newStatus = newRetryCount >= MAX_RETRY_COUNT ? "FAILED" : "PENDING";
                    updateFailure(record, newRetryCount, errorMsg, newStatus);
                    log.error("Miles compensation retry failed: id={}, orderId={}, retryCount={}, newStatus={}",
                            record.getId(), record.getOrderId(), newRetryCount, newStatus, e);
                }
            }

            log.info("Miles compensation retry complete: {} succeeded, {} failed out of {}",
                    successCount, failCount, pendingList.size());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void markSuccess(MilesCompensationRecord record) {
        compensationMapper.update(null,
                new LambdaUpdateWrapper<MilesCompensationRecord>()
                        .eq(MilesCompensationRecord::getId, record.getId())
                        .set(MilesCompensationRecord::getStatus, "SUCCESS")
                        .set(MilesCompensationRecord::getUpdatedAt, LocalDateTime.now()));
    }

    private void updateFailure(MilesCompensationRecord record, int retryCount,
                                String errorMsg, String status) {
        compensationMapper.update(null,
                new LambdaUpdateWrapper<MilesCompensationRecord>()
                        .eq(MilesCompensationRecord::getId, record.getId())
                        .set(MilesCompensationRecord::getStatus, status)
                        .set(MilesCompensationRecord::getRetryCount, retryCount)
                        .set(MilesCompensationRecord::getErrorMsg, errorMsg)
                        .set(MilesCompensationRecord::getUpdatedAt, LocalDateTime.now()));
    }
}