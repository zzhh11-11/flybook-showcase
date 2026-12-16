package com.flight.exception;

import lombok.Getter;

/**
 * 座位冲突异常。
 * <p>
 * 取消订单预校验时，若座位已被其他订单占用（status=SOLD 且关联到不同的活跃订单），
 * 抛出此异常，携带 conflictType 与 currentOrderId，供 Controller 转换为 HTTP 409 响应。
 * </p>
 */
@Getter
public class SeatConflictException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** 冲突类型标识，固定为座位已被占用。 */
    private static final String CONFLICT_TYPE = "SEAT_OCCUPIED";

    private final Long currentOrderId;

    public SeatConflictException(String msg, Long currentOrderId) {
        super(msg);
        this.currentOrderId = currentOrderId;
    }

    /**
     * 冲突类型标识，供 Controller 组装 409 响应体。
     *
     * @return 固定值 {@code SEAT_OCCUPIED}
     */
    public String getConflictType() {
        return CONFLICT_TYPE;
    }
}
