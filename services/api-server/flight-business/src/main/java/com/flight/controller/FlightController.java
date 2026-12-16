package com.flight.controller;

import com.flight.dto.request.FilterRequest;
import com.flight.dto.request.SearchRequest;
import com.flight.dto.response.CabinVO;
import com.flight.dto.response.FlightVO;
import com.flight.dto.response.ItineraryVO;
import com.flight.dto.response.PageResult;
import com.flight.dto.response.PriceCalendarVO;
import com.flight.dto.response.Result;
import com.flight.dto.response.SeatVO;
import com.flight.dto.response.TransitV2ResultVO;
import com.flight.entity.Airport;
import com.flight.exception.ErrorCode;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.service.FlightCalendarService;
import com.flight.service.FlightService;
import com.flight.service.SearchHistoryService;
import com.flight.service.SeatService;
import com.flight.service.TransitFlightService;
import io.micrometer.core.instrument.Counter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/flights")
@RequiredArgsConstructor
@Tag(name = "航班", description = "航班查询、搜索、价格日历")
public class FlightController {

    private static final int MAX_PRICE_CALENDAR_DAYS = 90;
    private static final int MAX_PAGE_SIZE = 100;

    private final FlightService flightService;
    private final SeatService seatService;
    private final SearchHistoryService searchHistoryService;
    private final FlightCalendarService flightCalendarService;
    private final TransitFlightService transitFlightService;
    private final AirportMapper airportMapper;
    private final JdbcTemplate jdbcTemplate;
    private final Counter searchCounter;

    @Operation(summary = "搜索航班")
    @GetMapping("/search")
    public Result<PageResult<FlightVO>> search(
            @Valid @ModelAttribute SearchRequest searchRequest,
            @Valid @ModelAttribute FilterRequest filterRequest,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        searchCounter.increment();

        // 参数校验：size 限制 1-100，page 不小于 0
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        int safePage = Math.max(page, 0);

        PageResult<FlightVO> result = flightService.searchFlightsPaged(
                searchRequest, filterRequest, sortBy, safePage, safeSize);

        // Record search history (if user is logged in)
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof Long) {
                Long userId = (Long) auth.getPrincipal();
                searchHistoryService.record(userId,
                        searchRequest.getFrom(), searchRequest.getTo(), searchRequest.getFlightNo());
            }
        } catch (Exception e) {
            // search history recording is best-effort; non-critical if it fails
            log.warn("Failed to record search history", e);
        }

        return Result.ok(result);
    }

    @Operation(summary = "根据ID获取航班详情")
    @GetMapping("/detail/{id}")
    public Result<FlightVO> getById(@PathVariable Long id) {
        FlightVO flight = flightService.getFlightById(id);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }
        return Result.ok(flight);
    }

    @GetMapping("/detail/{id}/seats")
    public Result<List<SeatVO>> getSeats(@PathVariable Long id) {
        // Verify flight exists
        FlightVO flight = flightService.getFlightById(id);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }
        List<SeatVO> seats = seatService.getSeatsByFlightId(id);
        // 公开端点脱敏：不返回买家信息
        seats.forEach(seat -> {
            seat.setBuyerName(null);
            seat.setOrderNo(null);
        });
        return Result.ok(seats);
    }

    @GetMapping("/detail/{id}/cabins")
    public Result<List<CabinVO>> getCabins(@PathVariable Long id) {
        // Verify flight exists
        FlightVO flight = flightService.getFlightById(id);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }
        List<CabinVO> cabins = seatService.getCabinsByFlightId(id);
        return Result.ok(cabins);
    }

    /**
     * 联程/多段航班搜索
     * @param from 出发地
     * @param via 中转地
     * @param to 目的地
     * @param date 出发日期
     */
    @GetMapping("/search-itinerary")
    public Result<List<ItineraryVO>> searchItinerary(
            @RequestParam String from,
            @RequestParam String via,
            @RequestParam String to,
            @RequestParam String date) {
        List<ItineraryVO> itineraries = flightService.searchItinerary(from, via, to, date);
        return Result.ok(itineraries);
    }

    @GetMapping("/search-auto-transit")
    @Operation(summary = "自动搜索联程航班（无需指定中转地）")
    public Result<List<TransitV2ResultVO>> searchAutoTransit(
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam String date) {
        List<TransitV2ResultVO> results = transitFlightService.searchTransitV2(
                from, to, date, null, TransitFlightService.TransitSortMode.TOTAL_PRICE);
        return Result.ok(results);
    }

    /**
     * V8.0 Enhanced transit search with configurable options.
     * Supports specified transit city, auto-discover, sort by price/duration/layover,
     * price comparison vs direct flight, and luggage through-check info.
     */
    @GetMapping("/search-transit-v2")
    @Operation(summary = "联程航班搜索 v2（增强版，含价格对比、行李直挂）")
    public Result<List<TransitV2ResultVO>> searchTransitV2(
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam String date,
            @RequestParam(required = false) String via,
            @RequestParam(defaultValue = "TOTAL_PRICE") String sortBy) {
        TransitFlightService.TransitSortMode sortMode;
        try {
            sortMode = TransitFlightService.TransitSortMode.valueOf(sortBy.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            sortMode = TransitFlightService.TransitSortMode.TOTAL_PRICE;
        }
        List<TransitV2ResultVO> results = transitFlightService.searchTransitV2(
                from, to, date, via, sortMode);
        return Result.ok(results);
    }

    @Operation(summary = "获取所有机场列表")
    @GetMapping("/airports")
    @Cacheable(value = "airports", key = "'all'")
    public Result<List<Airport>> getAirports() {
        List<Airport> airports = jdbcTemplate.query(
            "SELECT id, code, name, city, created_at FROM airports ORDER BY code",
            (rs, rowNum) -> {
                Airport a = new Airport();
                a.setId(rs.getLong("id"));
                a.setCode(rs.getString("code"));
                a.setName(rs.getString("name"));
                a.setCity(rs.getString("city"));
                Timestamp ts = rs.getTimestamp("created_at");
                if (ts != null) {
                    a.setCreatedAt(ts.toLocalDateTime());
                }
                return a;
            });
        return Result.ok(airports);
    }

    @GetMapping("/price-calendar")
    public Result<List<PriceCalendarVO>> getPriceCalendar(
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam(defaultValue = "30") int days) {
        if (days < 1 || days > MAX_PRICE_CALENDAR_DAYS) {
            // 客户端参数错误应返回 400，而非默认的 500 业务码
            return Result.fail(ErrorCode.BAD_REQUEST.getCode(), "查询天数范围 1-90 天");
        }
        List<PriceCalendarVO> calendar = flightCalendarService.getPriceCalendar(from, to, days);
        return Result.ok(calendar);
    }

    /**
     * Get popular destination cities based on future flight volume.
     * Useful for "Recommended Destinations" UI components.
     * Returns top 10 cities with airport code and flight count.
     */
    @Operation(summary = "获取热门目的地城市")
    @GetMapping("/destinations")
    public Result<List<Map<String, Object>>> getPopularDestinations() {
        List<Map<String, Object>> destinations = flightService.getPopularDestinations();
        return Result.ok(destinations);
    }

    @Operation(summary = "首页次日特惠，最多四条航线，不计入个人搜索历史")
    @GetMapping("/deals")
    public Result<List<FlightVO>> getDeals(@RequestParam String routes) {
        if (!routes.matches("[A-Z]{3}-[A-Z]{3}(,[A-Z]{3}-[A-Z]{3}){0,3}")) {
            return Result.fail(ErrorCode.BAD_REQUEST.getCode(), "请提供 1 至 4 条航线，例如 PEK-SHA,SHA-PEK");
        }
        return Result.ok(flightService.getTomorrowDeals(List.of(routes.split(","))));
    }

    @Operation(summary = "追踪航班实时状态")
    @GetMapping("/track/{flightNo}")
    public Result<Map<String, Object>> trackFlight(@PathVariable String flightNo) {
        List<Map<String, Object>> results = jdbcTemplate.queryForList(
            "SELECT f.id, f.flight_no AS flightNo, "
            + "da.code AS departureAirport, da.city AS departureCity, "
            + "da.name AS departureAirportName, "
            + "aa.code AS arrivalAirport, aa.city AS arrivalCity, "
            + "aa.name AS arrivalAirportName, "
            + "f.departure_time AS departureTime, f.arrival_time AS arrivalTime, "
            + "f.status, f.aircraft_type AS aircraftType "
            + "FROM flights f "
            + "LEFT JOIN airports da ON f.departure_airport_id = da.id "
            + "LEFT JOIN airports aa ON f.arrival_airport_id = aa.id "
            + "WHERE f.flight_no = ? LIMIT 1", flightNo);
        if (results.isEmpty()) {
            // 修复 BUG-003：原 Result.fail("航班不存在") 使用默认错误码 500，
            // 语义不准确且会触发前端 5xx 错误处理逻辑（如重试、告警）。
            // 改为显式 404 表达"资源不存在"语义，与 GlobalExceptionHandler
            // 中 ResourceNotFoundException 的处理保持一致。
            return Result.fail(HttpStatus.NOT_FOUND.value(), "航班不存在");
        }
        return Result.ok(results.get(0));
    }
}
