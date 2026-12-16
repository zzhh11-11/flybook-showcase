package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 航线客座率看板 VO。
 *
 * <p>口径：窗口内（近 N 天已起飞航班，排除 CANCELLED）按航线聚合
 * {@code flight_seat_summary}——客座率 = SUM(sold_seats)/SUM(total_seats)，
 * LOCKED 座位不算售出、但计入分母。</p>
 *
 * <p>定位与"需求预测"（前瞻 AI）互补：本看板是**售卖实绩回顾 + 运营决策输入**。
 * 建议为实时计算不持久化——应用后刷新即重算。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RouteOccupancyDashboardVO {

    /** 统计窗口天数（7/14/30） */
    private Integer windowDays;
    /** 窗口起始时间（yyyy-MM-dd HH:mm） */
    private String windowStart;
    private Long totalRoutes;
    private Long totalFlights;
    private Long totalSeats;
    private Long totalSold;
    /** 总体客座率（百分比，2 位小数；totalSeats=0 时为 0） */
    private BigDecimal overallOccupancy;
    /** 待处理建议数（type != NONE 的航线数） */
    private Integer suggestionCount;
    /** 航线明细，按客座率降序 */
    private List<RouteItem> routes;

    /** 单航线客座率明细。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RouteItem {
        /** routes 表主键；null=窗口内有航班但 routes 表无记录（表外航线，不给动作型建议） */
        private Long routeId;
        private String fromCode;
        private String toCode;
        /** 是否被 routes 表管理 */
        private Boolean routeManaged;
        private Boolean enabled;
        /** routes 行上的每日最少航班数（未管理时 null） */
        private Integer currentDailyMinFlights;
        /** 生效值：currentDailyMinFlights>0 ? 行值 : 全局默认（min-flights-per-route-day） */
        private Integer effectiveDailyMinFlights;
        private Long flightCount;
        private Long totalSeats;
        private Long soldSeats;
        /** 客座率（百分比 2 位） */
        private BigDecimal occupancy;
        /** NONE / UPSELL / REDUCE / NEAR_FULL */
        private String suggestionType;
        /** 按日起飞日聚合的趋势 */
        private List<DailyPoint> trend;
    }

    /** 单航线单日客座率点。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyPoint {
        /** yyyy-MM-dd */
        private String date;
        private Long flightCount;
        private Long totalSeats;
        private Long soldSeats;
        private BigDecimal occupancy;
    }
}
