package com.flight.dto.request;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class OrderRemarkRequest {
    @Size(max = 500, message = "备注长度不能超过500字符")
    private String remark;
}
