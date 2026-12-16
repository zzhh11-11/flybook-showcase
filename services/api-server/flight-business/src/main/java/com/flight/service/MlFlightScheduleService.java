package com.flight.service;

import com.flight.entity.Flight;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Calls the AI server's ML prediction endpoints to generate flight schedules.
 *
 * The AI server provides:
 *   GET /api/ml/generate-schedule?route=FROM-TO&start=YYYY-MM-DD&end=YYYY-MM-DD
 *   Returns: { route, dates: [{date, weekday, flying_prob, is_flying, is_holiday}], count }
 *
 * This service calls the ML endpoint, extracts flying dates, and delegates
 * to LocalFlightService to generate actual Flight entities.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MlFlightScheduleService {

    private final RestTemplate restTemplate;
    private final LocalFlightService localFlightService;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String aiBaseUrl;

    /**
     * Generate flights for a route on a specific date, using ML prediction
     * to determine if the route operates on that date.
     *
     * @return list of Flight entities, or null if ML is unavailable
     */
    @SuppressWarnings("unchecked")
    public List<Flight> generateFlights(String date, String from, String to) {
        try {
            LocalDate searchDate = LocalDate.parse(date);
            String startDate = searchDate.minusDays(1).toString();
            String endDate = searchDate.plusDays(1).toString();
            String route = from.toUpperCase(Locale.ROOT) + "-" + to.toUpperCase(Locale.ROOT);

            String url = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/ml/generate-schedule")
                    .queryParam("route", route)
                    .queryParam("start", startDate)
                    .queryParam("end", endDate)
                    .toUriString();

            log.debug("ML schedule request: {}", url);
            Map<String, Object> response = restTemplate.getForObject(url, Map.class);

            if (response == null || !response.containsKey("dates")) {
                log.debug("ML: no schedule data for {}", route);
                return null;
            }

            List<Map<String, Object>> dates = (List<Map<String, Object>>) response.get("dates");
            if (dates == null || dates.isEmpty()) {
                log.debug("ML: empty schedule for {}", route);
                return null;
            }

            // Find the searched date in the response
            int flyingDays = 0;
            boolean fliesOnDate = false;
            for (Map<String, Object> day : dates) {
                String d = (String) day.get("date");
                Boolean flying = (Boolean) day.get("is_flying");
                if (Boolean.TRUE.equals(flying)) {
                    flyingDays++;
                    if (date.equals(d)) {
                        fliesOnDate = true;
                    }
                }
            }

            log.info("ML schedule for {}: {}/{} flying days, flies on {}: {}",
                    route, flyingDays, dates.size(), date, fliesOnDate);

            if (!fliesOnDate) {
                log.debug("ML: no flight on {} for {}, falling back", date, route);
                return null; // Let caller fall back to mock
            }

            // Generate actual flights using local flight generation
            List<Flight> flights = localFlightService.generateFlights(date, from, to, "ML");
            log.info("ML: generated {} flights for {} on {}", flights.size(), route, date);
            return flights;

        } catch (Exception e) {
            log.warn("ML prediction failed for {} -> {} on {}: {}",
                    from, to, date, e.getMessage());
            return null;
        }
    }

    /**
     * Get ML-predicted schedule summary for a route (for UI display).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getScheduleSummary(String from, String to, LocalDate start, LocalDate end) {
        try {
            String route = from.toUpperCase(Locale.ROOT) + "-" + to.toUpperCase(Locale.ROOT);
            String url = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/ml/generate-schedule")
                    .queryParam("route", route)
                    .queryParam("start", start.toString())
                    .queryParam("end", end.toString())
                    .toUriString();

            return restTemplate.getForObject(url, Map.class);
        } catch (Exception e) {
            log.warn("ML schedule summary failed for {}: {}", from + "-" + to, e.getMessage());
            return null;
        }
    }
}