package com.flight.service;

public enum OrderEvent {
    PAY,
    CANCEL,
    /** User-initiated refund request — order enters REFUND_PENDING for admin audit. */
    REQUEST_REFUND,
    /** Admin approves refund — order enters REFUNDED. */
    REFUND,
    CHANGE,
    /** Admin rejects refund — order enters REFUND_REJECTED. */
    REJECT_REFUND
}
