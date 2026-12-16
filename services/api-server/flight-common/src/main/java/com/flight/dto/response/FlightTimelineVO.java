package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 航班运营监控大屏 - 航班时间轴（按小时聚合，enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightTimelineVO {

    private List<HourlyItem> hourly;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HourlyItem {
        private Integer hour;
        private Long departures;
        private Long arrivals;
        private Long totalActive;
    }
}
