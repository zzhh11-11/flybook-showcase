package com.flight.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 航线新增/编辑请求 DTO。
 * <p>
 * 新增时 fromCode/toCode 必填（service 校验大写化、存在性、唯一性）；
 * 编辑时 from/to 不可改（编辑态由前端禁用）。enabled/dailyMinFlights/priority
 * 均可选，null 表示不更新对应字段。
 */
public record RouteRequest(
        @Size(max = 8) @Pattern(regexp = "^[A-Za-z]{3}$") String fromCode,
        @Size(max = 8) @Pattern(regexp = "^[A-Za-z]{3}$") String toCode,
        Boolean enabled,
        @Min(0) @Max(100) Integer dailyMinFlights,
        @Min(0) @Max(Integer.MAX_VALUE) Integer priority
) {
}
