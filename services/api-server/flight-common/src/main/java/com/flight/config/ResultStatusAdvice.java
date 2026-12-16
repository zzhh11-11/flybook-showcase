package com.flight.config;

import com.flight.dto.response.Result;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 让 {@link Result#code} 与真实 HTTP 状态码保持一致。
 *
 * <p>背景：控制器里有大量 {@code return Result.fail("...")}。{@code Result.fail(String)}
 * 用的是默认业务码 500，而方法上通常没有 {@code @ResponseStatus}，于是 Spring MVC 保持
 * HTTP 200。结果就是「客户端参数错误」被表达成「HTTP 200 + body.code=500」——监控按
 * HTTP 状态统计时看不到失败，前端 axios 的 error 分支也不触发（{@code client.ts} 只对
 * 4xx/5xx 走 reject），调用方必须额外检查 body 才能发现错误。
 *
 * <p>逐个修改 40 多处调用点既容易漏、又会把业务码语义搅乱，所以在响应写出前统一兜底：
 * 仅当 HTTP 状态仍是 200 而 body.code 落在 4xx/5xx 区间时，才把 HTTP 状态改成对应值。
 * 已经显式设置了状态码的响应（例如 {@code Result.fail(HttpStatus.NOT_FOUND.value(), ...)}
 * 配合 {@code @ResponseStatus}，或 {@code ResponseEntity}）不受影响 —— 此时状态码不是 200，
 * 本切面直接放行。
 *
 * <p>注意业务码与 HTTP 状态并非一一对应：{@code ErrorCode} 里还有 1001/2001/5001 这类
 * 四位业务码。它们不属于 HTTP 状态语义，保持原样（HTTP 仍为 200），避免把业务错误码
 * 误读成 HTTP 状态。
 */
@RestControllerAdvice
public class ResultStatusAdvice implements ResponseBodyAdvice<Object> {

    /** 最小的 HTTP 错误状态码（400 Bad Request）。 */
    private static final int MIN_HTTP_ERROR_STATUS = 400;

    /** HTTP 状态码上界（599）。600 及以上不是 HTTP 状态。 */
    private static final int MAX_HTTP_STATUS = 599;

    @Override
    public boolean supports(MethodParameter returnType, Class converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body,
                                  MethodParameter returnType,
                                  MediaType selectedContentType,
                                  Class selectedConverterType,
                                  ServerHttpRequest request,
                                  ServerHttpResponse response) {
        if (!(body instanceof Result<?> result)) {
            return body;
        }
        if (!(response instanceof ServletServerHttpResponse servletResponse)) {
            return body;
        }

        int currentStatus = servletResponse.getServletResponse().getStatus();
        // 只在「框架默认 200、但 body 表达了错误」时纠正；显式设过状态的响应不动。
        if (currentStatus != HttpStatus.OK.value()) {
            return body;
        }

        int code = result.getCode();
        HttpStatus mapped = toHttpStatus(code);
        if (mapped != null) {
            servletResponse.getServletResponse().setStatus(mapped.value());
        }
        return body;
    }

    /**
     * 只映射真正的 HTTP 状态码区间（400-599）。四位业务码（1001、2001、5001…）返回 null，
     * 表示「不是 HTTP 状态，别动」。
     */
    private static HttpStatus toHttpStatus(int code) {
        if (code < MIN_HTTP_ERROR_STATUS || code > MAX_HTTP_STATUS) {
            return null;
        }
        HttpStatus resolved = HttpStatus.resolve(code);
        return resolved != null ? resolved : HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
