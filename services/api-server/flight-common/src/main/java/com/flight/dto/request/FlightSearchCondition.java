package com.flight.dto.request;

import lombok.Builder;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/**
 * 后台航班列表多条件搜索条件对象。
 * <p>
 * 用于 {@code /api/admin/flights} 端点的可选过滤参数，所有字段均为可空（向后兼容）。
 * </p>
 * <ul>
 *   <li>{@code flightNo}：航班号模糊匹配（LIKE %x%）。</li>
 *   <li>{@code airlineCode}：航司 IATA 代码精确匹配。</li>
 *   <li>{@code departureAirportCode} / {@code arrivalAirportCode}：机场 IATA 代码精确匹配。</li>
 *   <li>{@code status}：航班状态精确匹配（NORMAL/DELAYED/CANCELLED）。</li>
 *   <li>{@code departureDateStart} / {@code departureDateEnd}：出发日期区间（闭区间）。</li>
 * </ul>
 */
@Data
@Builder
public class FlightSearchCondition {
    private String flightNo;
    private String airlineCode;
    private String departureAirportCode;
    private String arrivalAirportCode;
    private String status;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate departureDateStart;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate departureDateEnd;
}
