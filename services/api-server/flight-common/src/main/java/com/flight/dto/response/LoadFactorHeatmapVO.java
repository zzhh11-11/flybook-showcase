package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航班运营监控大屏 - 上座率热力图（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoadFactorHeatmapVO {

    private List<RouteItem> routes;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RouteItem {
        private String depCode;
        private String arrCode;
        private String route;
        private Long totalSeats;
        private Long soldSeats;
        private Long flightCount;
        private BigDecimal loadFactor;
    }
}
