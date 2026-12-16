package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航班运营监控大屏 - 机型利用率（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AircraftUtilizationVO {

    private List<AircraftItem> aircrafts;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AircraftItem {
        private String aircraftType;
        private Long flightCount;
        private Long totalDurationMinutes;
        private BigDecimal avgUtilizationRate;
        private BigDecimal dailyAvgFlights;
    }
}
