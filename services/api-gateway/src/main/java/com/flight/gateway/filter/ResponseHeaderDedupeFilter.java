package com.flight.gateway.filter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 对 CORS 响应头去重（保留第一个值，等价于内置过滤器的 RETAIN_FIRST 策略）。
 *
 * <p><b>为什么不用内置的 {@code DedupeResponseHeader} 过滤器：</b>
 * 反编译 spring-cloud-gateway-server-4.1.2 的
 * {@code DedupeResponseHeaderGatewayFilterFactory$1} 可见其结构为
 * {@code chain.filter(exchange).then(Mono.fromRunnable(... -> getResponse().getHeaders() ...))}，
 * 即在过滤器链的<b>后置阶段</b>操作响应头，且<b>没有 isCommitted 判断</b>
 * （字节码中不存在该符号）。与 {@code RemoveResponseHeader} 属同一类缺陷：
 * 响应一旦已被提交（例如 RequestRateLimiter 返回 429 时），
 * {@code getHeaders()} 即为 {@code ReadOnlyHttpHeaders}，写操作会抛
 * {@code UnsupportedOperationException}，最终把干净的 429 变成空响应体的 500。
 *
 * <p>本实现改用 {@code beforeCommit}：回调在提交之前执行，此时 Header 仍可写。
 */
@Component
public class ResponseHeaderDedupeFilter implements GlobalFilter, Ordered {

    /** 需要去重的头。与原先 default-filters 中 DedupeResponseHeader 的参数保持一致。 */
    private static final String[] HEADERS_TO_DEDUPE = {
            "Access-Control-Allow-Credentials",
            "Access-Control-Allow-Origin",
    };

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return chain.filter(exchange);
        }
        response.beforeCommit(() -> {
            HttpHeaders headers = response.getHeaders();
            for (String name : HEADERS_TO_DEDUPE) {
                List<String> values = headers.get(name);
                // RETAIN_FIRST：多于一个值时只保留第一个，其余丢弃。
                if (values != null && values.size() > 1) {
                    headers.set(name, values.get(0));
                }
            }
            return Mono.empty();
        });
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        // 紧随 TraceIdFilter 与 ResponseHeaderStripFilter，尽早注册回调。
        return Ordered.HIGHEST_PRECEDENCE + 2;
    }
}
