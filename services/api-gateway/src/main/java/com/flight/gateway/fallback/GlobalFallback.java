package com.flight.gateway.fallback;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * Global Fallback Handler
 *
 * Provides graceful degradation when services are unavailable.
 * Returns JSON error responses instead of generic error pages.
 */
@Slf4j
@Component
public class GlobalFallback {

    /**
     * Handle circuit breaker fallback for any route.
     */
    public Mono<Void> handleFallback(ServerWebExchange exchange, String routeId, Throwable cause) {
        log.error("Circuit breaker triggered for route: {}, cause: {}", routeId, cause.getMessage());

        // Determine which service is unavailable
        String serviceName = getServiceName(routeId);
        String message = getFallbackMessage(serviceName);

        exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        String body = String.format(
                "{\"code\":503,\"message\":\"%s\",\"data\":null,\"trace_id\":\"%s\"}",
                message,
                exchange.getRequest().getHeaders().getFirst("X-Trace-Id")
        );

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(
                reactor.core.publisher.Mono.just(
                        exchange.getResponse().bufferFactory().wrap(bytes)
                )
        );
    }

    private String getServiceName(String routeId) {
        if (routeId == null) {
            return "unknown";
        }
        switch (routeId.toLowerCase()) {
            case "api-server":
                return "API Service";
            case "ai-server":
                return "AI Service";
            default:
                return routeId;
        }
    }

    private String getFallbackMessage(String serviceName) {
        return String.format(
                "%s is currently unavailable. Please try again later or contact support if the problem persists.",
                serviceName
        );
    }
}
