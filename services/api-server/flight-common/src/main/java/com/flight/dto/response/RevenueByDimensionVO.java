package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RevenueByDimensionVO {

    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        private String name;
        private long orderCount;
        private BigDecimal revenue;
        private BigDecimal avgPrice;
        private long refundCount;
        private BigDecimal refundAmount;
        private BigDecimal netRevenue;
    }
}
