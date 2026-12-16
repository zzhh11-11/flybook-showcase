package com.flight.exception;

/**
 * 航班删除冲突异常。
 * <p>
 * 当航班存在活跃订单（status ∈ PENDING/PAID/CONFIRMED/TICKETED）或已售座位（status=SOLD）时抛出，
 * 携带 conflictType 与受影响数量，供 Controller 转换为 HTTP 409 响应。
 * </p>
 */
public class FlightDeletionConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 冲突类型：ACTIVE_ORDER（活跃订单）或 SOLD_SEATS（已售座位） */
    private final String conflictType;
    /** 受影响数量（订单数或座位数） */
    private final int count;

    public FlightDeletionConflictException(String conflictType, int count) {
        super("航班删除冲突: " + conflictType + " count=" + count);
        this.conflictType = conflictType;
        this.count = count;
    }

    public String getConflictType() {
        return conflictType;
    }

    public int getCount() {
        return count;
    }
}
