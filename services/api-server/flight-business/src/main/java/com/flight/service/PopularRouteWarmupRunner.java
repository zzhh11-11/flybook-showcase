package com.flight.service;

import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 热门航线缓存预热器。
 *
 * <p>系统启动后异步预加载 Top N 热门航线未来 K 天的航班缓存，
 * 避免首批用户查询时缓存未命中导致 DB 回源。</p>
 *
 * <p>配置项（application.yml）：</p>
 * <ul>
 *   <li>{@code flight.search.warmup.enabled}：是否启用预热（默认 true）</li>
 *   <li>{@code flight.search.warmup.top-routes}：预热航线数量（默认 20）</li>
 *   <li>{@code flight.search.warmup.days-ahead}：预热未来天数（默认 7）</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "flight.search.warmup.enabled", havingValue = "true", matchIfMissing = true)
public class PopularRouteWarmupRunner implements ApplicationRunner {

    /** 预热启动延迟毫秒数，等待依赖的缓存组件初始化完成。 */
    private static final long WARMUP_DELAY_MS = 10_000L;

    private final FlightMapper flightMapper;
    private final FlightService flightService;
    @Qualifier("eventExecutor")
    private final Executor eventExecutor;

    @Value("${flight.search.warmup.top-routes:20}")
    private int topRoutes;

    @Value("${flight.search.warmup.days-ahead:7}")
    private int daysAhead;

    @Override
    public void run(ApplicationArguments args) {
        eventExecutor.execute(this::warmup);
    }

    /**
     * 异步执行预热：查询 Top N 热门航线，对每条航线预加载未来 K 天的缓存。
     */
    private void warmup() {
        try {
            // 延迟 10 秒启动，等待 AirportCacheService 等依赖初始化完成
            Thread.sleep(WARMUP_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        long start = System.currentTimeMillis();
        List<Map<String, Object>> popularRoutes;
        try {
            popularRoutes = flightMapper.selectPopularRoutes(topRoutes);
        } catch (Exception e) {
            log.warn("Flight route warmup failed to load popular routes: {}", e.getMessage());
            return;
        }

        if (popularRoutes == null || popularRoutes.isEmpty()) {
            log.info("Flight route warmup skipped: no popular routes found");
            return;
        }

        int totalCached = 0;
        int totalFlights = 0;
        LocalDate today = LocalDate.now();

        for (Map<String, Object> route : popularRoutes) {
            String fromCode = (String) route.get("fromCode");
            String toCode = (String) route.get("toCode");
            if (fromCode == null || toCode == null || fromCode.equals(toCode)) {
                continue;
            }

            for (int d = 0; d < daysAhead; d++) {
                LocalDate date = today.plusDays(d);
                try {
                    com.flight.dto.request.SearchRequest req = new com.flight.dto.request.SearchRequest();
                    req.setFrom(fromCode);
                    req.setTo(toCode);
                    req.setDate(date.toString());
                    List<com.flight.dto.response.FlightVO> flights =
                            flightService.searchFlights(req, null, "departure_asc");
                    totalCached++;
                    totalFlights += flights.size();
                } catch (Exception e) {
                    log.debug("Warmup skipped for {}-{}-{}: {}", fromCode, toCode, date, e.getMessage());
                }
            }
        }

        log.info("Flight route warmup completed: {} routes x {} days = {} cache entries, {} flights, took {}ms",
                popularRoutes.size(), daysAhead, totalCached, totalFlights, System.currentTimeMillis() - start);
    }
}