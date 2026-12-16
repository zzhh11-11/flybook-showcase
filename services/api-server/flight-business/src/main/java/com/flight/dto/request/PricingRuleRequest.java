package com.flight.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 定价规则新增/编辑请求 DTO。
 *
 * <p><b>注意与 RouteRequest 的语义差异</b>：本 DTO 的编辑是<b>全量替换</b>——
 * fromCode/toCode 传 null 即清除为全局通配规则（前端编辑态可清空输入框），
 * 而 RouteRequest 的 null 表示"不更新对应字段"。</p>
 *
 * <p>fromCode/toCode 均可空（=通配）；adjustPercent 必填且限制 ±50（误配防护）；
 * startDate/endDate 可空（=长期），提供时须满足 start ≤ end（Service 校验）。</p>
 */
public record PricingRuleRequest(
        @NotBlank @Size(max = 64) String name,
        @Size(max = 8) @Pattern(regexp = "^[A-Za-z]{3}$") String fromCode,
        @Size(max = 8) @Pattern(regexp = "^[A-Za-z]{3}$") String toCode,
        @NotNull @DecimalMin("-50.00") @DecimalMax("50.00") BigDecimal adjustPercent,
        LocalDate startDate,
        LocalDate endDate,
        @Min(0) @Max(Integer.MAX_VALUE) Integer priority,
        Boolean enabled,
        @Size(max = 255) String remark
) {
}
