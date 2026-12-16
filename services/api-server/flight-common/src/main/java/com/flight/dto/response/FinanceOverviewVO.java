package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FinanceOverviewVO {

    private BigDecimal todayRevenue;
    private long todayOrders;
    private BigDecimal monthRevenue;
    private long monthOrders;
    private BigDecimal yearRevenue;
    private BigDecimal todayRefundAmount;
    private BigDecimal monthRefundAmount;
    /** 退款率百分比 0-100 */
    private BigDecimal refundRate;
    /** netRevenue = monthRevenue - monthRefundAmount */
    private BigDecimal netRevenue;
    /** arpu = monthRevenue / monthOrders */
    private BigDecimal arpu;
}
