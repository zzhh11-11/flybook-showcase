package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ValidateCouponVO {
    /** 是否有效 */
    private boolean valid;
    private Long couponId;
    /** 抵扣金额 */
    private BigDecimal discountAmount;
    /** 失效原因（valid=false 时填充） */
    private String reason;
    /** 人类可读描述 */
    private String description;
}
