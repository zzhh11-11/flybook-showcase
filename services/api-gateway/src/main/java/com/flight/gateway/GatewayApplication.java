package com.flight.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Flight Booking System - API Gateway
 *
 * Entry point for Spring Cloud Gateway providing:
 * - Unified authentication (JWT validation)
 * - Global rate limiting (Redis-based)
 * - CORS centralized management
 * - Distributed tracing (trace_id injection)
 * - Circuit breaker (Resilience4j)
 */
@SpringBootApplication
@EnableConfigurationProperties
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
