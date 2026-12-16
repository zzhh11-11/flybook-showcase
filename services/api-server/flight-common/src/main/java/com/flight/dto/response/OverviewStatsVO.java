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
public class OverviewStatsVO {

    private RevenueStats revenue;
    private OrderStats order;
    private FlightStats flight;
    private UserStats user;
    private AfterSalesStats afterSales;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RevenueStats {
        private BigDecimal todayRevenue;
        private BigDecimal yesterdayRevenue;
        private long revenueChangePct;
        private BigDecimal totalRevenue;
        private BigDecimal weeklyRevenue;
        private BigDecimal monthlyRevenue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OrderStats {
        private int todayOrders;
        private int yesterdayOrders;
        private long ordersChangePct;
        private long totalOrders;
        private long paidOrderRate;
        private int abnormalOrderCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FlightStats {
        private int todayFlights;
        private int totalActiveFlights;
        private long coveragePct;
        private int pendingArchiveCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserStats {
        private long totalUsers;
        private int todayNewUsers;
        private int weeklyNewUsers;
        private int activeUsers7d;
        private int payingUsers;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AfterSalesStats {
        private int pendingRefundCount;
        private BigDecimal todayRefundAmount;
        private long refundApprovalRate;
        private int pendingChangeCount;
    }
}
