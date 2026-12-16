package com.flight.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RefundRequest {

    @Size(max = 255, message = "退款原因长度不能超过255位")
    private String reason;
}
