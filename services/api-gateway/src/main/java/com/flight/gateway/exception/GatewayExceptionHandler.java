package com.flight.gateway.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * Gateway Exception Handler
 *
 * Catches unhandled exceptions and returns structured JSON error responses.
 *
 * Rate-limit exceptions (Spring Cloud Gateway RequestRateLimiter / RedisRateLimiter)
 * are handled by a dedicated branch that returns HTTP 429 + Retry-After header +
 * unified Result{code:429, message, data:null, trace_id} body, instead of falling
 * through to the generic 500 handler or being misclassified as a 503 fallback.
 */
@Slf4j
@Order(-1)
@Component
public class GatewayExceptionHandler implements ErrorWebExceptionHandler {

    private static final String RATE_LIMIT_MESSAGE = "请求过于频繁，请稍后重试";
    private static final String RETRY_AFTER_HEADER = "Retry-After";
    private static final String RETRY_AFTER_SECONDS = "1";
    private static final String TRACE_ID_HEADER = "X-Trace-Id";

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();

        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        String traceId = exchange.getRequest().getHeaders().getFirst(TRACE_ID_HEADER);
        if (traceId == null || traceId.isBlank()) {
            traceId = "unknown";
        }

        // Rate-limit path: must return 429 + Retry-After + unified Result body.
        // Checked before the generic handler so rate-limit signals are never
        // misclassified as 500/503 regardless of the exact exception type thrown
        // by RedisRateLimiter across Spring Cloud Gateway versions.
        if (isRateLimited(ex, response)) {
            return writeRateLimitResponse(response, traceId, ex, exchange);
        }

        HttpStatus status = determineStatus(ex);
        response.setStatusCode(status);

        String message = sanitizeMessage(ex.getMessage());
        String errorType = ex.getClass().getSimpleName();

        String body = String.format(
                "{\"code\":%d,\"message\":\"%s\",\"error\":\"%s\",\"trace_id\":\"%s\"}",
                status.value(),
                message,
                errorType,
                traceId
        );

        log.error("Gateway exception: status={}, error={}, path={}, trace_id={}",
                status.value(), errorType, exchange.getRequest().getURI().getPath(), traceId, ex);

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    /**
     * Detect rate-limit signals from multiple sources to be robust against
     * Spring Cloud Gateway version differences:
     *  1. Response status already set to 429 by RedisRateLimiter before throwing
     *  2. UnsupportedOperationException carrying a "rate limit" message (classic behavior)
     *  3. ResponseStatusException with 429 status (newer behavior)
     *  4. Cause chain wrapping a ResponseStatusException with 429
     */
    private boolean isRateLimited(Throwable ex, ServerHttpResponse response) {
        HttpStatusCode current = response.getStatusCode();
        if (current != null && current.value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
            return true;
        }
        if (ex instanceof UnsupportedOperationException
                && ex.getMessage() != null
                && ex.getMessage().toLowerCase().contains("rate limit")) {
            return true;
        }
        if (isResponseStatus429(ex)) {
            return true;
        }
        Throwable cause = ex.getCause();
        if (cause != null && cause != ex && isResponseStatus429(cause)) {
            return true;
        }
        return false;
    }

    private boolean isResponseStatus429(Throwable ex) {
        if (ex instanceof ResponseStatusException) {
            return ((ResponseStatusException) ex).getStatusCode().value() == HttpStatus.TOO_MANY_REQUESTS.value();
        }
        return false;
    }

    private Mono<Void> writeRateLimitResponse(ServerHttpResponse response, String traceId,
                                              Throwable ex, ServerWebExchange exchange) {
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().set(RETRY_AFTER_HEADER, RETRY_AFTER_SECONDS);

        String body = String.format(
                "{\"code\":429,\"message\":\"%s\",\"data\":null,\"trace_id\":\"%s\"}",
                RATE_LIMIT_MESSAGE,
                traceId
        );

        log.warn("Rate limit triggered: path={}, trace_id={}, exception={}",
                exchange.getRequest().getURI().getPath(), traceId, ex.getClass().getSimpleName());

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    private HttpStatus determineStatus(Throwable ex) {
        if (ex instanceof NotFoundException) {
            return HttpStatus.NOT_FOUND;
        }
        if (ex instanceof ResponseStatusException) {
            return HttpStatus.valueOf(((ResponseStatusException) ex).getStatusCode().value());
        }
        if (ex.getCause() instanceof ResponseStatusException) {
            return HttpStatus.valueOf(((ResponseStatusException) ex.getCause()).getStatusCode().value());
        }
        if (ex.getCause() instanceof java.net.ConnectException) {
            return HttpStatus.BAD_GATEWAY;
        }
        if (ex.getCause() instanceof java.util.concurrent.TimeoutException) {
            return HttpStatus.GATEWAY_TIMEOUT;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private String sanitizeMessage(String message) {
        if (message == null) {
            return "An unexpected error occurred";
        }
        // Remove potential sensitive information
        message = message.replaceAll("[\r\n]+", " ");
        if (message.length() > 200) {
            message = message.substring(0, 200) + "...";
        }
        return message;
    }
}
