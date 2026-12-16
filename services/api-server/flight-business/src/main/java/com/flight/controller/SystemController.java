package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.service.FlightDataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * System-level operations including AI service health, key-presence checks,
 * and admin proxies for the ML model management endpoints.
 * <p>
 * All endpoints require ADMIN role.  No endpoint ever returns the actual
 * API key values -- only boolean presence indicators.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SystemController {

    private final RestTemplate restTemplate;
    private final FlightDataService flightDataService;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String aiBaseUrl;

    /**
     * Check whether each AI provider key is configured and whether the AI
     * service itself is reachable.
     * <p>
     * Calls the AI service's {@code GET /health/keys} and {@code GET /health}
     * endpoints.  No plaintext keys are ever transmitted or logged.
     *
     * @return {@code Result} containing a map with boolean flags:
     *         {@code hasOpenAI}, {@code hasAnthropic}, {@code hasKimi},
     *         {@code aiServiceReachable}.
     */
    @GetMapping("/api/system/ai-key-status")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> aiKeyStatus() {
        Map<String, Object> status = new LinkedHashMap<>();

        // Default values -- assume nothing is available until proven otherwise
        status.put("hasOpenAI", false);
        status.put("hasAnthropic", false);
        status.put("hasKimi", false);
        status.put("aiServiceReachable", false);

        try {
            // Query key-presence endpoint (no actual key values are returned)
            @SuppressWarnings("unchecked")
            Map<String, Object> keyStatus = restTemplate.getForObject(
                    aiBaseUrl + "/health/keys", Map.class);

            if (keyStatus != null) {
                status.put("hasOpenAI", keyStatus.getOrDefault("hasOpenAI", false));
                status.put("hasAnthropic", keyStatus.getOrDefault("hasAnthropic", false));
                status.put("hasKimi", keyStatus.getOrDefault("hasKimi", false));
            }

            // Confirm the AI service is reachable via its standard health endpoint
            @SuppressWarnings("unchecked")
            Map<String, Object> health = restTemplate.getForObject(
                    aiBaseUrl + "/api/health", Map.class);

            status.put("aiServiceReachable",
                    health != null && "ok".equals(health.get("status")));

        } catch (RestClientException e) {
            log.warn("AI service health/key-status check failed: {}", e.getMessage());
            // Return default-false values on any connectivity failure
        }

        return Result.ok(status);
    }

    /**
     * Proxy to the AI service's {@code GET /api/ml/model-status} endpoint.
     * <p>
     * Returns the current ML model training status: {@code trained},
     * {@code flight_templates}, {@code route_models}, {@code last_trained}.
     *
     * @return {@code Result} wrapping the AI service's model-status payload.
     */
    @GetMapping("/api/admin/ml/status")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Object> mlModelStatus() {
        try {
            Object response = restTemplate.getForObject(
                    aiBaseUrl + "/api/ml/model-status", Object.class);
            return Result.ok(response);
        } catch (RestClientException e) {
            log.warn("ML model-status proxy failed: {}", e.getMessage());
            return Result.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), "ML 服务暂时不可用");
        }
    }

    /**
     * Proxy to the AI service's {@code POST /api/ml/train} endpoint.
     * <p>
     * Triggers a full retraining of the schedule template extractor and the
     * route probability model from the supplied CSV path.  The request body
     * is forwarded verbatim (expected field: {@code csv_path}).
     *
     * @param request the training request body (forwarded to the AI service).
     * @return {@code Result} wrapping the AI service's training response.
     */
    @PostMapping("/api/admin/ml/train")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Object> mlTrain(@RequestBody Map<String, Object> request) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(request, headers);

            ResponseEntity<Object> response = restTemplate.exchange(
                    aiBaseUrl + "/api/ml/train", HttpMethod.POST, entity, Object.class);
            return Result.ok(response.getBody());
        } catch (RestClientException e) {
            log.warn("ML train proxy failed: {}", e.getMessage());
            return Result.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), "ML 训练服务暂时不可用");
        }
    }

    /**
     * Proxy to the AI service's {@code GET /api/ml/schedule-probability} endpoint.
     * <p>
     * Returns the predicted probability that a flight operates on the given
     * route and date.
     *
     * @param route route key in {@code FROM-TO} format (e.g. {@code PEK-SHA}).
     * @param date  date in {@code YYYY-MM-DD} format.
     * @return {@code Result} wrapping the AI service's probability response.
     */
    @GetMapping("/api/admin/ml/schedule-probability")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Object> mlScheduleProbability(
            @RequestParam("route") String route,
            @RequestParam("date") String date) {
        try {
            String url = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/ml/schedule-probability")
                    .queryParam("route", route)
                    .queryParam("date", date)
                    .toUriString();
            Object response = restTemplate.getForObject(url, Object.class);
            return Result.ok(response);
        } catch (RestClientException e) {
            log.warn("ML schedule-probability proxy failed for {}: {}", route, e.getMessage());
            return Result.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), "ML 预测服务暂时不可用");
        }
    }

    /**
     * Proxy to the AI service's {@code GET /api/ml/generate-schedule} endpoint.
     * Generates a predicted flight schedule for a route within a date range.
     */
    @GetMapping("/api/admin/ml/generate-schedule")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Object> mlGenerateSchedule(
            @RequestParam("route") String route,
            @RequestParam("start") String start,
            @RequestParam("end") String end) {
        try {
            String url = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/ml/generate-schedule")
                    .queryParam("route", route)
                    .queryParam("start", start)
                    .queryParam("end", end)
                    .toUriString();
            Object response = restTemplate.getForObject(url, Object.class);
            return Result.ok(response);
        } catch (RestClientException e) {
            log.warn("ML generate-schedule proxy failed for {} [{}..{}]: {}", route, start, end, e.getMessage());
            return Result.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), "排班生成服务暂时不可用");
        }
    }

    /**
     * Proxy to the AI service's {@code GET /api/ml/data-stats} endpoint.
     * Returns training data and persisted model statistics.
     */
    @GetMapping("/api/admin/ml/data-stats")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Object> mlDataStats() {
        try {
            Object response = restTemplate.getForObject(aiBaseUrl + "/api/ml/data-stats", Object.class);
            return Result.ok(response);
        } catch (RestClientException e) {
            log.warn("ML data-stats proxy failed: {}", e.getMessage());
            return Result.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), "ML 数据统计服务暂时不可用");
        }
    }

    /**
     * Manually trigger ML-based flight generation for a specific route and date.
     * <p>
     * Runs asynchronously so the HTTP response returns immediately while the
     * potentially long generation process proceeds in the background.
     *
     * @param route route key in {@code FROM-TO} format (e.g. {@code CAN-SYX})
     * @param date  date in {@code YYYY-MM-DD} format (e.g. {@code 2026-07-03})
     * @return status map with accepted flag and message
     */
    @PostMapping("/api/admin/flight-preload")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> flightPreload(
            @RequestParam("route") String route,
            @RequestParam("date") String date) {
        String[] parts = route.split("-");
        if (parts.length != 2) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "Route must be in FROM-TO format, e.g. CAN-SYX");
        }
        String from = parts[0].trim().toUpperCase(Locale.ROOT);
        String to = parts[1].trim().toUpperCase(Locale.ROOT);

        CompletableFuture.runAsync(() -> {
            try {
                log.info("Admin triggered flight preload for {} -> {} on {}", from, to, date);
                flightDataService.searchFlights(date, from, to);
                log.info("Admin triggered flight preload completed for {} -> {} on {}", from, to, date);
            } catch (Exception e) {
                log.error("Admin triggered flight preload failed for {} -> {} on {}", from, to, date, e);
            }
        });

        Map<String, Object> status = new LinkedHashMap<>();
        status.put("accepted", true);
        status.put("message", "Flight preload started asynchronously for " + route + " on " + date);
        return Result.ok(status);
    }
}