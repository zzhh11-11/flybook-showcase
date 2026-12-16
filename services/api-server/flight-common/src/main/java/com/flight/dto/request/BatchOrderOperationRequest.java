package com.flight.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class BatchOrderOperationRequest {
    @Size(min = 1, max = 50, message = "订单数量必须在1-50之间")
    private List<Long> orderIds;

    @Size(min = 2, max = 200, message = "原因长度必须在2-200字符之间")
    private String reason;
}
