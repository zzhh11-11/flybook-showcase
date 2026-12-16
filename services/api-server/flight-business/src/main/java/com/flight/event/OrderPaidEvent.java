package com.flight.event;

import com.flight.dto.response.OrderVO;
import lombok.Getter;

@Getter
public class OrderPaidEvent extends BaseEvent {
    private final OrderVO order;

    public OrderPaidEvent(Long userId, OrderVO order) {
        super(userId);
        this.order = order;
    }
}
