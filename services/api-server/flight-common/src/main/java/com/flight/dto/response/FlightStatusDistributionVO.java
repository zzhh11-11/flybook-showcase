package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航班运营监控大屏 - 航班状态分布（enhance-flight-monitor-dashboard）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightStatusDistributionVO {

    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        private String status;
        private Long count;
        private BigDecimal percentage;
    }
}
