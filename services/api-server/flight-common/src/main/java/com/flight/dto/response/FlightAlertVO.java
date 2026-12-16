package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 航班运营监控大屏 - 航班告警（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightAlertVO {

    private List<AlertItem> alerts;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AlertItem {
        private Long flightId;
        private String flightNo;
        private String route;
        private LocalDateTime scheduledTime;
        private String status;
        private String alertType;
        private String alertLevel;
        private String detail;
    }
}
