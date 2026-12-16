package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 批量审核售后工单结果（enhance-after-sales-audit-v2）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchAuditResultVO {

    private int totalCount;
    private int successCount;
    private int failedCount;
    private List<FailureItem> failures;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FailureItem {
        private Long id;
        private String reason;
    }
}
