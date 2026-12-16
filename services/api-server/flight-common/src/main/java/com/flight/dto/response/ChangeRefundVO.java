package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChangeRefundVO {
    private Long id;
    private Long orderId;
    private String type;
    private BigDecimal originalAmount;
    private BigDecimal fee;
    private BigDecimal refundAmount;
    private Long newOrderId;
    private String reason;
    private String status;
    private LocalDateTime createdAt;
}
