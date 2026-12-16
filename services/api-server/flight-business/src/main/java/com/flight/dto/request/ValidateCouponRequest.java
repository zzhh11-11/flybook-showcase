package com.flight.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
public class ValidateCouponRequest {
    @NotBlank(message = "优惠券码不能为空")
    private String code;

    @NotNull(message = "航班ID不能为空")
    private Long flightId;

    @NotNull(message = "金额不能为空")
    private BigDecimal amount;
}
