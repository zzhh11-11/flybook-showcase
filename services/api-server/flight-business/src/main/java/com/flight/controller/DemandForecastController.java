package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.exception.AiServiceException;
import com.flight.service.DemandForecastService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Map;

/**
 * Demand forecast administration endpoints.
 * <p>
 * Delegates to {@link DemandForecastService} to fetch AI-driven passenger
 * demand predictions for a given route over a date range.
 * <p>
 * All endpoints require ADMIN role.
 */
@Slf4j
@RestController
@RequestMapping("/api/optimize")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class DemandForecastController {

    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_SERVICE_UNAVAILABLE = 503;
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd")
            .withResolverStyle(ResolverStyle.STRICT);

    private final DemandForecastService demandForecastService;

    /**
     * Convert AI service business exceptions into a user-friendly Result response.
     * Preserves HTTP 503 semantics so the frontend can show a "model training" message.
     */
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    @ExceptionHandler(AiServiceException.class)
    public Result<Void> handleAiServiceException(AiServiceException e) {
        log.warn("AI service error returned to client: {}", e.getMessage());
        return Result.fail(HTTP_SERVICE_UNAVAILABLE, e.getMessage());
    }

    /**
     * Predict passenger demand for a route over a date range.
     *
     * @param route     route key (e.g. "PEK-CAN")
     * @param startDate start of prediction window (YYYY-MM-DD)
     * @param endDate   end of prediction window (YYYY-MM-DD)
     * @return Result containing list of demand points, each with date, demand,
     *         lower_bound, upper_bound.
     */
    /**
     * Get the list of available routes for demand prediction.
     * Routes are discovered from the flights database (distinct departure-arrival pairs).
     */
    @GetMapping("/routes")
    public Result<List<Map<String, Object>>> getAvailableRoutes() {
        List<Map<String, Object>> routes = demandForecastService.getAvailableRoutes();
        return Result.ok(routes);
    }

    @GetMapping("/demand")
    public Result<List<Map<String, Object>>> predictDemand(
            @RequestParam("route") String route,
            @RequestParam("start_date") String startDate,
            @RequestParam("end_date") String endDate) {

        if (route == null || route.isBlank()) {
            return Result.fail(HTTP_BAD_REQUEST, "route 不能为空");
        }
        if (!isValidDate(startDate)) {
            return Result.fail(HTTP_BAD_REQUEST, "start_date 格式无效，应为 YYYY-MM-DD");
        }
        if (!isValidDate(endDate)) {
            return Result.fail(HTTP_BAD_REQUEST, "end_date 格式无效，应为 YYYY-MM-DD");
        }

        List<Map<String, Object>> predictions = demandForecastService.predictDemand(route, startDate, endDate);
        return Result.ok(predictions);
    }

    private boolean isValidDate(String date) {
        if (date == null || date.isBlank()) {
            return false;
        }
        try {
            DATE_FORMATTER.parse(date);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}