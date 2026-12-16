package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PaymentRecordVO {
    private Long id;
    private Long orderId;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    private String status;
    private String transactionNo;
    private String outTradeNo;
    private String gatewayTxnId;
    private String buyerId;
    private LocalDateTime paidAt;
    private LocalDateTime refundedAt;
    private LocalDateTime createdAt;
}
