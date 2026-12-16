package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Capacity optimization service that delegates to the Python AI service (port 8000).
 * <p>
 * Calls {@code POST /api/optimize/run} with a JSON body containing the date range
 * and fleet-hours budget.  Falls back to a safe zero-value response when the AI
 * service is unavailable.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CapacityOptimizer {

    private final RestTemplate restTemplate;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String baseUrl;

    /**
     * Run the capacity optimizer and return a structured result.
     *
     * @param startDate  start of the optimization window (YYYY-MM-DD)
     * @param endDate    end of the optimization window (YYYY-MM-DD)
     * @param fleetHours total fleet hours available (0 = use default)
     * @param strategy   solver strategy: currently informational only
     *                   (the AI service auto-selects ILP / GA / Greedy)
     * @return map with keys: total_flights, total_revenue, profit, load_factor, solver_used
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> optimize(String startDate, String endDate, int fleetHours, String strategy) {
        String url = baseUrl + "/api/optimize/run";

        // Build JSON request body matching the AI server's RunOptimizeRequest
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("start_date", startDate);
        requestBody.put("end_date", endDate);
        if (fleetHours > 0) {
            requestBody.put("fleet_hours", fleetHours);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);

        log.debug("Calling AI capacity optimizer: {} to {}, fleetHours={}, strategy={}",
                startDate, endDate, fleetHours, strategy);
        try {
            Map<String, Object> response = restTemplate.postForObject(url, entity, Map.class);
            if (response != null) {
                return response;
            }
        } catch (Exception e) {
            log.warn("AI optimizer failed for {} to {}, falling back: {}", startDate, endDate, e.getMessage());
        }

        // Safe zero-value fallback when AI service is unavailable
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("total_flights", 0);
        fallback.put("total_revenue", 0.0);
        fallback.put("profit", 0.0);
        fallback.put("load_factor", 0.0);
        fallback.put("solver_used", strategy != null ? strategy + " (fallback)" : "auto (fallback)");
        return fallback;
    }
}