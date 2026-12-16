package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Admin order aggregate statistics.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminOrderStatsVO {

    /** Order status -> count (e.g. PENDING, PAID, CANCELLED, REFUNDED, CHANGED). */
    private Map<String, Long> statusCounts;

    /** Number of orders created today. */
    private long todayNewOrders;

    /** Total paid amount of orders paid today. */
    private BigDecimal todayPaidAmount;

    /** Total refund amount of refund tickets created today. */
    private BigDecimal todayRefundAmount;

    /** 待审核退款订单数 */
    private long pendingRefundCount;

    /** 历史退款总额 */
    private BigDecimal totalRefundAmount;

    /** 退款率（百分比，0-100） */
    private BigDecimal refundApprovalRate;

    /** 平均客单价（已支付订单 price 均值） */
    private BigDecimal avgOrderAmount;

    /** 支付转化率（PAID / (PAID + CANCELLED) * 100） */
    private BigDecimal paymentConversionRate;

    /** 取消率（CANCELLED / 总订单 * 100） */
    private BigDecimal cancellationRate;

    /** 优惠券使用次数 */
    private Long couponUsageCount;

    /** 优惠券抵扣总额 */
    private BigDecimal couponDeductionAmount;
}
