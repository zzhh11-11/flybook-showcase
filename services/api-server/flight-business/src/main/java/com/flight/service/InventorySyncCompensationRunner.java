package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.entity.InventorySyncCompensation;
import com.flight.event.listener.InventorySyncListener;
import com.flight.mapper.InventorySyncCompensationMapper;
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
 * 库存同步补偿定时任务。
 *
 * <p>每 5 分钟扫描 {@code inventory_sync_compensation} 表中 status=PENDING
 * 且 retry_count < 3 的记录，重新执行库存同步。</p>
 *
 * <ul>
 *   <li>同步成功：status 置为 SUCCESS</li>
 *   <li>同步失败：retry_count + 1，更新 error_msg；retry_count 达到 3 后置为 FAILED</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InventorySyncCompensationRunner {

    private final InventorySyncCompensationMapper compensationMapper;
    private final InventorySyncListener inventorySyncListener;
    private final RedissonClient redissonClient;

    /** 最大重试次数，超过后标记为 FAILED。 */
    private static final int MAX_RETRY_COUNT = 3;

    /** 扫描间隔：5 分钟。 */
    private static final long SCAN_INTERVAL_MS = 300_000L;

    @Scheduled(fixedDelay = SCAN_INTERVAL_MS)
    public void retryPendingCompensations() {
        RLock lock = redissonClient.getLock("lock:inventory:compensation");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running inventory sync compensation, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("Inventory sync compensation lock acquisition interrupted, skipping");
            return;
        }
        try {
            List<InventorySyncCompensation> pendingList = compensationMapper.selectList(
                    new LambdaQueryWrapper<InventorySyncCompensation>()
                            .eq(InventorySyncCompensation::getStatus, "PENDING")
                            .lt(InventorySyncCompensation::getRetryCount, MAX_RETRY_COUNT));

            if (pendingList.isEmpty()) {
                return;
            }

            log.info("Found {} pending inventory sync compensations, retrying", pendingList.size());

            int successCount = 0;
            int failCount = 0;
            for (InventorySyncCompensation record : pendingList) {
                try {
                    inventorySyncListener.syncInventory(record.getFlightId());
                    markSuccess(record);
                    successCount++;
                    log.info("Compensation retry succeeded: id={}, orderId={}, flightId={}",
                            record.getId(), record.getOrderId(), record.getFlightId());
                } catch (Exception e) {
                    failCount++;
                    int newRetryCount = record.getRetryCount() + 1;
                    String errorMsg = e.getMessage();
                    if (errorMsg != null && errorMsg.length() > 1000) {
                        errorMsg = errorMsg.substring(0, 1000);
                    }
                    String newStatus = newRetryCount >= MAX_RETRY_COUNT ? "FAILED" : "PENDING";
                    updateFailure(record, newRetryCount, errorMsg, newStatus);
                    log.error("Compensation retry failed: id={}, orderId={}, retryCount={}, newStatus={}",
                            record.getId(), record.getOrderId(), newRetryCount, newStatus, e);
                }
            }

            log.info("Compensation retry complete: {} succeeded, {} failed out of {}",
                    successCount, failCount, pendingList.size());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void markSuccess(InventorySyncCompensation record) {
        compensationMapper.update(null,
                new LambdaUpdateWrapper<InventorySyncCompensation>()
                        .eq(InventorySyncCompensation::getId, record.getId())
                        .set(InventorySyncCompensation::getStatus, "SUCCESS")
                        .set(InventorySyncCompensation::getUpdatedAt, LocalDateTime.now()));
    }

    private void updateFailure(InventorySyncCompensation record, int retryCount,
                                String errorMsg, String status) {
        compensationMapper.update(null,
                new LambdaUpdateWrapper<InventorySyncCompensation>()
                        .eq(InventorySyncCompensation::getId, record.getId())
                        .set(InventorySyncCompensation::getStatus, status)
                        .set(InventorySyncCompensation::getRetryCount, retryCount)
                        .set(InventorySyncCompensation::getErrorMsg, errorMsg)
                        .set(InventorySyncCompensation::getUpdatedAt, LocalDateTime.now()));
    }
}