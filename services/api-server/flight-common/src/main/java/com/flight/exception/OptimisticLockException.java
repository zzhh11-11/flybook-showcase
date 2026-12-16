package com.flight.exception;

/**
 * Thrown when an optimistic locking version conflict is detected,
 * indicating the entity was modified by another concurrent transaction.
 */
public class OptimisticLockException extends RuntimeException {
    public OptimisticLockException(String message) {
        super(message);
    }

    public OptimisticLockException() {
        super("数据已被其他操作修改，请刷新后重试");
    }
}
