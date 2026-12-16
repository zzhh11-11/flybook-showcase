package com.flight.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class BatchUpdateUserStatusRequest {

    @NotEmpty(message = "userIds 不能为空")
    private List<Long> userIds;

    @NotNull(message = "enabled 不能为空")
    private Boolean enabled;
}
