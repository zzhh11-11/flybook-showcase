package com.flight.event.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.FlightInventorySegment;
import com.flight.entity.InventorySyncCompensation;
import com.flight.event.InventorySyncEvent;
import com.flight.mapper.FlightInventorySegmentMapper;
import com.flight.mapper.InventorySyncCompensationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存同步事件监听器。
 *
 * <p>支付成功后异步消费 {@link InventorySyncEvent}，确保 Redis 库存与 DB
 * 已售座位数一致（以 DB {@code flight_inventory_segments.available_seats} 为准）。</p>
 *
 * <h3>同步逻辑</h3>
 * <ol>
 *   <li>查询 DB 中该航班所有库存段（FRONT/BACK）的 available_seats</li>
 *   <li>查询 Redis 对应段的余票值</li>
 *   <li>不一致则将 Redis 修正为 DB 值（以 DB 为准）</li>
 * </ol>
 *
 * <h3>容错</h3>
 * <p>异步处理（{@code @Async}）不阻塞支付成功响应。若同步失败，写入
 * {@code inventory_sync_compensation} 补偿表，由 {@code InventorySyncCompensationRunner}
 * 定时重试。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InventorySyncListener {

    private final FlightInventorySegmentMapper segmentMapper;
    private final StringRedisTemplate redisTemplate;
    private final InventorySyncCompensationMapper compensationMapper;

    /** Redis 库存 key 前缀，与 {@code InventoryService} 保持一致。 */
    private static final String REDIS_INVENTORY_KEY = "inv:seg:";

    /**
     * Redis 库存 key TTL（天），与 {@code InventoryService} 共用配置项。
     * <=0 表示不设 TTL（旧行为）。默认 45 天（航班 key 最长生命周期约 25 天 + 余量）。
     */
    @Value("${flight.inventory.redis-key-ttl-days:45}")
    private long redisKeyTtlDays;

    @Async("eventExecutor")
    @EventListener
    public void onInventorySync(InventorySyncEvent event) {
        log.info("InventorySyncEvent received: orderId={}, flightId={}, seatId={}",
                event.getOrderId(), event.getFlightId(), event.getSeatId());
        try {
            syncInventory(event.getFlightId());
            log.info("Inventory synced for flightId={}", event.getFlightId());
        } catch (Exception e) {
            log.error("Inventory sync failed for orderId={}, flightId={}",
                    event.getOrderId(), event.getFlightId(), e);
            saveCompensation(event, e);
        }
    }

    /**
     * 同步指定航班的 Redis 库存与 DB 库存段表。
     *
     * <p>遍历该航班所有库存段（按 cabin_class_id + segment_no 维度），
     * 若 Redis 值与 DB available_seats 不一致，以 DB 为准修正 Redis。</p>
     *
     * <p>公开方法，供 {@code InventorySyncCompensationRunner} 重试时调用。</p>
     *
     * <p>修正写入会刷新 key 的 TTL，避免将已带 TTL 的 key 重置为永久。</p>
     */
    public void syncInventory(Long flightId) {
        List<FlightInventorySegment> segments = segmentMapper.selectList(
                new LambdaQueryWrapper<FlightInventorySegment>()
                        .eq(FlightInventorySegment::getFlightId, flightId));

        if (segments.isEmpty()) {
            log.warn("No inventory segments found for flightId={}, skip sync", flightId);
            return;
        }

        int corrected = 0;
        for (FlightInventorySegment segment : segments) {
            String redisKey = REDIS_INVENTORY_KEY + flightId + ":"
                    + segment.getCabinClassId() + ":" + segment.getSegmentNo();
            String redisValue = redisTemplate.opsForValue().get(redisKey);
            String dbValue = String.valueOf(segment.getAvailableSeats());

            if (!dbValue.equals(redisValue)) {
                if (redisKeyTtlDays > 0) {
                    redisTemplate.opsForValue().set(redisKey, dbValue, Duration.ofDays(redisKeyTtlDays));
                } else {
                    redisTemplate.opsForValue().set(redisKey, dbValue);
                }
                corrected++;
                log.warn("Inventory corrected: key={}, redisValue={}, dbValue={}",
                        redisKey, redisValue, dbValue);
            }
        }
        log.info("Inventory sync complete: flightId={}, segments={}, corrected={}",
                flightId, segments.size(), corrected);
    }

    /**
     * 写入补偿记录，由定时任务重试。
     */
    private void saveCompensation(InventorySyncEvent event, Exception e) {
        try {
            InventorySyncCompensation compensation = new InventorySyncCompensation();
            compensation.setOrderId(event.getOrderId());
            compensation.setFlightId(event.getFlightId());
            compensation.setSeatId(event.getSeatId());
            compensation.setStatus("PENDING");
            compensation.setRetryCount(0);
            String errorMsg = e.getMessage();
            if (errorMsg != null && errorMsg.length() > 1000) {
                errorMsg = errorMsg.substring(0, 1000);
            }
            compensation.setErrorMsg(errorMsg);
            LocalDateTime now = LocalDateTime.now();
            compensation.setCreatedAt(now);
            compensation.setUpdatedAt(now);
            compensationMapper.insert(compensation);
            log.info("Compensation record saved: orderId={}, flightId={}",
                    event.getOrderId(), event.getFlightId());
        } catch (Exception ex) {
            log.error("Failed to save compensation record: orderId={}", event.getOrderId(), ex);
        }
    }
}