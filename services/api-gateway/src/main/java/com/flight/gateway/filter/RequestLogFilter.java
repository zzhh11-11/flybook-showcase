package com.flight.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Map;

/**
 * Request Log Filter
 *
 * Logs structured request/response information for audit and debugging.
 * Outputs JSON-formatted logs compatible with ELK stack.
 */
@Slf4j
@Component
public class RequestLogFilter implements GlobalFilter, Ordered {

    private static final String TRACE_ID_HEADER = "X-Trace-Id";
    private static final String USER_ID_HEADER = "X-User-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startTime = System.currentTimeMillis();
        ServerHttpRequest request = exchange.getRequest();
        ServerHttpResponse response = exchange.getResponse();

        String traceId = request.getHeaders().getFirst(TRACE_ID_HEADER);
        String userId = request.getHeaders().getFirst(USER_ID_HEADER);
        String clientIp = getClientIp(request);

        // Log incoming request
        logRequest(request, traceId, userId, clientIp);

        // Log response on completion
        return chain.filter(exchange)
                .then(Mono.fromRunnable(() -> {
                    long duration = System.currentTimeMillis() - startTime;
                    logResponse(response, request, traceId, userId, clientIp, duration);
                }));
    }

    private void logRequest(ServerHttpRequest request, String traceId, String userId, String clientIp) {
        Map<String, Object> logData = new HashMap<>();
        logData.put("type", "request");
        logData.put("trace_id", traceId);
        logData.put("user_id", userId != null ? userId : "anonymous");
        logData.put("method", request.getMethod().name());
        logData.put("path", request.getURI().getPath());
        logData.put("query", request.getURI().getQuery());
        logData.put("client_ip", clientIp);
        logData.put("user_agent", request.getHeaders().getFirst("User-Agent"));
        logData.put("accept", request.getHeaders().getFirst("Accept"));

        log.info("REQUEST: {}", formatMap(logData));
    }

    private void logResponse(ServerHttpResponse response, ServerHttpRequest request,
                             String traceId, String userId, String clientIp, long duration) {
        Map<String, Object> logData = new HashMap<>();
        logData.put("type", "response");
        logData.put("trace_id", traceId);
        logData.put("user_id", userId != null ? userId : "anonymous");
        logData.put("method", request.getMethod().name());
        logData.put("path", request.getURI().getPath());
        logData.put("status", response.getStatusCode() != null ? response.getStatusCode().value() : 0);
        logData.put("client_ip", clientIp);
        logData.put("duration_ms", duration);
        logData.put("size", response.getHeaders().getContentLength());

        log.info("RESPONSE: {}", formatMap(logData));
    }

    private String getClientIp(ServerHttpRequest request) {
        // Check common headers for proxy forwarding
        String[] headers = {
                "X-Forwarded-For",
                "X-Real-IP",
                "Proxy-Client-IP",
                "WL-Proxy-Client-IP",
                "HTTP_X_FORWARDED_FOR",
                "HTTP_X_FORWARDED",
                "HTTP_FORWARDED_FOR",
                "HTTP_FORWARDED"
        };

        for (String header : headers) {
            String ip = request.getHeaders().getFirst(header);
            if (ip != null && !ip.isEmpty() && !"unknown".equalsIgnoreCase(ip)) {
                // X-Forwarded-For may contain multiple IPs, take the first one
                return ip.split(",")[0].trim();
            }
        }
        return request.getRemoteAddress() != null ? request.getRemoteAddress().getAddress().getHostAddress() : "unknown";
    }

    private String formatMap(Map<String, Object> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!first) sb.append(",");
            sb.append("\"").append(entry.getKey()).append("\":");
            Object value = entry.getValue();
            if (value == null) {
                sb.append("null");
            } else if (value instanceof Number) {
                sb.append(value);
            } else {
                sb.append("\"").append(value.toString().replace("\"", "\\\"")).append("\"");
            }
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    @Override
    public int getOrder() {
        // Run after TraceIdFilter but before other filters
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
