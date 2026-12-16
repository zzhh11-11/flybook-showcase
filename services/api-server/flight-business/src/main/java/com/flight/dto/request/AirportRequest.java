package com.flight.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 机场新增/编辑请求 DTO。
 * <p>
 * 字段非必填：createAirport 由 AirportService 校验 code/name 必填；
 * updateAirport 支持部分更新（null 表示不更新对应字段）。
 * code 允许大小写字母，由 service 统一转大写。
 */
public record AirportRequest(
        @Size(max = 3) @Pattern(regexp = "^[A-Za-z]{3}$") String code,
        @Size(max = 50) String name,
        @Size(max = 100) String city
) {
}
