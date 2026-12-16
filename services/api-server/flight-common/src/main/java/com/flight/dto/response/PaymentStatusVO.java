package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Payment status response for frontend polling.
 * Replaces the untyped {@code Map<String, Object>} previously returned
 * by {@code PaymentService.queryPaymentStatus()}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentStatusVO {
    /** Payment status: NOT_FOUND | PROCESSING | SUCCESS | FAILED | TIMEOUT | REFUNDING | REFUNDED */
    private String status;
    /** Order number */
    private String orderNo;
    /** Payment timestamp (ISO-8601) */
    private String paidAt;
    /** Gateway-assigned transaction ID */
    private String gatewayTxnId;
    /** Payment amount */
    private BigDecimal amount;
    /** Payment channel: ALIPAY | WECHAT | SIMULATED */
    private String channel;
    /** Internal transaction number */
    private String transactionNo;
}
