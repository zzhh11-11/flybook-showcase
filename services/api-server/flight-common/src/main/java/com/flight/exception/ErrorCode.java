package com.flight.exception;

/**
 * Unified business error code enumeration.
 * Each constant maps a numeric code to a human-readable message.
 */
public enum ErrorCode {

    // ---- General ----
    SUCCESS(0, "成功"),
    BAD_REQUEST(400, "请求参数错误"),
    UNAUTHORIZED(401, "未登录或登录已过期"),
    FORBIDDEN(403, "权限不足"),
    NOT_FOUND(404, "资源不存在"),
    INTERNAL_ERROR(500, "服务器内部错误"),

    // ---- Order ----
    ORDER_NOT_FOUND(1001, "订单不存在"),
    ORDER_ALREADY_PAID(1002, "订单已支付"),
    ORDER_CANNOT_REFUND(1003, "订单不可退票"),

    // ---- Flight ----
    FLIGHT_NOT_FOUND(2001, "航班不存在"),
    FLIGHT_SOLD_OUT(2002, "航班已售罄"),
    SEAT_NOT_AVAILABLE(2003, "座位不可用"),

    // ---- Payment ----
    PAYMENT_FAILED(3001, "支付失败"),
    PAYMENT_TIMEOUT(3002, "支付超时"),

    // ---- Auth ----
    AUTH_TOKEN_EXPIRED(5001, "Token 已过期，请重新登录"),
    AUTH_TOKEN_INVALID(5002, "Token 无效"),
    AUTH_TOKEN_REVOKED(5003, "Token 已被吊销"),
    AUTH_CREDENTIALS_WRONG(5004, "邮箱或密码错误"),
    AUTH_EMAIL_EXISTS(5005, "该邮箱已被注册"),
    AUTH_USERNAME_EXISTS(5006, "用户名已存在"),

    // ---- User ----
    USER_NOT_FOUND(4001, "用户不存在"),

    // ---- Rate Limit ----
    RATE_LIMITED(429, "请求过于频繁");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
