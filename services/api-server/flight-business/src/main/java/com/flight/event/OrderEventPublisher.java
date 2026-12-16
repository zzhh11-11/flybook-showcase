package com.flight.event;

import com.flight.config.RabbitConfig;
import com.flight.dto.response.OrderVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 订单事件发布者：将订单领域事件异步发送至 RabbitMQ，不阻塞 HTTP 响应线程。
 *
 * <h3>事件路由</h3>
 * <pre>
 *   publishOrderCreated(OrderVO)  -->  routing key "order.created"
 *                                        --> order.created.queue (消费者：通知 + 审计)
 *   publishOrderPaid(OrderVO)     -->  routing key "order.paid"
 *                                        --> order.paid.queue    (消费者：通知 + 审计)
 * </pre>
 *
 * <h3>可靠性</h3>
 * 使用 {@code CorrelationData} 为每条消息生成唯一 ID，配合 RabbitTemplate 的
 * ConfirmCallback 实现发布确认。消息持久化由 Queue 的 durable 属性保证。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderEventPublisher {

    private final RabbitTemplate rabbitTemplate;

    /**
     * 发布订单创建事件（异步，不阻塞主流程）。
     * 同时发送到 order.created 和 notification.* 队列。
     *
     * @param order 已创建的订单 VO
     */
    @Async("eventExecutor")
    public void publishOrderCreated(OrderVO order) {
        String correlationId = UUID.randomUUID().toString().replace("-", "");
        log.debug("Publishing order.created: orderNo={}, correlationId={}",
                order.getOrderNo(), correlationId);

        // 发送到 order.created.queue
        rabbitTemplate.convertAndSend(
                RabbitConfig.EXCHANGE,
                RabbitConfig.RK_ORDER_CREATED,
                order,
                msg -> {
                    msg.getMessageProperties().setCorrelationId(correlationId);
                    return msg;
                });

        // 同时发送到 notification.queue（通知消费）
        rabbitTemplate.convertAndSend(
                RabbitConfig.EXCHANGE,
                "notification.order.created",
                order,
                msg -> {
                    msg.getMessageProperties().setCorrelationId(correlationId);
                    return msg;
                });
    }

    /**
     * 发布支付完成事件（异步，不阻塞主流程）。
     * 同时发送到 order.paid 和 notification.* 队列。
     *
     * @param order 已支付的订单 VO
     */
    @Async("eventExecutor")
    public void publishOrderPaid(OrderVO order) {
        String correlationId = UUID.randomUUID().toString().replace("-", "");
        log.debug("Publishing order.paid: orderNo={}, correlationId={}",
                order.getOrderNo(), correlationId);

        // 发送到 order.paid.queue
        rabbitTemplate.convertAndSend(
                RabbitConfig.EXCHANGE,
                RabbitConfig.RK_ORDER_PAID,
                order,
                msg -> {
                    msg.getMessageProperties().setCorrelationId(correlationId);
                    return msg;
                });

        // 同时发送到 notification.queue（通知消费）
        rabbitTemplate.convertAndSend(
                RabbitConfig.EXCHANGE,
                "notification.order.paid",
                order,
                msg -> {
                    msg.getMessageProperties().setCorrelationId(correlationId);
                    return msg;
                });
    }
}