package com.flight.exception;

/**
 * Business exception used when an external AI/ML service returns an error
 * response or an otherwise unrecoverable failure. Callers should convert this
 * to a user-friendly {@code Result.fail} response.
 */
public class AiServiceException extends RuntimeException {

    public AiServiceException(String message) {
        super(message);
    }

    public AiServiceException(String message, Throwable cause) {
        super(message, cause);
    }
}
