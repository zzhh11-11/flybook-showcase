package com.flight.dto.response;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
public class OpsDashboardVO {

    private KpiVO kpi;
    private List<OrderTrendItemVO> orderTrend;
    private List<RoutePopularityItemVO> routePopularity;
    private List<StatusDistItemVO> orderStatusDist;
    private List<ChannelDistItemVO> paymentChannelDist;
    private List<RecentOrderItemVO> recentOrders;

    public OpsDashboardVO(KpiVO kpi, List<OrderTrendItemVO> orderTrend,
                          List<RoutePopularityItemVO> routePopularity,
                          List<StatusDistItemVO> orderStatusDist,
                          List<ChannelDistItemVO> paymentChannelDist,
                          List<RecentOrderItemVO> recentOrders) {
        setKpi(kpi);
        setOrderTrend(orderTrend);
        setRoutePopularity(routePopularity);
        setOrderStatusDist(orderStatusDist);
        setPaymentChannelDist(paymentChannelDist);
        setRecentOrders(recentOrders);
    }

    public KpiVO getKpi() {
        if (kpi == null) {
            return null;
        }
        return new KpiVO(kpi.getTodayOrders(), kpi.getYesterdayOrders(),
                kpi.getOrdersChangePct(), kpi.getTodayRevenue(),
                kpi.getYesterdayRevenue(), kpi.getRevenueChangePct(),
                kpi.getActiveUsers(), kpi.getAvgLoadFactor());
    }

    public void setKpi(KpiVO kpi) {
        if (kpi == null) {
            this.kpi = null;
        } else {
            this.kpi = new KpiVO(kpi.getTodayOrders(), kpi.getYesterdayOrders(),
                    kpi.getOrdersChangePct(), kpi.getTodayRevenue(),
                    kpi.getYesterdayRevenue(), kpi.getRevenueChangePct(),
                    kpi.getActiveUsers(), kpi.getAvgLoadFactor());
        }
    }

    public List<OrderTrendItemVO> getOrderTrend() {
        return orderTrend != null ? Collections.unmodifiableList(orderTrend) : null;
    }

    public void setOrderTrend(List<OrderTrendItemVO> orderTrend) {
        this.orderTrend = orderTrend != null ? new ArrayList<>(orderTrend) : null;
    }

    public List<RoutePopularityItemVO> getRoutePopularity() {
        return routePopularity != null ? Collections.unmodifiableList(routePopularity) : null;
    }

    public void setRoutePopularity(List<RoutePopularityItemVO> routePopularity) {
        this.routePopularity = routePopularity != null ? new ArrayList<>(routePopularity) : null;
    }

    public List<StatusDistItemVO> getOrderStatusDist() {
        return orderStatusDist != null ? Collections.unmodifiableList(orderStatusDist) : null;
    }

    public void setOrderStatusDist(List<StatusDistItemVO> orderStatusDist) {
        this.orderStatusDist = orderStatusDist != null ? new ArrayList<>(orderStatusDist) : null;
    }

    public List<ChannelDistItemVO> getPaymentChannelDist() {
        return paymentChannelDist != null ? Collections.unmodifiableList(paymentChannelDist) : null;
    }

    public void setPaymentChannelDist(List<ChannelDistItemVO> paymentChannelDist) {
        this.paymentChannelDist = paymentChannelDist != null ? new ArrayList<>(paymentChannelDist) : null;
    }

    public List<RecentOrderItemVO> getRecentOrders() {
        return recentOrders != null ? Collections.unmodifiableList(recentOrders) : null;
    }

    public void setRecentOrders(List<RecentOrderItemVO> recentOrders) {
        this.recentOrders = recentOrders != null ? new ArrayList<>(recentOrders) : null;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class KpiVO {
        private int todayOrders;
        private int yesterdayOrders;
        private long ordersChangePct;
        private BigDecimal todayRevenue;
        private BigDecimal yesterdayRevenue;
        private long revenueChangePct;
        private int activeUsers;
        private int avgLoadFactor;

        public KpiVO(int todayOrders, int yesterdayOrders, long ordersChangePct,
                     BigDecimal todayRevenue, BigDecimal yesterdayRevenue,
                     long revenueChangePct, int activeUsers, int avgLoadFactor) {
            this.todayOrders = todayOrders;
            this.yesterdayOrders = yesterdayOrders;
            this.ordersChangePct = ordersChangePct;
            this.todayRevenue = todayRevenue;
            this.yesterdayRevenue = yesterdayRevenue;
            this.revenueChangePct = revenueChangePct;
            this.activeUsers = activeUsers;
            this.avgLoadFactor = avgLoadFactor;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class OrderTrendItemVO {
        private String date;
        private int count;
        private BigDecimal amount;

        public OrderTrendItemVO(String date, int count, BigDecimal amount) {
            this.date = date;
            this.count = count;
            this.amount = amount;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class RoutePopularityItemVO {
        private String route;
        private int orderCount;
        private BigDecimal totalAmount;

        public RoutePopularityItemVO(String route, int orderCount, BigDecimal totalAmount) {
            this.route = route;
            this.orderCount = orderCount;
            this.totalAmount = totalAmount;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class StatusDistItemVO {
        private String status;
        private int count;
        private long percentage;

        public StatusDistItemVO(String status, int count, long percentage) {
            this.status = status;
            this.count = count;
            this.percentage = percentage;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class ChannelDistItemVO {
        private String channel;
        private int count;
        private long percentage;

        public ChannelDistItemVO(String channel, int count, long percentage) {
            this.channel = channel;
            this.count = count;
            this.percentage = percentage;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class RecentOrderItemVO {
        private long id;
        private String orderNo;
        private String passengerName;
        private String departureCity;
        private String arrivalCity;
        private BigDecimal amount;
        private String status;
        private String createdAt;

        public RecentOrderItemVO(long id, String orderNo, String passengerName,
                                 String departureCity, String arrivalCity,
                                 BigDecimal amount, String status, String createdAt) {
            this.id = id;
            this.orderNo = orderNo;
            this.passengerName = passengerName;
            this.departureCity = departureCity;
            this.arrivalCity = arrivalCity;
            this.amount = amount;
            this.status = status;
            this.createdAt = createdAt;
        }
    }
}