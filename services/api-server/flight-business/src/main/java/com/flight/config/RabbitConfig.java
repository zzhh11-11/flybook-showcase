package com.flight.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 配置：声明 Queue、Exchange、Binding 及消息序列化方式。
 *
 * <h3>架构设计</h3>
 * <pre>
 *   Producer  -->  flight.exchange (Topic)  -->  Queue  -->  Consumer
 *                      |
 *                      +-- routing key: order.created    --> order.created.queue
 *                      +-- routing key: order.paid       --> order.paid.queue
 *                      +-- routing key: notification.*   --> notification.queue
 *                      +-- routing key: audit.*          --> audit.queue
 *                      +-- routing key: waitlist.notify  --> waitlist.notify.queue
 * </pre>
 *
 * <h3>死信队列 (DLQ)</h3>
 * 每条主队列均绑定死信交换机 {@code flight.dlx}，消费失败的消息经 TTL 或 reject 后
 * 路由至对应的 {@code *.dlq}，由运维人工或定时任务检查重放。
 */
@Configuration
public class RabbitConfig {

    // ==================== Exchange ====================

    /** 主业务 Topic 交换机 */
    public static final String EXCHANGE = "flight.exchange";

    /** 死信 Topic 交换机 */
    public static final String DLX_EXCHANGE = "flight.dlx";

    // ==================== Queue Names ====================

    public static final String ORDER_CREATED_QUEUE = "order.created.queue";
    public static final String ORDER_PAID_QUEUE = "order.paid.queue";
    public static final String NOTIFICATION_QUEUE = "notification.queue";
    public static final String AUDIT_QUEUE = "audit.queue";
    /** 候补通知队列：退票后通知候补队列下一位用户 */
    public static final String WAITLIST_NOTIFY_QUEUE = "waitlist.notify.queue";

    // Dead Letter Queues
    public static final String ORDER_CREATED_DLQ = "order.created.dlq";
    public static final String ORDER_PAID_DLQ = "order.paid.dlq";
    public static final String NOTIFICATION_DLQ = "notification.dlq";
    public static final String AUDIT_DLQ = "audit.dlq";
    public static final String WAITLIST_NOTIFY_DLQ = "waitlist.notify.dlq";

    // ==================== Routing Keys ====================

    public static final String RK_ORDER_CREATED = "order.created";
    public static final String RK_ORDER_PAID = "order.paid";
    /** notification.* — 通知类事件 */
    public static final String RK_NOTIFICATION_PREFIX = "notification.*";
    /** audit.* — 审计类事件 */
    public static final String RK_AUDIT_PREFIX = "audit.*";
    /** waitlist.notify — 候补通知路由键 */
    public static final String RK_WAITLIST_NOTIFY = "waitlist.notify";

    // ==================== Exchange Beans ====================

    @Bean
    public TopicExchange flightExchange() {
        return new TopicExchange(EXCHANGE);
    }

    @Bean
    public TopicExchange flightDlxExchange() {
        return new TopicExchange(DLX_EXCHANGE);
    }

    // ==================== Queue Beans ====================

    @Bean
    public Queue orderCreatedQueue() {
        return QueueBuilder.durable(ORDER_CREATED_QUEUE)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey("order.created.dlq")
                .build();
    }

    @Bean
    public Queue orderPaidQueue() {
        return QueueBuilder.durable(ORDER_PAID_QUEUE)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey("order.paid.dlq")
                .build();
    }

    @Bean
    public Queue notificationQueue() {
        return QueueBuilder.durable(NOTIFICATION_QUEUE)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey("notification.dlq")
                .build();
    }

    @Bean
    public Queue auditQueue() {
        return QueueBuilder.durable(AUDIT_QUEUE)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey("audit.dlq")
                .build();
    }

    /** 候补通知主队列（durable，绑定死信交换机） */
    @Bean
    public Queue waitlistNotifyQueue() {
        return QueueBuilder.durable(WAITLIST_NOTIFY_QUEUE)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey(WAITLIST_NOTIFY_DLQ)
                .build();
    }

    // ==================== Dead Letter Queue Beans ====================

    @Bean
    public Queue orderCreatedDlq() {
        return QueueBuilder.durable(ORDER_CREATED_DLQ).build();
    }

    @Bean
    public Queue orderPaidDlq() {
        return QueueBuilder.durable(ORDER_PAID_DLQ).build();
    }

    @Bean
    public Queue notificationDlq() {
        return QueueBuilder.durable(NOTIFICATION_DLQ).build();
    }

    @Bean
    public Queue auditDlq() {
        return QueueBuilder.durable(AUDIT_DLQ).build();
    }

    /** 候补通知死信队列 */
    @Bean
    public Queue waitlistNotifyDlq() {
        return QueueBuilder.durable(WAITLIST_NOTIFY_DLQ).build();
    }

    // ==================== Binding Beans ====================

    @Bean
    public Binding bindOrderCreated() {
        return BindingBuilder.bind(orderCreatedQueue())
                .to(flightExchange())
                .with(RK_ORDER_CREATED);
    }

    @Bean
    public Binding bindOrderPaid() {
        return BindingBuilder.bind(orderPaidQueue())
                .to(flightExchange())
                .with(RK_ORDER_PAID);
    }

    @Bean
    public Binding bindNotification() {
        return BindingBuilder.bind(notificationQueue())
                .to(flightExchange())
                .with(RK_NOTIFICATION_PREFIX);
    }

    @Bean
    public Binding bindAudit() {
        return BindingBuilder.bind(auditQueue())
                .to(flightExchange())
                .with(RK_AUDIT_PREFIX);
    }

    /** 候补通知队列绑定到主交换机，路由键 waitlist.notify */
    @Bean
    public Binding bindWaitlistNotify() {
        return BindingBuilder.bind(waitlistNotifyQueue())
                .to(flightExchange())
                .with(RK_WAITLIST_NOTIFY);
    }

    // DLQ bindings

    @Bean
    public Binding bindOrderCreatedDlq() {
        return BindingBuilder.bind(orderCreatedDlq())
                .to(flightDlxExchange())
                .with("order.created.dlq");
    }

    @Bean
    public Binding bindOrderPaidDlq() {
        return BindingBuilder.bind(orderPaidDlq())
                .to(flightDlxExchange())
                .with("order.paid.dlq");
    }

    @Bean
    public Binding bindNotificationDlq() {
        return BindingBuilder.bind(notificationDlq())
                .to(flightDlxExchange())
                .with("notification.dlq");
    }

    @Bean
    public Binding bindAuditDlq() {
        return BindingBuilder.bind(auditDlq())
                .to(flightDlxExchange())
                .with("audit.dlq");
    }

    /** 候补通知死信队列绑定到死信交换机 */
    @Bean
    public Binding bindWaitlistNotifyDlq() {
        return BindingBuilder.bind(waitlistNotifyDlq())
                .to(flightDlxExchange())
                .with(WAITLIST_NOTIFY_DLQ);
    }

    // ==================== Message Converter ====================

    /**
     * 使用 Jackson JSON 序列化消息体，避免要求所有 DTO 实现 {@link java.io.Serializable}。
     */
    @Bean
    public MessageConverter jackson2JsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    /**
     * 配置 RabbitTemplate 使用 JSON 序列化并启用确认/返回回调。
     */
    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                         MessageConverter messageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(messageConverter);
        // 启用发布确认（需要 spring.rabbitmq.publisher-confirm-type: correlated）
        template.setConfirmCallback((correlationData, ack, cause) -> {
            if (!ack && correlationData != null) {
                org.slf4j.LoggerFactory.getLogger(RabbitConfig.class)
                        .warn("Message not confirmed: id={}, cause={}",
                                correlationData.getId(), cause);
            }
        });
        return template;
    }
}
