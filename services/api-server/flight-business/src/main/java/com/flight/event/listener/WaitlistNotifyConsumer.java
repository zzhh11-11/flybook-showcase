package com.flight.event.listener;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flight.entity.WaitingQueue;
import com.flight.mapper.WaitingQueueMapper;
import com.flight.service.WaitingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 候补通知消费者：消费 {@code waitlist.notify.queue} 消息，调用
 * {@link WaitingService#notifyNext(Long)} 通知候补队列中的下一位用户。
 *
 * <h3>消息来源（双路径冗余）</h3>
 * <ul>
 *   <li>直接路径：{@link OrderEventListener#handleRefundCompleted} 通过 RabbitTemplate 直接发送</li>
 *   <li>Outbox 路径：退票事务中写入 outbox_events(WAITLIST_NOTIFY)，由 OutboxPublisher 投递</li>
 * </ul>
 * 两条路径产生的消息均进入同一队列，消费端通过幂等性检查去重。
 *
 * <h3>幂等性</h3>
 * 使用 Redis SET NX，key 为 {@code waitlist:notified:{flightId}}，TTL 5 分钟。
 * 同一 flightId 在 5 分钟滑动窗口内仅处理一次，避免 MQ 重复投递或双路径冗余
 * 导致同一航班被重复通知（每次 notifyNext 都会消费一位候补用户，重复调用
 * 会导致多位用户被通知但实际只有一个空座）。
 *
 * <h3>幂等 key 残留修复</h3>
 * {@code reserve-seat-for-waitlist} 引入"notifyNext 先查 AVAILABLE 座位"逻辑后，
 * 若消息在退票事务提交前被消费，notifyNext 查不到未提交的座位变更会静默 return
 * （不抛异常），但幂等 key 已提前设置，会阻塞后续 Outbox 路径的有效通知。
 * 修复：notifyNext 调用后查询 {@code waiting_queue} 是否有 NOTIFIED 记录的
 * {@code notified_at} 在最近 {@value #NOTIFIED_CHECK_WINDOW_SECONDS} 秒内，
 * 若无则删除幂等 key 允许重试。
 *
 * <h3>V1 兜底</h3>
 * {@link OrderEventListener#handleRefundCompleted} 中的同步 notifyNext 调用保留，
 * 即使 MQ 链路完全不可用，候补用户仍能被通知。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WaitlistNotifyConsumer {

    private final WaitingService waitingService;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;
    private final WaitingQueueMapper waitingQueueMapper;

    /** 幂等去重窗口（分钟）：同一 flightId 在此窗口内仅处理一次 */
    private static final long IDEMPOTENCY_WINDOW_MINUTES = 5;
    /** Redis key 前缀 */
    private static final String IDEMPOTENCY_KEY_PREFIX = "waitlist:notified:";
    /** Redis key TTL：与去重窗口一致 */
    private static final Duration IDEMPOTENCY_TTL = Duration.ofMinutes(IDEMPOTENCY_WINDOW_MINUTES);
    /** 判断 notifyNext 是否实际通知的时间窗口（秒）：检查此窗口内是否有 NOTIFIED 记录 */
    private static final long NOTIFIED_CHECK_WINDOW_SECONDS = 10;

    /**
     * 处理候补通知消息。
     *
     * <p>消息体格式：JSON {@code {"flightId": <id>}}。
     * Outbox 路径可能将 JSON 字符串二次编码，因此解析时需兼容两种格式。
     *
     * @param message RabbitMQ 原始消息
     */
    @RabbitListener(queues = "waitlist.notify.queue")
    public void onWaitlistNotify(Message message) {
        String correlationId = message.getMessageProperties().getCorrelationId();

        // 1. 解析消息体，提取 flightId
        Long flightId = extractFlightId(message);
        if (flightId == null) {
            log.error("MQ: WaitlistNotify failed to parse flightId, correlationId={}, dropping message",
                    correlationId);
            // 毒消息直接丢弃，不重试
            return;
        }

        log.info("MQ: WaitlistNotify consumer flightId={}, correlationId={}", flightId, correlationId);

        // 2. 幂等性检查：5 分钟滑动窗口内同一 flightId 仅处理一次
        //    使用 Redis SET NX，key = waitlist:notified:{flightId}，TTL 5 分钟
        String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + flightId;
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(idempotencyKey, "1", IDEMPOTENCY_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            log.info("MQ: WaitlistNotify duplicate ignored, flightId={}, key={}", flightId, idempotencyKey);
            return;
        }

        // 3. 调用 notifyNext 通知候补队列下一位用户
        try {
            waitingService.notifyNext(flightId);
            // 检查 notifyNext 是否实际通知：查询最近窗口内是否有 NOTIFIED 记录。
            // 若无（notifyNext 查不到 AVAILABLE 座位静默 return），删除幂等 key 允许后续重试，
            // 避免"事务未提交时消费消息导致幂等 key 残留阻塞后续 Outbox 有效通知"。
            boolean actuallyNotified = checkNotifiedRecently(flightId);
            if (actuallyNotified) {
                log.info("MQ: WaitlistNotify processed, flightId={} (NOTIFIED record found, keep idempotency key)",
                        flightId);
            } else {
                log.info("MQ: WaitlistNotify skipped (no AVAILABLE seat / no WAITING record), flightId={}, "
                        + "releasing idempotency key to allow retry", flightId);
                redisTemplate.delete(idempotencyKey);
            }
        } catch (Exception e) {
            log.error("MQ: WaitlistNotify failed for flightId={}: {}", flightId, e.getMessage(), e);
            // 释放幂等锁，允许后续消息或重试再次处理
            redisTemplate.delete(idempotencyKey);
            // 不抛出异常，避免无限重试；V1 同步兜底 + Outbox 重试机制会覆盖此场景
        }
    }

    /**
     * 检查最近 {@value #NOTIFIED_CHECK_WINDOW_SECONDS} 秒内是否有候补记录被置为 NOTIFIED。
     *
     * <p>用于判断 {@link WaitingService#notifyNext} 是否实际通知成功：
     * <ul>
     *   <li>返回 true：有 NOTIFIED 记录，notifyNext 成功，保留幂等 key 防重复</li>
     *   <li>返回 false：无 NOTIFIED 记录，notifyNext 因查不到座位/WAITING 记录静默 return，
     *       删除幂等 key 允许后续 Outbox 路径重试</li>
     * </ul>
     *
     * @param flightId 航班 ID
     * @return 最近窗口内是否有 NOTIFIED 记录
     */
    private boolean checkNotifiedRecently(Long flightId) {
        LocalDateTime since = LocalDateTime.now().minusSeconds(NOTIFIED_CHECK_WINDOW_SECONDS);
        Long count = waitingQueueMapper.selectCount(
                new LambdaQueryWrapper<WaitingQueue>()
                        .eq(WaitingQueue::getFlightId, flightId)
                        .eq(WaitingQueue::getStatus, "NOTIFIED")
                        .ge(WaitingQueue::getNotifiedAt, since));
        return count != null && count > 0;
    }

    /**
     * 从消息体中提取 flightId。
     *
     * <p>兼容两种消息格式：
     * <ul>
     *   <li>直接路径（Map 序列化）：body = {@code {"flightId":123}}</li>
     *   <li>Outbox 路径（String 载荷经 Jackson2JsonMessageConverter）：
     *       body 可能为 {@code {"flightId":123}} 或二次编码的 {@code "{\"flightId\":123}"}</li>
     * </ul>
     *
     * @param message RabbitMQ 原始消息
     * @return flightId，解析失败返回 null
     */
    private Long extractFlightId(Message message) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            JsonNode node = objectMapper.readTree(body);
            // 处理 Outbox 路径可能产生的二次 JSON 编码（String 被 Jackson 当作 JSON 字符串序列化）
            if (node.isTextual()) {
                node = objectMapper.readTree(node.asText());
            }
            if (node != null && node.has("flightId")) {
                return node.get("flightId").asLong();
            }
            log.warn("MQ: WaitlistNotify missing flightId in payload: {}", body);
        } catch (Exception e) {
            log.warn("MQ: WaitlistNotify failed to parse message body: {}",
                    new String(message.getBody(), StandardCharsets.UTF_8), e);
        }
        return null;
    }
}