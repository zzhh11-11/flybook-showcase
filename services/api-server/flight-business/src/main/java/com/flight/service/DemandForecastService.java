package com.flight.service;

import com.flight.exception.AiServiceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Demand forecasting service that delegates to the Python AI service (port 8000).
 * <p>
 * Uses the AI service's ML pipeline (Prophet / MLP) to predict passenger demand
 * for a given route over a date range. Throws {@link AiServiceException} when
 * the AI service is unavailable so that empty results are not cached by
 * {@code @Cacheable}.
 * <p>
 * Also provides route discovery from the local flights database so the admin UI
 * can dynamically populate the route selector.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DemandForecastService {

    /** 提取错误信息时保留的响应体最大长度。 */
    private static final int MAX_ERROR_BODY_LENGTH = 200;

    private final RestTemplate restTemplate;
    private final JdbcTemplate jdbcTemplate;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String baseUrl;

    /**
     * Discover available routes from the flights database.
     * Returns distinct departure-arrival city pairs that have non-archived flights.
     * Results are cached for 10 minutes.
     */
    @Cacheable(value = "demandRoutes", key = "'all'")
    public List<Map<String, Object>> getAvailableRoutes() {
        String sql = """
            SELECT DISTINCT
                CONCAT(dep.code, '-', arr.code) AS routeKey,
                dep.city AS departureCity,
                arr.city AS arrivalCity,
                dep.code AS departureCode,
                arr.code AS arrivalCode,
                COUNT(*) AS flightCount
            FROM flights f
            JOIN airports dep ON f.departure_airport_id = dep.id
            JOIN airports arr ON f.arrival_airport_id = arr.id
            WHERE f.is_archived = FALSE
            GROUP BY dep.code, arr.code, dep.city, arr.city
            ORDER BY flightCount DESC
            """;
        List<Map<String, Object>> routes = jdbcTemplate.queryForList(sql);
        log.debug("Discovered {} available routes from flights table", routes.size());
        return routes;
    }

    /**
     * Predict passenger demand for a route over a date range.
     * Results are cached for 5 minutes to avoid hammering the AI service.
     *
     * @param route     route key (e.g. "PEK-CAN")
     * @param startDate start of prediction window (YYYY-MM-DD)
     * @param endDate   end of prediction window (YYYY-MM-DD)
     * @return list of demand points, each with date, demand, lower_bound, upper_bound
     */
    @Cacheable(value = "demandPredictions", key = "#route + '_' + #startDate + '_' + #endDate")
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> predictDemand(String route, String startDate, String endDate) {
        String url = UriComponentsBuilder.fromHttpUrl(baseUrl + "/api/optimize/demand")
                .queryParam("route", route)
                .queryParam("start", startDate)
                .queryParam("end", endDate)
                .toUriString();

        log.debug("Calling AI demand forecast: route={}, {} to {}", route, startDate, endDate);
        try {
            Map<String, Object> response = restTemplate.getForObject(url, Map.class);
            if (response != null && response.containsKey("detail")) {
                String detail = String.valueOf(response.get("detail"));
                throw new AiServiceException(buildModelNotReadyMessage(detail));
            }
            Object raw = null;
            if (response != null && response.containsKey("predictions")) {
                raw = response.get("predictions");
            } else if (response != null && response.containsKey("data")) {
                raw = response.get("data");
            }
            if (raw instanceof List) {
                List<Map<String, Object>> predictions = (List<Map<String, Object>>) raw;
                return predictions.stream().map(this::normalizePrediction).toList();
            }
        } catch (HttpStatusCodeException e) {
            String body = e.getResponseBodyAsString();
            log.warn("AI demand forecast returned HTTP {} for route={}: {}", e.getStatusCode(), route, body);
            throw new AiServiceException(buildModelNotReadyMessage(body));
        } catch (ResourceAccessException e) {
            log.warn("AI demand forecast unavailable for route={}: {}", route, e.getMessage());
            throw new AiServiceException("需求预测服务不可用，请稍后重试: " + e.getMessage());
        } catch (AiServiceException e) {
            throw e;
        } catch (Exception e) {
            log.warn("AI demand forecast failed for route={}: {}", route, e.getMessage());
            throw new AiServiceException("需求预测服务调用失败: " + e.getMessage());
        }
        return Collections.emptyList();
    }

    /**
     * Translate AI service error bodies into a user-friendly message.
     * Detects the specific "model not trained" response so the UI can
     * prompt the user to wait / refresh.
     */
    private String buildModelNotReadyMessage(String body) {
        if (body == null) {
            return "需求预测服务暂时不可用，请稍后刷新";
        }
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("no forecaster selected") || lower.contains("call train_all")
                || lower.contains("train_all") || lower.contains("尚未训练") || lower.contains("模型")) {
            return "需求预测模型尚未训练完成，请稍后刷新";
        }
        return "需求预测服务错误: " + body.replace("\"", "'").substring(0, Math.min(body.length(), MAX_ERROR_BODY_LENGTH));
    }

    /**
     * Normalize AI service prediction keys so both legacy ({@code lower}/{@code upper})
     * and gRPC/frontend expected ({@code lower_bound}/{@code upper_bound}) keys exist.
     */
    private Map<String, Object> normalizePrediction(Map<String, Object> raw) {
        Map<String, Object> normalized = new java.util.LinkedHashMap<>(raw);
        normalized.putIfAbsent("date", normalized.getOrDefault("ds", ""));
        normalized.putIfAbsent("demand", normalized.getOrDefault("yhat", 0));
        Object lower = normalized.get("lower");
        if (lower == null) {
            lower = normalized.get("yhat_lower");
        }
        Object upper = normalized.get("upper");
        if (upper == null) {
            upper = normalized.get("yhat_upper");
        }
        if (lower != null) {
            normalized.put("lower_bound", lower);
        }
        if (upper != null) {
            normalized.put("upper_bound", upper);
        }
        return normalized;
    }
}