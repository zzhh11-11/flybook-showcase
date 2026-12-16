package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 售后退款趋势（enhance-after-sales-audit-v2）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesTrendVO {

    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        /** 日期，格式 yyyy-MM-dd */
        private String date;
        private long refundCount;
        private BigDecimal refundAmount;
    }
}
