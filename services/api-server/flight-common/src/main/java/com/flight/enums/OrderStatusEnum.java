package com.flight.enums;

import java.util.Locale;

/**
 * Order lifecycle statuses persisted in the {@code orders.status} column.
 */
@SuppressWarnings("ImmutableEnumChecker")
public enum OrderStatusEnum {
    PENDING,
    PROCESSING,
    PAID,
    CANCELLED,
    REFUNDED,
    CHANGED,
    REFUND_PENDING,
    REFUND_REJECTED;

    /**
     * Resolve a status string to its enum constant, ignoring case.
     *
     * @param status the status string (e.g. "PAID")
     * @return the matching enum, or {@code null} if not valid
     */
    public static OrderStatusEnum fromString(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
