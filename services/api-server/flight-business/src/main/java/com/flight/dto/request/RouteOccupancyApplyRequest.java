package com.flight.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 应用客座率建议请求 DTO。
 *
 * <p>action：SET_DAILY_MIN（value 必填，服务端 clamp [1,15]）或 DISABLE。</p>
 */
public record RouteOccupancyApplyRequest(
        @NotNull Long routeId,
        @NotBlank String action,
        @Min(0) @Max(15) Integer value
) {
}
