package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PaymentVO {
    private String transactionNo;
    private LocalDateTime paidAt;
    private BigDecimal amount;
    private String channel;
    private boolean success;
    private String status;
    /** HTML payForm for simulated gateway (rendered inline) */
    private String payForm;
    /** Redirect URL for real gateways like Alipay/WeChat */
    private String redirectUrl;
    private String message;
}
