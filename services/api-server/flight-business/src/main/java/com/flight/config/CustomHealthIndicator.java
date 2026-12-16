package com.flight.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

/**
 * Enhanced health indicator that independently checks the health of
 * critical downstream dependencies: Database, Redis, and AI Service.
 *
 * Each component reports its own status. A single component failure
 * does not make the overall health DOWN -- only the affected component
 * is marked DOWN, and the aggregate status reflects the worst state.
 */
@Slf4j
@Component
public class CustomHealthIndicator implements HealthIndicator {

    private static final int MAX_ERROR_MESSAGE_LENGTH = 200;

    private final JdbcTemplate jdbcTemplate;
    private final RedisConnectionFactory redisConnectionFactory;
    private final RestTemplate restTemplate;
    private final String aiServiceBaseUrl;
    private final int aiServiceTimeout;

    public CustomHealthIndicator(
            JdbcTemplate jdbcTemplate,
            RedisConnectionFactory redisConnectionFactory,
            RestTemplate restTemplate,
            @Value("${ai.service.base-url:http://localhost:8000}") String aiServiceBaseUrl,
            @Value("${ai.service.connect-timeout:5000}") int aiServiceTimeout) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisConnectionFactory = redisConnectionFactory;
        this.restTemplate = restTemplate;
        this.aiServiceBaseUrl = aiServiceBaseUrl;
        this.aiServiceTimeout = aiServiceTimeout;
    }

    @Override
    public Health health() {
        Health.Builder builder = new Health.Builder();

        Health dbHealth = checkDatabase();
        Health redisHealth = checkRedis();
        Health aiHealth = checkAiService();

        // Aggregate: if any component is DOWN, overall is DOWN
        // If any is UNKNOWN and none are DOWN, overall is UNKNOWN
        // Otherwise, overall is UP
        boolean anyDown = isDown(dbHealth) || isDown(redisHealth) || isDown(aiHealth);
        boolean anyUnknown = isUnknown(dbHealth) || isUnknown(redisHealth) || isUnknown(aiHealth);

        if (anyDown) {
            builder.down();
        } else if (anyUnknown) {
            builder.unknown();
        } else {
            builder.up();
        }

        builder.withDetail("database", dbHealth);
        builder.withDetail("redis", redisHealth);
        builder.withDetail("aiService", aiHealth);

        return builder.build();
    }

    private Health checkDatabase() {
        try {
            // Execute a lightweight query: SELECT 1 to verify connectivity
            Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            if (result != null && result == 1) {
                return Health.up()
                        .withDetail("ping", "OK")
                        .withDetail("query", "SELECT 1 returned " + result)
                        .build();
            }
            return Health.unknown()
                    .withDetail("ping", "UNEXPECTED")
                    .withDetail("message", "SELECT 1 returned null or unexpected value")
                    .build();
        } catch (DataAccessException e) {
            log.warn("Database health check failed: {}", e.getMessage());
            return Health.down()
                    .withDetail("ping", "FAILED")
                    .withDetail("error", truncateMessage(e))
                    .build();
        }
    }

    private Health checkRedis() {
        var connection = redisConnectionFactory.getConnection();
        try {
            String pong = connection.ping();
            if ("PONG".equals(pong)) {
                return Health.up()
                        .withDetail("ping", "PONG")
                        .build();
            }
            return Health.unknown()
                    .withDetail("ping", "UNEXPECTED_RESPONSE")
                    .withDetail("response", pong)
                    .build();
        } catch (Exception e) {
            log.warn("Redis health check failed: {}", e.getMessage());
            return Health.down()
                    .withDetail("ping", "FAILED")
                    .withDetail("error", truncateMessage(e))
                    .build();
        } finally {
            try {
                connection.close();
            } catch (Exception e) {
                log.debug("Failed to close Redis connection during health check: {}", e.getMessage());
            }
        }
    }

    private Health checkAiService() {
        try {
            String healthUrl = aiServiceBaseUrl + "/health";
            String response = restTemplate.getForObject(healthUrl, String.class);
            return Health.up()
                    .withDetail("url", healthUrl)
                    .withDetail("response", response != null ? "OK" : "EMPTY")
                    .build();
        } catch (RestClientException e) {
            Throwable cause = e.getRootCause() != null ? e.getRootCause() : e;
            String errorType;
            if (cause instanceof ConnectException) {
                errorType = "CONNECTION_REFUSED";
            } else if (cause instanceof SocketTimeoutException) {
                errorType = "TIMEOUT";
            } else {
                errorType = cause.getClass().getSimpleName();
            }
            log.warn("AI service health check failed ({}): {}", errorType, cause.getMessage());
            return Health.down()
                    .withDetail("url", aiServiceBaseUrl + "/health")
                    .withDetail("errorType", errorType)
                    .withDetail("error", truncateMessage(e))
                    .build();
        }
    }

    private boolean isDown(Health health) {
        return health.getStatus().equals(org.springframework.boot.actuate.health.Status.DOWN);
    }

    private boolean isUnknown(Health health) {
        return health.getStatus().equals(org.springframework.boot.actuate.health.Status.UNKNOWN);
    }

    private String truncateMessage(Exception e) {
        String message = e.getMessage();
        if (message == null) {
            return e.getClass().getSimpleName();
        }
        return message.length() > MAX_ERROR_MESSAGE_LENGTH ? message.substring(0, MAX_ERROR_MESSAGE_LENGTH) + "..." : message;
    }
}
