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
public class MonthlyReportVO {

    private Summary summary;
    private List<DailyTrendItem> dailyTrend;
    private List<TopRouteItem> topRoutes;
    private List<TopAirlineItem> topAirlines;
    private RefundSummary refundSummary;
    private PaymentSummary paymentSummary;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Summary {
        private BigDecimal totalRevenue;
        private long totalOrders;
        private BigDecimal totalRefund;
        private BigDecimal netRevenue;
        private BigDecimal refundRate;
        private BigDecimal arpu;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyTrendItem {
        private String date;
        private BigDecimal revenue;
        private long orders;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TopRouteItem {
        private String route;
        private long orderCount;
        private BigDecimal revenue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TopAirlineItem {
        private String airline;
        private long orderCount;
        private BigDecimal revenue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RefundSummary {
        private long totalRefundCount;
        private BigDecimal totalRefundAmount;
        private List<RefundAnalysisVO.TopReasonItem> topReasons;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PaymentSummary {
        private List<PaymentChannelStatsVO.ChannelStat> channels;
    }
}
