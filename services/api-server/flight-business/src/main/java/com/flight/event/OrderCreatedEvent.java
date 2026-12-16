package com.flight.event;

import com.flight.dto.response.OrderVO;
import lombok.Getter;

import java.util.List;

@Getter
public class OrderCreatedEvent extends BaseEvent {
    private final List<OrderVO> orders;
    private final Long flightId;

    public OrderCreatedEvent(Long userId, List<OrderVO> orders, Long flightId) {
        super(userId);
        this.orders = orders;
        this.flightId = flightId;
    }
}
