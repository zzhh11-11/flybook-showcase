package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.response.OrderStatsVO;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OrderStatsService {

    private final OrderMapper orderMapper;
    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;

    /** Number of top routes to return in stats. */
    private static final int TOP_ROUTES_LIMIT = 5;
    /** Number of months to look back for monthly stats. */
    private static final int MONTHLY_STATS_LOOKBACK_MONTHS = 6;
    /**
     * Cap the number of orders loaded for stats aggregation.
     * Loading a power-user's entire order history (potentially thousands
     * of rows) into Java heap risks OOM under concurrent load. 1000 recent
     * orders is sufficient for accurate stats on all but the most extreme
     * accounts.
     */
    private static final int MAX_STATS_ORDERS = 1000;

    public OrderStatsVO getStats(Long userId) {
        // 1. 获取用户订单（限制数量防止 OOM）
        List<Order> allOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getCreatedAt)
                        .last("LIMIT " + MAX_STATS_ORDERS));
        List<Order> paidOrders = allOrders.stream()
                .filter(o -> "PAID".equals(o.getStatus()))
                .collect(Collectors.toList());

        // 2. 基础统计
        int totalOrders = allOrders.size();
        int paidCount = paidOrders.size();
        BigDecimal totalSpent = paidOrders.stream()
                .map(Order::resolvePaidAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // 3. 当前年份统计
        int currentYear = LocalDateTime.now().getYear();
        List<Order> currentYearOrders = paidOrders.stream()
                .filter(o -> o.getPaidAt() != null && o.getPaidAt().getYear() == currentYear)
                .collect(Collectors.toList());
        BigDecimal currentYearSpent = currentYearOrders.stream()
                .map(Order::resolvePaidAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // 4. 状态分布
        Map<String, Long> ordersByStatus = allOrders.stream()
                .collect(Collectors.groupingBy(Order::getStatus, Collectors.counting()));

        // 5. 热门航线 TOP5
        // Batch-fetch flights and airports to avoid N+1 queries.
        // Without batching, 100 paid orders → 100 flight queries + 200 airport queries.
        Set<Long> flightIds = paidOrders.stream()
                .map(Order::getFlightId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<Flight> flights = flightIds.isEmpty()
                ? List.of()
                : flightMapper.selectBatchIds(flightIds);
        Map<Long, Flight> flightMap = flights.stream()
                .collect(Collectors.toMap(Flight::getId, f -> f, (a, b) -> a));

        // Collect all airport IDs referenced by flights
        Set<Long> airportIds = new HashSet<>();
        for (Flight f : flights) {
            if (f.getDepartureAirportId() != null) {
                airportIds.add(f.getDepartureAirportId());
            }
            if (f.getArrivalAirportId() != null) {
                airportIds.add(f.getArrivalAirportId());
            }
        }
        Map<Long, Airport> airportMap = airportIds.isEmpty()
                ? Map.of()
                : airportMapper.selectBatchIds(airportIds).stream()
                        .collect(Collectors.toMap(Airport::getId, a -> a, (a, b) -> a));

        Map<String, Long> routeCount = new LinkedHashMap<>();
        for (Order order : paidOrders) {
            Flight flight = flightMap.get(order.getFlightId());
            if (flight != null) {
                String route = resolveRouteCached(flight, airportMap);
                routeCount.merge(route, 1L, Long::sum);
            }
        }
        List<OrderStatsVO.RouteStat> topRoutes = routeCount.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(TOP_ROUTES_LIMIT)
                .map(e -> new OrderStatsVO.RouteStat(e.getKey(), e.getValue()))
                .collect(Collectors.toList());

        // 6. 近6月月度统计
        LocalDateTime sixMonthsAgo = LocalDateTime.now().minusMonths(MONTHLY_STATS_LOOKBACK_MONTHS);
        List<Order> recentOrders = paidOrders.stream()
                .filter(o -> o.getPaidAt() != null && o.getPaidAt().isAfter(sixMonthsAgo))
                .collect(Collectors.toList());

        Map<String, List<Order>> byMonth = recentOrders.stream()
                .collect(Collectors.groupingBy(o -> {
                    var t = o.getPaidAt();
                    return t.getYear() + "-" + String.format("%02d", t.getMonthValue());
                }));

        List<OrderStatsVO.MonthlyStat> monthlyStats = byMonth.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    long count = e.getValue().size();
                    BigDecimal spent = e.getValue().stream()
                            .map(Order::resolvePaidAmount)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    return new OrderStatsVO.MonthlyStat(e.getKey(), count, spent);
                })
                .collect(Collectors.toList());

        return new OrderStatsVO(
                totalOrders, paidCount, totalSpent,
                currentYearOrders.size(), currentYearSpent,
                ordersByStatus, topRoutes, monthlyStats
        );
    }

    /**
     * Resolve a flight's route to "城市A → 城市B" format
     * using a pre-loaded airport map (batch-fetched).
     */
    private String resolveRouteCached(Flight flight, Map<Long, Airport> airportMap) {
        String depCity = resolveCityName(flight.getDepartureAirportId(), airportMap);
        String arrCity = resolveCityName(flight.getArrivalAirportId(), airportMap);
        return depCity + " → " + arrCity;
    }

    private static String resolveCityName(Long airportId, Map<Long, Airport> airportMap) {
        if (airportId == null) {
            return "?";
        }
        Airport a = airportMap.get(airportId);
        return (a != null && a.getCity() != null) ? a.getCity() : "?";
    }
}
