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
public class PaymentChannelStatsVO {

    private List<ChannelStat> channels;
    private List<FailureReason> failureReasons;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChannelStat {
        private String channel;
        private long totalAttempts;
        private long successCount;
        private long failedCount;
        /** 成功率百分比 0-100 */
        private BigDecimal successRate;
        private BigDecimal totalAmount;
        private Long avgDurationMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FailureReason {
        private String reason;
        private long count;
    }
}
