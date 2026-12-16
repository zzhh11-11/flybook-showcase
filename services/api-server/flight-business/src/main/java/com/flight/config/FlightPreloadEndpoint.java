package com.flight.config;

import com.flight.service.FlightDataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Actuator endpoint for manual flight preloading.
 *
 * <p>Path: {@code POST /actuator/flight-preload}</p>
 *
 * <p>Triggers ML-based flight generation for a specific route and date.
 * The actual preload runs asynchronously so the HTTP response returns
 * immediately while generation proceeds in the background.</p>
 */
@Slf4j
@Component
@Endpoint(id = "flightpreload")
@RequiredArgsConstructor
public class FlightPreloadEndpoint {

    private final FlightDataService flightDataService;

    /**
     * Trigger flight generation for a route and date.
     *
     * @param route route key in {@code FROM-TO} format (e.g. {@code CAN-SYX})
     * @param date  date in {@code YYYY-MM-DD} format (e.g. {@code 2026-07-03})
     * @return status map with accepted flag and message
     */
    @WriteOperation
    public Map<String, Object> preload(String route, String date) {
        doPreloadAsync(route, date);
        return Map.of(
                "accepted", true,
                "message", "Flight preload started asynchronously for " + route + " on " + date
        );
    }

    @Async("eventExecutor")
    public void doPreloadAsync(String route, String date) {
        try {
            log.info("Actuator triggered flight preload for {} on {}", route, date);
            String[] parts = route.split("-");
            if (parts.length != 2) {
                log.warn("Invalid route format: {}", route);
                return;
            }
            flightDataService.searchFlights(date, parts[0].trim(), parts[1].trim());
            log.info("Actuator triggered flight preload completed for {} on {}", route, date);
        } catch (Exception e) {
            log.error("Actuator triggered flight preload failed for {} on {}", route, date, e);
        }
    }
}