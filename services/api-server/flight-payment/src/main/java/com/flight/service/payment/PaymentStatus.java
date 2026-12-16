package com.flight.service.payment;

public enum PaymentStatus {
    CREATED,      // Order created, not yet paid
    PROCESSING,   // Payment initiated, waiting for callback
    SUCCESS,      // Payment confirmed
    FAILED,       // Payment failed
    TIMEOUT,      // Payment timeout (user didn't complete)
    REFUNDING,    // Refund in progress
    REFUNDED,     // Refund completed
    REFUND_FAILED // Refund failed
}
