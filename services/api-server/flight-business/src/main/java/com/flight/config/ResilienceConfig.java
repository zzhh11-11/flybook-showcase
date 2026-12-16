package com.flight.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Resilience4j programmatic configuration.
 * Most settings are externalized to application.yml — these beans
 * provide additional programmatic defaults as a safety net.
 */
@Configuration
public class ResilienceConfig {

    private static final int SLIDING_WINDOW_SIZE = 10;
    private static final float FAILURE_RATE_THRESHOLD = 50;
    private static final int AI_WAIT_DURATION_SECONDS = 30;
    private static final int PAYMENT_WAIT_DURATION_SECONDS = 20;
    private static final int PERMITTED_CALLS_IN_HALF_OPEN = 3;

    @Bean
    public CircuitBreakerConfig aiServiceCircuitBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(SLIDING_WINDOW_SIZE)
                .failureRateThreshold(FAILURE_RATE_THRESHOLD)
                .waitDurationInOpenState(Duration.ofSeconds(AI_WAIT_DURATION_SECONDS))
                .permittedNumberOfCallsInHalfOpenState(PERMITTED_CALLS_IN_HALF_OPEN)
                .build();
    }

    @Bean
    public CircuitBreakerConfig paymentGatewayCircuitBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(SLIDING_WINDOW_SIZE)
                .failureRateThreshold(FAILURE_RATE_THRESHOLD)
                .waitDurationInOpenState(Duration.ofSeconds(PAYMENT_WAIT_DURATION_SECONDS))
                .permittedNumberOfCallsInHalfOpenState(PERMITTED_CALLS_IN_HALF_OPEN)
                .build();
    }
}
