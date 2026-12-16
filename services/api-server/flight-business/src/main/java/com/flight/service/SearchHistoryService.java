package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airport;
import com.flight.entity.SearchHistory;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.SearchHistoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchHistoryService {

    private final SearchHistoryMapper searchHistoryMapper;
    private final AirportMapper airportMapper;
    private final FlightMapper flightMapper;

    /** Limit for recent searches returned to the user. */
    /** 热门航线统计窗口天数。 */
    private static final int POPULAR_WINDOW_DAYS = 90;
    private static final int RECENT_SEARCHES_LIMIT = 5;
    /** Minimum distinct routes before falling back to flight data. */
    private static final int MIN_ROUTES_FOR_FALLBACK = 6;
    /** Number of valid routes to fetch from flights table for availability filtering and fallback. */
    private static final int VALID_ROUTE_LOOKUP_LIMIT = 60;
    /** Maximum number of popular routes returned. */
    private static final int POPULAR_ROUTES_LIMIT = 12;

    public void record(Long userId, String fromCode, String toCode, String flightNo) {
        // Prevent dirty data from entering search_history at the source.
        if (fromCode == null || toCode == null
                || fromCode.isBlank() || toCode.isBlank()
                || fromCode.equalsIgnoreCase(toCode)) {
            log.warn("Skipping invalid search history record: userId={}, {} -> {}",
                    userId, fromCode, toCode);
            return;
        }
        SearchHistory sh = new SearchHistory();
        sh.setUserId(userId);
        sh.setFromCode(fromCode.toUpperCase(Locale.ROOT));
        sh.setToCode(toCode.toUpperCase(Locale.ROOT));
        sh.setFlightNo(flightNo);
        sh.setSearchDate(LocalDate.now());
        sh.setCreatedAt(LocalDateTime.now());
        searchHistoryMapper.insert(sh);
    }

    public List<Map<String, Object>> getRecentSearches(Long userId) {
        List<SearchHistory> list = searchHistoryMapper.selectList(
                new LambdaQueryWrapper<SearchHistory>()
                        .eq(SearchHistory::getUserId, userId)
                        .isNotNull(SearchHistory::getFromCode)
                        .isNotNull(SearchHistory::getToCode)
                        .orderByDesc(SearchHistory::getCreatedAt)
                        .last("LIMIT 10"));
        return list.stream().map(h -> {
            Map<String, Object> m = new HashMap<>();
            m.put("from", h.getFromCode());
            m.put("to", h.getToCode());
            m.put("searchDate", h.getSearchDate().toString());
            return m;
        }).distinct().limit(RECENT_SEARCHES_LIMIT).collect(Collectors.toList());
    }

    /**
     * Get popular routes, combining search_history statistics with flight data
     * as a fallback when search history is sparse or contains invalid routes.
     *
     * Strategy:
     * 1. Count routes from search_history table
     * 2. Load valid routes from future flights with available seats
     * 3. Merge search-history routes and filter out routes with no available flights
     * 4. If fewer than 6 valid routes remain, supplement from flight data
     * 5. Batch-resolve airport city names to avoid N+1 queries
     * 6. Return top 12
     */
    /**
     * F-02 根治：sync = true 消除「缓存惊群（thundering herd）」。
     *
     * <p>原因：本方法使用常量 key，一旦缓存失效（TTL 5 分钟），
     * 所有并发请求会同时未命中并【各自】执行下面这组重查询
     * （search_history -> flights 聚合(约 170K 行) -> airports）。
     * 几十个并发重查询长时间各占一个数据库连接，足以耗尽 HikariCP 连接池并引发级联故障。
     *
     * <p>sync = true 后：并发未命中时只有【一个】线程真正执行方法体，
     * 其余线程在缓存键上等待并复用其计算结果 —— 该路径的并发 DB 占用从 N 降为 1，
     * 从根本上消除惊群。代价是未命中瞬间的并发调用方会短暂等待（而非各自打库），
     * 这正是本场景期望的行为。
     */
    @Cacheable(value = "popularRoutes", key = "'searchHistory12'", sync = true)
    public List<Map<String, Object>> getPopularRoutes() {
        // --- Step 1: Build route counts from search_history ---
        Map<String, Long> routeCount = new LinkedHashMap<>();

        List<SearchHistory> list = searchHistoryMapper.selectList(
                new LambdaQueryWrapper<SearchHistory>()
                        .isNotNull(SearchHistory::getFromCode)
                        .isNotNull(SearchHistory::getToCode)
                        .ge(SearchHistory::getCreatedAt, LocalDateTime.now().minusDays(POPULAR_WINDOW_DAYS))
                        .last("LIMIT 5000"));

        for (SearchHistory h : list) {
            String fromCode = h.getFromCode();
            String toCode = h.getToCode();
            // Skip invalid search entries: blank codes or departure == arrival
            if (fromCode == null || toCode == null
                    || fromCode.isBlank() || toCode.isBlank()
                    || fromCode.equalsIgnoreCase(toCode)) {
                continue;
            }
            String key = fromCode + "-" + toCode;
            routeCount.merge(key, 1L, Long::sum);
        }

        // Sort search-history routes by count descending
        List<Map.Entry<String, Long>> historyRoutes = routeCount.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .collect(Collectors.toList());

        // --- Step 2: Load valid routes from flight data (future flights with available seats) ---
        List<Map<String, Object>> validFlightRows = Collections.emptyList();
        Set<String> validRouteKeys = Collections.emptySet();
        try {
            List<Map<String, Object>> flightRows = flightMapper.selectPopularRoutes(VALID_ROUTE_LOOKUP_LIMIT);
            validFlightRows = flightRows == null ? Collections.emptyList() : flightRows;
            validRouteKeys = validFlightRows.stream()
                    .map(row -> (String) row.get("fromCode") + "-" + (String) row.get("toCode"))
                    .filter(key -> {
                        String[] parts = key.split("-");
                        return parts.length == 2
                                && !parts[0].isBlank() && !parts[1].isBlank()
                                && !parts[0].equalsIgnoreCase(parts[1]);
                    })
                    .collect(Collectors.toSet());
            log.debug("Loaded {} valid routes from flight data for filtering popular routes", validRouteKeys.size());
        } catch (Exception e) {
            log.warn("Failed to load valid routes from flight data, skipping availability filter: {}", e.getMessage());
        }

        // --- Step 3: Merge search-history routes ---
        // Use LinkedHashMap to preserve insertion order (search-history first)
        Map<String, Long> merged = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : historyRoutes) {
            merged.put(e.getKey(), e.getValue());
        }

        // --- Step 4: Filter out search-history routes with no available flights ---
        Map<String, Long> filtered = new LinkedHashMap<>();
        int removedInvalidRoutes = 0;
        for (Map.Entry<String, Long> e : merged.entrySet()) {
            if (validRouteKeys.contains(e.getKey())) {
                filtered.put(e.getKey(), e.getValue());
            } else {
                removedInvalidRoutes++;
            }
        }
        if (removedInvalidRoutes > 0) {
            log.warn("Filtered out {} search-history routes with no available flights", removedInvalidRoutes);
        }

        // --- Step 5: Supplement from flight data if below threshold ---
        if (filtered.size() < MIN_ROUTES_FOR_FALLBACK && !validFlightRows.isEmpty()) {
            for (Map<String, Object> row : validFlightRows) {
                String fromCode = (String) row.get("fromCode");
                String toCode = (String) row.get("toCode");
                // Skip invalid fallback routes: blank codes or departure == arrival
                if (fromCode == null || toCode == null
                        || fromCode.isBlank() || toCode.isBlank()
                        || fromCode.equalsIgnoreCase(toCode)) {
                    continue;
                }
                String key = fromCode + "-" + toCode;
                Long cnt = ((Number) row.get("cnt")).longValue();
                filtered.putIfAbsent(key, cnt);
                if (filtered.size() >= POPULAR_ROUTES_LIMIT) {
                    break;
                }
            }
            log.debug("Supplemented popular routes from flight data; now has {} routes", filtered.size());
        }

        // --- Step 6: Collect airport codes from final routes ---
        Set<String> allAirportCodes = new LinkedHashSet<>();
        for (String key : filtered.keySet()) {
            String[] parts = key.split("-");
            if (parts.length == 2) {
                allAirportCodes.add(parts[0]);
                allAirportCodes.add(parts[1]);
            }
        }

        // --- Step 7: Batch-resolve airport city names (eliminates N+1) ---
        Map<String, Airport> airportByCode = Collections.emptyMap();
        if (!allAirportCodes.isEmpty()) {
            List<Airport> airports = airportMapper.selectList(
                    new LambdaQueryWrapper<Airport>().in(Airport::getCode, allAirportCodes));
            airportByCode = airports.stream()
                    .collect(Collectors.toMap(Airport::getCode, a -> a, (a1, a2) -> a1));
        }

        // --- Step 8: Filter out routes with unknown airports and assemble result (top 12) ---
        Map<String, Airport> finalAirportByCode = airportByCode;
        return filtered.entrySet().stream()
                .filter(e -> {
                    String[] parts = e.getKey().split("-");
                    return parts.length == 2
                            && finalAirportByCode.containsKey(parts[0])
                            && finalAirportByCode.containsKey(parts[1]);
                })
                .limit(POPULAR_ROUTES_LIMIT)
                .map(e -> {
                    String[] parts = e.getKey().split("-");
                    Map<String, Object> m = new HashMap<>();
                    m.put("from", parts[0]);
                    m.put("to", parts[1]);
                    m.put("count", e.getValue());
                    Airport dep = finalAirportByCode.get(parts[0]);
                    Airport arr = finalAirportByCode.get(parts[1]);
                    m.put("fromCity", dep.getCity());
                    m.put("toCity", arr.getCity());
                    return m;
                }).collect(Collectors.toList());
    }
}