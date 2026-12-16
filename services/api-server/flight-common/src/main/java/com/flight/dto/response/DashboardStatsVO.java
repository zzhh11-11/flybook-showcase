package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Basic dashboard statistics (used by GET /admin/dashboard).
 * Replaces the untyped {@code Map<String, Object>} previously returned.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DashboardStatsVO {
    private long userCount;
    private long flightCount;
    private long orderCount;
    private long paidOrderCount;
    private BigDecimal totalRevenue;
    /** Percentage of users who placed at least one order (0-100). */
    private BigDecimal userOrderRate;
    /** Percentage of paid orders among all orders (0-100). */
    private BigDecimal paidOrderRate;
}
