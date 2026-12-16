package com.flight.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 从所有响应中剥离敏感/指纹头（Server、X-Powered-By）。
 *
 * <p><b>为什么不用内置的 {@code RemoveResponseHeader} 过滤器：</b>
 * {@code RemoveResponseHeaderGatewayFilterFactory} 在过滤器链的后置阶段
 * （{@code chain.filter(exchange).then(...)}）直接调用 {@code response.getHeaders().remove(...)}。
 * 一旦响应已经提交，{@code getHeaders()} 返回的是 {@code ReadOnlyHttpHeaders}，
 * 该调用会抛 {@code java.lang.UnsupportedOperationException}。
 *
 * <p>实测故障链（400 VUs 压测，247 个错误）：
 * <pre>
 * 网关按 IP 限流返回 429 -> 响应提交 -> RemoveResponseHeader 后置阶段 remove()
 *   -> UnsupportedOperationException: null
 *      at org.springframework.http.ReadOnlyHttpHeaders.remove(ReadOnlyHttpHeaders.java:135)
 *   -> GatewayExceptionHandler 见 response.isCommitted() 为真，Mono.error(ex) 重新抛出
 *   -> 客户端收到「空响应体的 500」，而不是干净的 429 + Retry-After
 * </pre>
 *
 * <p>本实现改用 {@code ServerHttpResponse#beforeCommit}：回调在提交之前执行，
 * 此时 Header 仍可写，因此无论响应是否被限流器等提前提交都不会抛异常。
 */
@Component
public class ResponseHeaderStripFilter implements GlobalFilter, Ordered {

    /** 需要从响应中移除的头。 */
    private static final String[] HEADERS_TO_STRIP = {"Server", "X-Powered-By"};

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpResponse response = exchange.getResponse();
        // 已提交说明本次响应不再有可写的 Header，直接放行（不注册回调，避免二次提交相关异常）。
        if (response.isCommitted()) {
            return chain.filter(exchange);
        }
        // 必须在 chain.filter 之前注册：提交可能发生在链内（例如 RequestRateLimiter 返回 429）。
        response.beforeCommit(() -> {
            HttpHeaders headers = response.getHeaders();
            for (String name : HEADERS_TO_STRIP) {
                headers.remove(name);
            }
            return Mono.empty();
        });
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        // 紧随 TraceIdFilter(HIGHEST_PRECEDENCE) 之后，确保尽早注册 beforeCommit 回调。
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
