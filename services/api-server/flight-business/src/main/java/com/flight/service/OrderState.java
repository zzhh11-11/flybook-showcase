package com.flight.service;

public enum OrderState {
    PENDING,
    PAID,
    CANCELLED,
    REFUNDED,
    CHANGED,
    REFUND_PENDING,
    REFUND_REJECTED;

    public boolean canTransitionTo(OrderEvent event) {
        return switch (this) {
            case PENDING -> event == OrderEvent.PAY || event == OrderEvent.CANCEL;
            case PAID -> event == OrderEvent.REQUEST_REFUND || event == OrderEvent.REFUND || event == OrderEvent.CHANGE;
            case REFUND_PENDING -> event == OrderEvent.REFUND || event == OrderEvent.REJECT_REFUND;
            default -> false;
        };
    }
}
