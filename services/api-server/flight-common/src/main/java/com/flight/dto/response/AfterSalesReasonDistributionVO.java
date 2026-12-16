package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 售后退款原因分布（enhance-after-sales-audit-v2）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesReasonDistributionVO {

    private List<Item> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        /** 退款原因（空原因归类为"未填写"） */
        private String reason;
        private long count;
        private BigDecimal totalRefundAmount;
    }
}
