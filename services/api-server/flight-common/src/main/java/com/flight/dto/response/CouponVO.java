package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CouponVO {
    private Long id;
    private String code;
    private String name;
    /** FIXED | PERCENT */
    private String type;
    private BigDecimal value;
    private BigDecimal minAmount;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    /** 适用航线如 PEK-SHA,PEK-CAN，NULL=全航线 */
    private String applicableRoutes;
    /** 人类可读描述，如 "立减50元" / "5%折扣" */
    private String description;
}
