package com.flight.dto.response;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderStatsVO {
    private int totalOrders;
    private int paidOrders;
    private BigDecimal totalSpent;
    private int currentYearOrders;
    private BigDecimal currentYearSpent;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private Map<String, Long> ordersByStatus;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<RouteStat> topRoutes;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private List<MonthlyStat> monthlyStats;

    /** Order status -> count (e.g. PENDING, PAID, CANCELLED, REFUNDED, CHANGED). */
    private Map<String, Long> statusCounts;

    /** Number of orders created today. */
    private long todayNewOrders;

    /** Total paid amount of orders paid today. */
    private BigDecimal todayPaidAmount;

    /** Total refund amount of refund tickets created today. */
    private BigDecimal todayRefundAmount;

    public OrderStatsVO(int totalOrders, int paidOrders, BigDecimal totalSpent,
                        int currentYearOrders, BigDecimal currentYearSpent,
                        Map<String, Long> ordersByStatus, List<RouteStat> topRoutes,
                        List<MonthlyStat> monthlyStats) {
        this.totalOrders = totalOrders;
        this.paidOrders = paidOrders;
        this.totalSpent = totalSpent;
        this.currentYearOrders = currentYearOrders;
        this.currentYearSpent = currentYearSpent;
        setOrdersByStatus(ordersByStatus);
        setTopRoutes(topRoutes);
        setMonthlyStats(monthlyStats);
    }

    public Map<String, Long> getOrdersByStatus() {
        return ordersByStatus != null ? Collections.unmodifiableMap(ordersByStatus) : null;
    }

    public void setOrdersByStatus(Map<String, Long> ordersByStatus) {
        this.ordersByStatus = ordersByStatus != null ? new HashMap<>(ordersByStatus) : null;
    }

    public List<RouteStat> getTopRoutes() {
        return topRoutes != null ? Collections.unmodifiableList(topRoutes) : null;
    }

    public void setTopRoutes(List<RouteStat> topRoutes) {
        this.topRoutes = topRoutes != null ? new ArrayList<>(topRoutes) : null;
    }

    public List<MonthlyStat> getMonthlyStats() {
        return monthlyStats != null ? Collections.unmodifiableList(monthlyStats) : null;
    }

    public void setMonthlyStats(List<MonthlyStat> monthlyStats) {
        this.monthlyStats = monthlyStats != null ? new ArrayList<>(monthlyStats) : null;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class RouteStat {
        private String route;
        private long count;

        public RouteStat(String route, long count) {
            this.route = route;
            this.count = count;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class MonthlyStat {
        private String month;
        private long orderCount;
        private BigDecimal spent;

        public MonthlyStat(String month, long orderCount, BigDecimal spent) {
            this.month = month;
            this.orderCount = orderCount;
            this.spent = spent;
        }
    }
}
