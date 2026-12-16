package com.flight.dto.request;

import jakarta.validation.constraints.NotNull;

/**
 * 候补队列加入请求。
 */
public record WaitlistJoinRequest(
        @NotNull Long flightId,
        @NotNull Long cabinClassId
) {
}
