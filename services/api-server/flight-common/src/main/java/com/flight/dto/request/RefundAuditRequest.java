package com.flight.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RefundAuditRequest {

    @NotNull(message = "approved 不能为空")
    private Boolean approved;

    @Size(max = 500, message = "remark 长度不能超过500位")
    private String remark;
}
