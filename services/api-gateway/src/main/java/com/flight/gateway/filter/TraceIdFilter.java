package com.flight.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * Trace ID Filter
 *
 * Generates or propagates a unique trace ID for each request.
 * The trace ID is used for distributed tracing across all services.
 *
 * If an X-Trace-Id header is present (from upstream service), it is preserved.
 * Otherwise, a new trace ID is generated in format: TRACE-{timestamp}-{random6}
 */
@Slf4j
@Component
public class TraceIdFilter implements GlobalFilter, Ordered {

    private static final String TRACE_ID_HEADER = "X-Trace-Id";
    private static final String TRACE_ID_PREFIX = "TRACE-";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();

        // Check if trace ID already exists (propagated from upstream)
        String rawTraceId = request.getHeaders().getFirst(TRACE_ID_HEADER);
        final String traceId = (rawTraceId != null && !rawTraceId.isBlank())
                ? rawTraceId
                : generateTraceId();

        // Log request entry
        final long timestamp = System.currentTimeMillis();
        log.info("[{}] --> {} {} (trace_id={})",
                timestamp,
                request.getMethod(),
                request.getURI().getPath(),
                traceId);

        // Inject trace ID into request headers
        ServerHttpRequest mutatedRequest = request.mutate()
                .header(TRACE_ID_HEADER, traceId)
                .build();

        // Log response on completion
        return chain.filter(exchange.mutate().request(mutatedRequest).build())
                .then(Mono.fromRunnable(() -> {
                    long duration = System.currentTimeMillis() - timestamp;
                    log.info("[{}] <-- {} {} (trace_id={}, status={}, duration={}ms)",
                            timestamp,
                            request.getMethod(),
                            request.getURI().getPath(),
                            traceId,
                            exchange.getResponse().getStatusCode(),
                            duration);
                }));
    }

    private String generateTraceId() {
        long timestamp = System.currentTimeMillis();
        String random = UUID.randomUUID().toString().substring(0, 6);
        return TRACE_ID_PREFIX + timestamp + "-" + random;
    }

    @Override
    public int getOrder() {
        // Run first to ensure trace ID is available for all other filters
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
