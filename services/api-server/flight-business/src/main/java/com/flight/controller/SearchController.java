package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.mapper.FlightMapper;
import com.flight.service.SearchHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.flight.util.SecurityUtil.getCurrentUserId;

@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
public class SearchController {

    private static final int TOP_ROUTES_LIMIT = 20;

    private final SearchHistoryService searchHistoryService;
    private final FlightMapper flightMapper;

    @GetMapping("/history")
    public Result<List<Map<String, Object>>> getHistory() {
        Long userId = getCurrentUserId();
        return Result.ok(searchHistoryService.getRecentSearches(userId));
    }

    @GetMapping("/popular")
    public Result<List<Map<String, Object>>> getPopular() {
        return Result.ok(searchHistoryService.getPopularRoutes());
    }

    /**
     * Get top routes directly from flight data (independent of search history).
     * Returns the top 20 most-frequent routes among future flights.
     * Cached for 5 minutes — underlying flight data only changes via preloader cron.
     */
    @GetMapping("/top-routes")
    @org.springframework.cache.annotation.Cacheable(value = "popularRoutes", key = "'top20'")
    public Result<List<Map<String, Object>>> getTopRoutes() {
        List<Map<String, Object>> rows = flightMapper.selectPopularRoutes(TOP_ROUTES_LIMIT);
        List<Map<String, Object>> result = rows.stream()
                .map(row -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("from", row.get("fromCode"));
                    m.put("to", row.get("toCode"));
                    m.put("fromCity", row.get("fromCity"));
                    m.put("toCity", row.get("toCity"));
                    m.put("count", row.get("cnt"));
                    return m;
                }).collect(Collectors.toList());
        return Result.ok(result);
    }
}
