package com.flight.event;

import com.flight.dto.response.OrderVO;
import lombok.Getter;

@Getter
public class RefundCompletedEvent extends BaseEvent {
    private final OrderVO order;
    private final Long flightId;

    public RefundCompletedEvent(Long userId, OrderVO order, Long flightId) {
        super(userId);
        this.order = order;
        this.flightId = flightId;
    }
}
