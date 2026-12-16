package com.flight.service;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Client for the AI service (port 8000).
 * Bridges the Java backend to the Python AI service for flight recommendations and weather.
 * <p>
 * Protected by Resilience4j:
 * <ul>
 *   <li>{@code @CircuitBreaker(name = "ai-service")} — opens after 50% failure rate,
 *       fails fast for 30s, then probes with 3 half-open calls.</li>
 *   <li>{@code @Bulkhead(name = "ai-service")} — limits concurrent calls to 5,
 *       rejecting excess with a 500ms max wait.</li>
 * </ul>
 * On circuit-open or bulkhead-full, fallback methods return rule-based defaults
 * so callers never receive a raw 500 error.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiServiceClient {

    private final RestTemplate restTemplate;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String baseUrl;

    // ------------------------------------------------------------------
    // Primary methods (protected by Resilience4j)
    // ------------------------------------------------------------------

    /**
     * Get flight recommendations for a route.
     *
     * @param fromCity departure city (Chinese name, e.g. "北京")
     * @param toCity   arrival city (Chinese name, e.g. "上海")
     * @return list of recommended flights, each containing flightNo, price, airline, reason
     */
    @CircuitBreaker(name = "ai-service", fallbackMethod = "getFlightRecommendationsFallback")
    @Bulkhead(name = "ai-service")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getFlightRecommendations(String fromCity, String toCity) {
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/flights/recommend")
                .queryParam("from_city", fromCity)
                .queryParam("to_city", toCity)
                .toUriString();

        log.debug("Calling AI service for flight recommendations: {} -> {}", fromCity, toCity);
        Map<String, Object> response = restTemplate.getForObject(url, Map.class);
        if (response != null && response.containsKey("data")) {
            Object data = response.get("data");
            if (data instanceof List) {
                return (List<Map<String, Object>>) data;
            }
        }
        log.warn("AI service returned unexpected format for recommendations: {} -> {}", fromCity, toCity);
        return Collections.emptyList();
    }

    /**
     * Get weather for a city.
     *
     * @param city city name (Chinese name, e.g. "北京")
     * @return map with city, temperature, condition, humidity, source
     */
    @CircuitBreaker(name = "ai-service", fallbackMethod = "getWeatherFallback")
    @Bulkhead(name = "ai-service")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getWeather(String city) {
        String url = baseUrl + "/api/weather/" + city;
        log.debug("Calling AI service for weather: {}", city);
        Map<String, Object> response = restTemplate.getForObject(url, Map.class);
        if (response != null) {
            return response;
        }
        return Collections.emptyMap();
    }

    // ------------------------------------------------------------------
    // Fallback methods (rule-based degraded responses)
    // ------------------------------------------------------------------

    /**
     * Fallback for {@link #getFlightRecommendations(String, String)}.
     * <p>
     * Returns rule-based recommendations when the AI service is unavailable:
     * simple heuristic that provides a degraded but functional response so
     * the frontend can still display something instead of a 500 error.
     * <p>
     * Rule: if the caller passes structured data (e.g., cached results), the
     * fallback would sort by price (ascending) and then by on-time rate
     * (descending).  When no cached data is available, returns a
     * degradation marker so the consumer can fall back to direct search.
     *
     * @param fromCity departure city
     * @param toCity   arrival city
     * @param t        the exception that triggered the fallback
     * @return rule-based fallback recommendation list (never null)
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getFlightRecommendationsFallback(
            String fromCity, String toCity, Throwable t) {

        log.warn("AI service fallback triggered for recommendations {} -> {}: {}",
                fromCity, toCity, t.getMessage());

        // Build a degradation marker so the consumer knows this is a fallback result.
        List<Map<String, Object>> fallbackList = new ArrayList<>();

        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("fallback", true);
        marker.put("source", "rule-based");
        marker.put("reason", "AI recommendation service is temporarily unavailable");
        marker.put("fromCity", fromCity);
        marker.put("toCity", toCity);
        marker.put("suggestion", "请使用直接搜索功能查找航班，或稍后重试");
        fallbackList.add(marker);

        return fallbackList;
    }

    /**
     * Fallback for {@link #getWeather(String)}.
     * <p>
     * Returns a minimal weather map with an "unavailable" marker when the
     * AI weather service is down.  The consumer can check for the
     * {@code fallback} key and display a graceful message.
     *
     * @param city city name
     * @param t    the exception that triggered the fallback
     * @return fallback weather map (never null)
     */
    public Map<String, Object> getWeatherFallback(String city, Throwable t) {
        log.warn("AI service fallback triggered for weather {}: {}", city, t.getMessage());

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("fallback", true);
        fallback.put("source", "rule-based");
        fallback.put("city", city);
        fallback.put("temperature", "N/A");
        fallback.put("condition", "unknown");
        fallback.put("humidity", "N/A");
        fallback.put("reason", "Weather service is temporarily unavailable");
        return fallback;
    }
}