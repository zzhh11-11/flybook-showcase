package com.flight.service;

import com.flight.dto.request.RouteOccupancyApplyRequest;
import com.flight.dto.response.RouteOccupancyDashboardVO;
import com.flight.dto.response.RouteOccupancySuggestionVO;
import com.flight.entity.Route;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.RouteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 航线客座率看板 + 班次调整建议服务。
 *
 * <p>把售卖实绩引入<b>人工决策链</b>：聚合近 N 天已起飞航班的客座率
 * （flight_seat_summary 预聚合表），按阈值给出 routes 表调整建议，管理员
 * 一键应用。刻意<b>不做自动反馈环</b>——应用动作经人工确认，防供需震荡与
 * 新航线冷启动悖论；数量杠杆的动态调节继续由价格通道（余票因子）承担。</p>
 *
 * <p>建议<b>不持久化</b>：每次实时计算（幂等、无状态），应用后刷新即重算
 * ——建议消失即"已采纳到位"的自然反馈。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RouteOccupancyService {

    private final FlightMapper flightMapper;
    private final RouteMapper routeMapper;
    private final RouteService routeService;

    /** 与 FlightCoverageFillTask 消费语义一致的全局默认（daily_min_flights=0 时生效）。 */
    @Value("${flight.sustainability.min-flights-per-route-day:5}")
    private int minFlightsPerRouteDay;

    /** 归一化后的默认统计窗口天数。 */
    private static final int DEFAULT_WINDOW_DAYS = 7;
    private static final DateTimeFormatter WINDOW_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final List<Integer> ALLOWED_WINDOW_DAYS = List.of(7, 14, 30);

    // 建议阈值（百分比）
    static final double NEAR_FULL_THRESHOLD = 95.0;
    static final double UPSELL_THRESHOLD = 85.0;
    static final double REDUCE_THRESHOLD = 30.0;
    static final int MIN_SAMPLE_FLIGHTS = 3;
    static final int MAX_DAILY_MIN = 15;
    static final int REDUCE_TARGET = 2;

    // ==================================================================
    // 看板
    // ==================================================================

    /**
     * 客座率看板：窗口内航线聚合（按客座率降序）+ 总体 KPI + 每航线建议类型 + 按日趋势。
     *
     * @param days 窗口天数，仅允许 7/14/30（非法值按 7 处理）
     */
    @Transactional(readOnly = true)
    public RouteOccupancyDashboardVO getDashboard(int days) {
        int windowDays = normalizeDays(days);
        LocalDateTime windowStart = LocalDateTime.now().minusDays(windowDays);
        LocalDateTime windowEnd = LocalDateTime.now();

        List<Map<String, Object>> summary = flightMapper.selectRouteOccupancySummary(windowStart, windowEnd);
        List<Map<String, Object>> trend = flightMapper.selectRouteOccupancyDailyTrend(windowStart, windowEnd);

        // routes 表索引：code 对 -> 行（判断表外航线 + 取当前 daily_min_flights/enabled）
        Map<String, Route> routeIndex = new HashMap<>();
        for (Route r : routeMapper.selectList(null)) {
            routeIndex.put(routeKey(r.getFromCode(), r.getToCode()), r);
        }

        // 趋势按航线分组（TreeMap 保证日期有序）
        Map<String, List<RouteOccupancyDashboardVO.DailyPoint>> trendByRoute = new HashMap<>();
        for (Map<String, Object> row : trend) {
            String key = routeKey((String) row.get("fromCode"), (String) row.get("toCode"));
            trendByRoute.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(RouteOccupancyDashboardVO.DailyPoint.builder()
                            .date(String.valueOf(row.get("depDate")))
                            .flightCount(toLong(row.get("flightCount")))
                            .totalSeats(toLong(row.get("totalSeats")))
                            .soldSeats(toLong(row.get("soldSeats")))
                            .occupancy(occ(toLong(row.get("soldSeats")), toLong(row.get("totalSeats"))))
                            .build());
        }

        List<RouteOccupancyDashboardVO.RouteItem> items = new ArrayList<>();
        long totalFlights = 0;
        long totalSeats = 0;
        long totalSold = 0;
        int suggestionCount = 0;

        for (Map<String, Object> row : summary) {
            String fromCode = (String) row.get("fromCode");
            String toCode = (String) row.get("toCode");
            long flightCount = toLong(row.get("flightCount"));
            long seats = toLong(row.get("totalSeats"));
            long sold = toLong(row.get("soldSeats"));
            BigDecimal occupancy = occ(sold, seats);

            Route route = routeIndex.get(routeKey(fromCode, toCode));
            int effectiveMin = route != null ? effectiveMinWithDefault(route) : 0;

            String type = judgeSuggestion(flightCount, seats, sold, windowDays, effectiveMin,
                    route != null, route == null || Boolean.TRUE.equals(route.getEnabled()));

            totalFlights += flightCount;
            totalSeats += seats;
            totalSold += sold;
            if (!"NONE".equals(type)) {
                suggestionCount++;
            }

            items.add(RouteOccupancyDashboardVO.RouteItem.builder()
                    .routeId(route != null ? route.getId() : null)
                    .fromCode(fromCode)
                    .toCode(toCode)
                    .routeManaged(route != null)
                    .enabled(route != null ? route.getEnabled() : null)
                    .currentDailyMinFlights(route != null ? route.getDailyMinFlights() : null)
                    .effectiveDailyMinFlights(route != null ? effectiveMin : null)
                    .flightCount(flightCount)
                    .totalSeats(seats)
                    .soldSeats(sold)
                    .occupancy(occupancy)
                    .suggestionType(type)
                    .trend(trendByRoute.getOrDefault(routeKey(fromCode, toCode), List.of()))
                    .build());
        }

        // 按客座率降序（运营关注点前置）
        items.sort(Comparator.comparing(RouteOccupancyDashboardVO.RouteItem::getOccupancy).reversed());

        return RouteOccupancyDashboardVO.builder()
                .windowDays(windowDays)
                .windowStart(windowStart.format(WINDOW_FMT))
                .totalRoutes((long) items.size())
                .totalFlights(totalFlights)
                .totalSeats(totalSeats)
                .totalSold(totalSold)
                .overallOccupancy(occ(totalSold, totalSeats))
                .suggestionCount(suggestionCount)
                .routes(items)
                .build();
    }

    // ==================================================================
    // 建议器
    // ==================================================================

    /**
     * 建议列表（实时计算）：仅返回 type != NONE 的航线，UPSELL/REDUCE 携带动作。
     */
    @Transactional(readOnly = true)
    public List<RouteOccupancySuggestionVO> getSuggestions(int days) {
        RouteOccupancyDashboardVO dashboard = getDashboard(days);
        List<RouteOccupancySuggestionVO> result = new ArrayList<>();
        for (RouteOccupancyDashboardVO.RouteItem item : dashboard.getRoutes()) {
            if ("NONE".equals(item.getSuggestionType())) {
                continue;
            }
            BigDecimal avgDaily = BigDecimal.valueOf(item.getFlightCount())
                    .divide(BigDecimal.valueOf(dashboard.getWindowDays()), 2, RoundingMode.HALF_UP);
            var builder = RouteOccupancySuggestionVO.builder()
                    .routeId(item.getRouteId())
                    .fromCode(item.getFromCode())
                    .toCode(item.getToCode())
                    .type(item.getSuggestionType())
                    .occupancy(item.getOccupancy())
                    .avgDailyFlights(avgDaily)
                    .currentEffectiveMin(item.getEffectiveDailyMinFlights());

            switch (item.getSuggestionType()) {
                case "NEAR_FULL" -> builder
                        .reason(String.format("近 %d 天客座率 %s，存在售罄风险",
                                dashboard.getWindowDays(), item.getOccupancy()))
                        .actions(List.of());
                case "UPSELL" -> {
                    int suggested = upsellValue(item.getFlightCount(), dashboard.getWindowDays(),
                            item.getEffectiveDailyMinFlights());
                    builder
                            .suggestedValue(suggested)
                            .reason(String.format("近 %d 天客座率 %s（日均 %.1f 班），建议将每日最少航班调至 %d",
                                    dashboard.getWindowDays(), item.getOccupancy(),
                                    avgDaily.doubleValue(), suggested))
                            .actions(List.of(RouteOccupancySuggestionVO.ActionItem.builder()
                                    .action("SET_DAILY_MIN")
                                    .value(suggested)
                                    .label("调整每日最少航班为 " + suggested)
                                    .build()));
                }
                case "REDUCE" -> {
                    List<RouteOccupancySuggestionVO.ActionItem> actions = new ArrayList<>();
                    if (item.getEffectiveDailyMinFlights() != null
                            && item.getEffectiveDailyMinFlights() > REDUCE_TARGET) {
                        actions.add(RouteOccupancySuggestionVO.ActionItem.builder()
                                .action("SET_DAILY_MIN")
                                .value(REDUCE_TARGET)
                                .label("降频至每日 " + REDUCE_TARGET + " 班")
                                .build());
                    }
                    if (!Boolean.FALSE.equals(item.getEnabled())) {
                        actions.add(RouteOccupancySuggestionVO.ActionItem.builder()
                                .action("DISABLE")
                                .value(null)
                                .label("停用航线（停止生成新航班）")
                                .build());
                    }
                    builder
                            .reason(String.format("近 %d 天客座率仅 %s（日均 %.1f 班），供给明显过剩",
                                    dashboard.getWindowDays(), item.getOccupancy(),
                                    avgDaily.doubleValue()))
                            .actions(actions);
                }
                default -> { /* NONE 已跳过 */ }
            }
            result.add(builder.build());
        }
        return result;
    }

    // ==================================================================
    // 应用建议（执行端复用 RouteService，自带缓存失效）
    // ==================================================================

    /**
     * 应用一条建议：SET_DAILY_MIN（value clamp [1,15]）或 DISABLE。
     * 审计由 Controller 层 logAudit 完成（模式同 routes 端点组）。
     *
     * @return 更新后的 routes 行
     */
    @Transactional
    public Route applySuggestion(RouteOccupancyApplyRequest req) {
        Route route = routeMapper.selectById(req.routeId());
        if (route == null) {
            throw new ResourceNotFoundException("航线（或为 routes 表外航线，无法应用）");
        }
        switch (req.action()) {
            case "SET_DAILY_MIN" -> {
                int value = Math.min(Math.max(req.value() != null ? req.value() : 1, 1), MAX_DAILY_MIN);
                Route updated = routeService.update(route.getId(), null, value, null);
                log.info("Occupancy suggestion applied: route {}-{} dailyMinFlights -> {}",
                        route.getFromCode(), route.getToCode(), value);
                return updated;
            }
            case "DISABLE" -> {
                routeService.updateStatus(route.getId(), false);
                log.info("Occupancy suggestion applied: route {}-{} disabled",
                        route.getFromCode(), route.getToCode());
                return routeMapper.selectById(route.getId());
            }
            default -> throw new BadRequestException("不支持的动作: " + req.action()
                    + "（可选 SET_DAILY_MIN / DISABLE）");
        }
    }

    // ==================================================================
    // 建议引擎（纯函数，单测主战场）
    // ==================================================================

    /**
     * 建议类型判定（纯函数）。
     *
     * @param flightCount  窗口航班数（样本）
     * @param totalSeats   窗口总座位（0 = 无有效舱位数据）
     * @param soldSeats    窗口已售座位
     * @param days         窗口天数
     * @param effectiveMin 当前生效每日最少航班数（表外航线传 0）
     * @param managed      是否被 routes 表管理（表外航线不给动作型建议）
     * @param enabled      航线是否启用（表外航线视为 true 以允许 NEAR_FULL 提示）
     * @return NONE / NEAR_FULL / UPSELL / REDUCE
     */
    static String judgeSuggestion(long flightCount, long totalSeats, long soldSeats,
                                  int days, int effectiveMin, boolean managed, boolean enabled) {
        if (flightCount < MIN_SAMPLE_FLIGHTS || totalSeats <= 0 || days <= 0) {
            return "NONE";
        }
        double occ = soldSeats * 100.0 / totalSeats;
        if (occ >= NEAR_FULL_THRESHOLD) {
            // 售罄风险：仅高亮，无动作（比 UPSELL 高一档的提示）
            return "NEAR_FULL";
        }
        if (occ >= UPSELL_THRESHOLD) {
            if (!managed || !enabled) {
                return "NONE";
            }
            return upsellValue(flightCount, days, effectiveMin) > effectiveMin ? "UPSELL" : "NONE";
        }
        if (occ <= REDUCE_THRESHOLD) {
            if (!managed) {
                return "NONE";
            }
            // 已停用且降频也无空间 -> 无新动作可给
            boolean canReduce = enabled || effectiveMin > REDUCE_TARGET;
            return canReduce ? "REDUCE" : "NONE";
        }
        return "NONE";
    }

    /**
     * UPSELL 建议值：max(ceil(日均航班)+2, 当前生效值+1) 再封顶 MAX_DAILY_MIN。
     * 纯函数。返回值 <= effectiveMin 时调用方应视为无建议（UPSELL 判 NONE）
     * ——effectiveMin 已达 MAX_DAILY_MIN 时本方法返回值等于 effectiveMin。
     */
    static int upsellValue(long flightCount, int days, int effectiveMin) {
        int suggested = Math.max((int) Math.ceil(flightCount * 1.0 / days) + 2, effectiveMin + 1);
        return Math.min(suggested, MAX_DAILY_MIN);
    }

    /** 生效值：行值 >0 用行值，否则用全局默认（与 FlightCoverageFillTask 消费语义一致）。 */
    private int effectiveMinWithDefault(Route route) {
        return route.getDailyMinFlights() != null && route.getDailyMinFlights() > 0
                ? route.getDailyMinFlights()
                : minFlightsPerRouteDay;
    }

    // ==================================================================
    // 内部
    // ==================================================================

    private int normalizeDays(int days) {
        return ALLOWED_WINDOW_DAYS.contains(days) ? days : DEFAULT_WINDOW_DAYS;
    }

    private static String routeKey(String from, String to) {
        return from + "-" + to;
    }

    private static long toLong(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0L;
    }

    private static BigDecimal occ(long sold, long total) {
        if (total <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(sold * 100.0 / total).setScale(2, RoundingMode.HALF_UP);
    }
}