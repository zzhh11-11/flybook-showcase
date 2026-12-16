package com.flight.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class Result<T> {

    private static final int SUCCESS_CODE = 200;

    /**
     * {@link #fail(String)} 的默认业务码。
     *
     * <p>这里曾经是 500，但该重载的调用点绝大多数是「客户端传参不合法」——「date 不能为空」
     * 「图片大小不能超过 10MB」「座位ID列表不能为空」等。用 500 表达这些会让监控把用户输入
     * 错误统计成服务端故障，前端也会因为 5xx 触发自动重试（{@code client.ts} 对 GET/HEAD/
     * OPTIONS/PUT/DELETE 的 5xx 会重试），把一次参数错误放大成多次请求。
     *
     * <p>真正的服务端故障（例如邮件/短信网关发送失败）必须显式写 {@code Result.fail(500, ...)}。
     */
    private static final int DEFAULT_ERROR_CODE = 400;

    private int code;
    private String message;
    private T data;

    public static <T> Result<T> ok(T data) {
        return new Result<>(SUCCESS_CODE, "success", data);
    }

    public static <T> Result<T> ok(String message, T data) {
        return new Result<>(SUCCESS_CODE, message, data);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }

    public static <T> Result<T> fail(int code, String message, T data) {
        return new Result<>(code, message, data);
    }

    public static <T> Result<T> fail(String message) {
        return new Result<>(DEFAULT_ERROR_CODE, message, null);
    }
}
