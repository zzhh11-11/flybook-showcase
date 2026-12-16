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
public class ReceivablesAgingVO {

    private List<AgingBucket> agingBuckets;
    private List<AgingDetail> details;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AgingBucket {
        /** 账龄分档描述：0-1h / 1-24h / 1-3d / 3-7d / >7d */
        private String bucket;
        private long orderCount;
        private BigDecimal totalAmount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AgingDetail {
        private Long orderId;
        private String orderNo;
        private String userEmail;
        private BigDecimal amount;
        private LocalDateTime createdAt;
        private long ageDays;
    }
}
