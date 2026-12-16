package com.flight.event;

import lombok.Getter;

/**
 * 库存同步事件：支付成功后触发，确保 Redis 库存与 DB 已售座位数一致。
 *
 * <p>由 {@code PaymentService.handlePaymentCallback} 在订单状态置为 PAID 后发布，
 * 由 {@code InventorySyncListener} 异步消费。事件发布失败不阻塞支付成功响应。</p>
 */
@Getter
public class InventorySyncEvent extends BaseEvent {

    private final Long orderId;
    private final Long flightId;
    private final Long seatId;

    public InventorySyncEvent(Long userId, Long orderId, Long flightId, Long seatId) {
        super(userId);
        this.orderId = orderId;
        this.flightId = flightId;
        this.seatId = seatId;
    }
}
