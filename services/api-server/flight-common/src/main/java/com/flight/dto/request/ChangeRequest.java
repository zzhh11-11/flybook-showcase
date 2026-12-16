package com.flight.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class ChangeRequest {
    @NotNull(message = "新航班ID不能为空")
    private Long newFlightId;

    @NotNull(message = "新座位ID不能为空")
    private Long newSeatId;

    private String reason;
}
