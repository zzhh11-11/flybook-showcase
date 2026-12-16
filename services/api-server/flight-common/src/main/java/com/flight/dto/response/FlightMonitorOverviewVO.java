package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 航班运营监控大屏 - 总览（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightMonitorOverviewVO {

    private Long totalScheduled;
    private Long departed;
    private Long arrived;
    private Long delayed;
    private Long cancelled;
    private Long normal;
    private BigDecimal avgLoadFactor;
    private BigDecimal executionRate;
    private Long totalPassengers;
    private BigDecimal totalRevenue;
}
