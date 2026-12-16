package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 售后审核统计概览（enhance-after-sales-audit-v2）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AfterSalesStatsVO {

    /** 待审核工单数 */
    private long pendingCount;

    /** 今日已通过数 */
    private long todayApprovedCount;

    /** 今日已拒绝数 */
    private long todayRejectedCount;

    /** 今日退款金额 */
    private BigDecimal todayRefundAmount;

    /** 近 30 天平均审核时长（分钟） */
    private long avgAuditDurationMinutes;

    /** 近 30 天通过率（0-100） */
    private BigDecimal approvalRate;

    /** 近 30 天拒绝率（0-100） */
    private BigDecimal rejectionRate;

    /** SLA 超时工单数（PENDING 且创建超过 24h） */
    private long slaTimeoutCount;
}
