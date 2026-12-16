package com.flight.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Request ID filter — ensures every request has a unique traceable ID.
 *
 * 1. Reads X-Request-ID from the incoming request header (if provided).
 * 2. Falls back to generating a UUID if no header is present.
 * 3. Sets the ID in SLF4J MDC so all log entries include it.
 * 4. Sets the X-Request-ID response header for downstream traceability.
 *
 * The MDC value is automatically picked up by the logging pattern
 * configured in logback-spring.xml ("[%X{traceId:-},%X{spanId:-}]").
 * When OpenTelemetry is active, traceId/spanId are set by the OTel agent;
 * this filter sets a separate application-level request ID that is
 * guaranteed to exist regardless of OTel configuration.
 */
@Component
@Order(1)
public class RequestIdFilter extends OncePerRequestFilter {

    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String MDC_KEY = "requestId";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        String requestId = request.getHeader(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }

        // Set MDC so logback pattern includes requestId in every log line
        MDC.put(MDC_KEY, requestId);

        // Set response header for downstream traceability
        response.setHeader(REQUEST_ID_HEADER, requestId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}