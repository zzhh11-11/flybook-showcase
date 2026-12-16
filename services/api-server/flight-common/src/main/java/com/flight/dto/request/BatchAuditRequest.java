package com.flight.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 批量审核售后工单请求（enhance-after-sales-audit-v2）。
 */
@Data
public class BatchAuditRequest {

    private List<Long> ids;

    @NotNull(message = "approved 不能为空")
    private Boolean approved;

    private String remark;
}
