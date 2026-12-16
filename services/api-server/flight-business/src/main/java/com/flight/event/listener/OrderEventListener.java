package com.flight.event.listener;

import com.flight.config.RabbitConfig;
import com.flight.dto.response.OrderVO;
import com.flight.event.OrderCreatedEvent;
import com.flight.event.OrderEventPublisher;
import com.flight.event.OrderPaidEvent;
import com.flight.event.RefundCompletedEvent;
import com.flight.service.IdempotencyService;
import com.flight.service.MemberService;
import com.flight.service.NotificationService;
import com.flight.service.PushService;
import com.flight.service.WaitingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * 订单事件监听器（V8.0 重构：Spring 事件 -> RabbitMQ 消息队列）。
 *
 * <h3>架构</h3>
 * <pre>
 *   OrderService (Spring Event) --> Bridge (@EventListener) --> RabbitMQ --> Consumer (@RabbitListener)
 * </pre>
 *
 * <h3>职责分离</h3>
 * <ul>
 *   <li><b>Bridge 方法</b>：快速转发 Spring 事件到 RabbitMQ，不阻塞 HTTP 响应</li>
 *   <li><b>Consumer 方法</b>：从队列消费消息，执行业务逻辑（通知、推送）</li>
 *   <li><b>Refund</b>：退票事件保持同步处理（候补队列通知需即时响应）</li>
 * </ul>
 *
 * <h3>幂等性</h3>
 * 消费者使用 {@link IdempotencyService} 基于 messageId 进行幂等性检查，
 * 避免消息重复投递导致重复处理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderEventListener {

    private final MemberService memberService;
    private final WaitingService waitingService;
    private final NotificationService notificationService;
    private final PushService pushService;
    private final OrderEventPublisher orderEventPublisher;
    private final IdempotencyService idempotencyService;
    private final RabbitTemplate rabbitTemplate;

    // ==================== Bridge: Spring Event -> RabbitMQ ====================

    /**
     * Bridge: 接收 Spring 应用事件，异步转发到 RabbitMQ 队列。
     * 此方法极轻量，确保 HTTP 响应不被阻塞。
     * OrderService 无需任何改动。
     */
    @Async("eventExecutor")
    @EventListener
    public void bridgeOrderCreated(OrderCreatedEvent event) {
        log.info("Bridge: OrderCreated [{}] -> RabbitMQ, flight={}, orders={}",
                event.getEventId(), event.getFlightId(), event.getOrders().size());
        for (OrderVO order : event.getOrders()) {
            orderEventPublisher.publishOrderCreated(order);
        }
    }

    /**
     * Bridge: 支付完成事件转发到 RabbitMQ。
     */
    @Async("eventExecutor")
    @EventListener
    public void bridgeOrderPaid(OrderPaidEvent event) {
        log.info("Bridge: OrderPaid [{}] -> RabbitMQ, orderNo={}",
                event.getEventId(), event.getOrder().getOrderNo());
        orderEventPublisher.publishOrderPaid(event.getOrder());
    }

    /**
     * 退票完成事件：保持同步 Spring Event 处理。
     * 候补队列通知是即时性操作，不需要经过消息队列。
     *
     * <p>V1 兜底：同步调用 {@code notifyNext} 保留，防止 MQ 链路异常时候补用户无人通知。
     * <p>新增：向 {@code waitlist.notify.queue} 发送消息，由 {@link WaitlistNotifyConsumer}
     * 消费并执行通知；与退票事务中写入的 Outbox 记录互为冗余，消费端通过幂等性检查去重。
     */
    @Async("eventExecutor")
    @EventListener
    public void handleRefundCompleted(RefundCompletedEvent event) {
        log.info("Event: RefundCompleted [{}] flightId={}", event.getEventId(), event.getFlightId());
        // V1 兜底：同步通知候补队列下一位（保留以防 MQ 链路异常）
        try {
            waitingService.notifyNext(event.getFlightId());
        } catch (Exception e) {
            log.warn("Failed to notify waiting queue: {}", e.getMessage());
        }
        // 新增：向 waitlist.notify.queue 发送消息（与 Outbox 路径互为冗余，消费端幂等去重）
        try {
            String correlationId = UUID.randomUUID().toString().replace("-", "");
            rabbitTemplate.convertAndSend(
                    RabbitConfig.EXCHANGE,
                    RabbitConfig.RK_WAITLIST_NOTIFY,
                    Map.of("flightId", event.getFlightId()),
                    msg -> {
                        msg.getMessageProperties().setCorrelationId(correlationId);
                        return msg;
                    });
            log.info("MQ: sent waitlist.notify flightId={}, correlationId={}",
                    event.getFlightId(), correlationId);
        } catch (Exception e) {
            log.warn("Failed to publish waitlist.notify to MQ: {}", e.getMessage());
        }
    }

    // ==================== RabbitMQ Consumers: Business Logic ====================

    /**
     * 消费订单创建事件：发送系统通知 + Web Push。
     * 消息来自 {@code order.created.queue}，由 {@link OrderEventPublisher#publishOrderCreated(OrderVO)} 发布。
     *
     * <p>幂等性：基于 messageId (correlationId) 进行去重，避免重复处理。
     */
    @RabbitListener(queues = "#{rabbitConfig.ORDER_CREATED_QUEUE}")
    public void onOrderCreated(Message message, OrderVO order) {
        String messageId = message.getMessageProperties().getCorrelationId();
        log.info("MQ: OrderCreated consumer orderNo={}, messageId={}", order.getOrderNo(), messageId);

        // Idempotency check - skip if already processed
        if (!idempotencyService.tryAcquire(messageId)) {
            log.info("MQ: OrderCreated duplicate ignored, orderNo={}, messageId={}", order.getOrderNo(), messageId);
            return;
        }

        try {
            String title = "订单已创建";
            String content = String.format(
                    "您的订单 %s 已创建，航班 %s（%s → %s），请尽快完成支付。",
                    order.getOrderNo(),
                    order.getFlightNo() != null ? order.getFlightNo() : "",
                    order.getDepartureCity() != null ? order.getDepartureCity() : "",
                    order.getArrivalCity() != null ? order.getArrivalCity() : "");
            notificationService.sendSystemNotification(order.getUserId(), title, content);
            try {
                pushService.sendPush(order.getUserId(),
                        "订单已创建",
                        "您的订单 " + order.getOrderNo() + " 已创建，请尽快完成支付。");
            } catch (Exception pushEx) {
                log.warn("Failed to send push for order {}: {}", order.getOrderNo(), pushEx.getMessage());
            }
        } catch (Exception e) {
            log.error("Failed to process order.created for order {}: {}",
                    order.getOrderNo(), e.getMessage(), e);
            // 抛出异常触发重试；重试耗尽后进入 DLQ
            throw new org.springframework.amqp.AmqpRejectAndDontRequeueException(
                    "Order created notification failed for " + order.getOrderNo(), e);
        }
    }

    /**
     * 消费支付完成事件：发送支付成功通知 + Web Push。
     * 消息来自 {@code order.paid.queue}，由 {@link OrderEventPublisher#publishOrderPaid(OrderVO)} 发布。
     *
     * <p>幂等性：基于 messageId (correlationId) 进行去重，避免重复处理。
     */
    @RabbitListener(queues = "#{rabbitConfig.ORDER_PAID_QUEUE}")
    public void onOrderPaid(Message message, OrderVO order) {
        String messageId = message.getMessageProperties().getCorrelationId();
        log.info("MQ: OrderPaid consumer orderNo={}, messageId={}", order.getOrderNo(), messageId);

        // Idempotency check - skip if already processed
        if (!idempotencyService.tryAcquire(messageId)) {
            log.info("MQ: OrderPaid duplicate ignored, orderNo={}, messageId={}", order.getOrderNo(), messageId);
            return;
        }

        try {
            String title = "支付成功";
            String content = String.format(
                    "您的订单 %s 已支付成功，航班 %s（%s → %s），祝您旅途愉快！",
                    order.getOrderNo(),
                    order.getFlightNo() != null ? order.getFlightNo() : "",
                    order.getDepartureCity() != null ? order.getDepartureCity() : "",
                    order.getArrivalCity() != null ? order.getArrivalCity() : "");
            notificationService.sendSystemNotification(order.getUserId(), title, content);
            try {
                pushService.sendPush(order.getUserId(),
                        "支付成功",
                        "您的订单 " + order.getOrderNo() + " 已支付成功，祝您旅途愉快！");
            } catch (Exception pushEx) {
                log.warn("Failed to send push for order {}: {}", order.getOrderNo(), pushEx.getMessage());
            }
        } catch (Exception e) {
            log.error("Failed to process order.paid for order {}: {}",
                    order.getOrderNo(), e.getMessage(), e);
            throw new org.springframework.amqp.AmqpRejectAndDontRequeueException(
                    "Order paid notification failed for " + order.getOrderNo(), e);
        }
    }
}