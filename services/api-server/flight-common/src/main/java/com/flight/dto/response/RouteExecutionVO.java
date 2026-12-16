package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航班运营监控大屏 - 航线执行率（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteExecutionVO {

    private List<RouteItem> routes;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RouteItem {
        private String route;
        private Long scheduledCount;
        private Long executedCount;
        private Long cancelledCount;
        private BigDecimal executionRate;
    }
}
