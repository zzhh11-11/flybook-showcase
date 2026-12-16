package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefundAnalysisVO {

    private List<RefundRateTrendItem> refundRateTrend;
    private List<TopReasonItem> topReasons;
    private List<DisputeOrderItem> disputeOrders;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RefundRateTrendItem {
        private String date;
        private long paidCount;
        private long refundCount;
        /** 退款率百分比 0-100 */
        private BigDecimal refundRate;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TopReasonItem {
        private String reason;
        private long count;
        private BigDecimal totalRefundAmount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DisputeOrderItem {
        private Long orderId;
        private String orderNo;
        private String passengerName;
        private BigDecimal refundAmount;
        private String reason;
        private String status;
        private LocalDateTime createdAt;
    }
}
