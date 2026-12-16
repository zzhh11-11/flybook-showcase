package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.config.OpenFlightsDataLoader;
import com.flight.dto.response.PriceCalendarVO;
import com.flight.entity.Airport;
import com.flight.entity.CabinClass;
import com.flight.entity.Flight;
import com.flight.entity.FlightSeatSummary;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FlightCalendarService {

    private final FlightMapper flightMapper;
    private final CabinClassMapper cabinClassMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final AirportCacheService airportCacheService;

    @Autowired(required = false)
    private LocalFlightService localFlightService;
    @Autowired(required = false)
    private OpenFlightsDataLoader openFlightsDataLoader;

    /** “无航班”概率折减系数（避免日历出现过多空档）。 */
    private static final double NO_FLIGHT_PROBABILITY_FACTOR = 0.5;
    /** 稳定种子哈希乘子（沿用 String.hashCode 的 31）。 */
    private static final int HASH_MULTIPLIER = 31;
    private static final String[] CABIN_NAMES = {"经济舱", "商务舱", "头等舱"};
    /**
     * Cap the number of flights loaded for price-calendar aggregation.
     * The seats table has 6M+ rows; loading seats for every flight on a
     * popular route over 30+ days causes Java heap OOM. 500 flights is
     * more than enough to find min prices per day (BUG-001 fix).
     */
    private static final int MAX_CALENDAR_FLIGHTS = 500;
    // Cabin price multipliers matching LocalFlightService.generateCabinsAndSeats()
    private static final BigDecimal[] CABIN_MULTIPLIERS = {
            new BigDecimal("1.0"), new BigDecimal("2.8"), new BigDecimal("5.5")
    };

    private static final int SEED_SHIFT_BITS = 32;
    private static final long HASH_MASK_32BIT = 0xFFFFFFFFL;
    private static final double NO_FLIGHT_PROBABILITY = 0.20;
    private static final int MAX_SIMULATED_FLIGHTS_PER_DAY = 5;
    private static final double MIN_BASE_PRICE = 300.0;
    private static final double PRICE_PER_KM = 0.5;
    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final int DEFAULT_DURATION_MINUTES = 135;
    private static final double FLIGHT_SPEED_KM_PER_MIN = 8.0;
    private static final double DEFAULT_DISTANCE_BASE = 800.0;
    private static final int DEFAULT_DISTANCE_RANGE = 2000;
    private static final double HOLIDAY_MULTIPLIER = 1.2;
    private static final double WEEKEND_MULTIPLIER = 1.1;
    private static final double OFF_SEASON_DISCOUNT = 0.85;
    private static final int SPRING_FESTIVAL_START_DAY = 20;
    private static final int SPRING_FESTIVAL_END_DAY = 10;
    private static final int MAY_MONTH = 5;
    private static final int MAY_DAY_END_DAY = 5;
    private static final int OCTOBER_MONTH = 10;
    private static final int NATIONAL_DAY_END_DAY = 7;
    // Removed SecureRandom — price calendar must be deterministic so that the
    // same route + date always returns the same price on repeated requests.
    // Randomness is now derived from a stable hash of (from, to, date).
    private static final int OFF_SEASON_MONTH_1 = 3;
    private static final int OFF_SEASON_MONTH_2 = 11;
    private static final long ADVANCE_3_DAY_THRESHOLD = 3;
    private static final long ADVANCE_7_DAY_THRESHOLD = 7;
    private static final long ADVANCE_14_DAY_THRESHOLD = 14;
    private static final long ADVANCE_30_DAY_THRESHOLD = 30;
    private static final double ADVANCE_SAME_DAY_MULTIPLIER = 1.5;
    private static final double ADVANCE_3_DAY_MULTIPLIER = 1.3;
    private static final double ADVANCE_7_DAY_MULTIPLIER = 1.15;
    private static final double ADVANCE_LONG_MULTIPLIER = 0.7;

    /**
     * 查询某航线未来 days 天内的每日最低票价
     */
    public List<PriceCalendarVO> getPriceCalendar(String fromCode, String toCode, int days) {
        // 1. 从内存缓存查找机场（O(1)，无DB访问）
        Airport depAirport = airportCacheService.getByCode(fromCode.toUpperCase(Locale.ROOT));
        Airport arrAirport = airportCacheService.getByCode(toCode.toUpperCase(Locale.ROOT));
        if (depAirport == null || arrAirport == null) {
            log.warn("Price calendar: airport not found for route {} -> {}, returning empty calendar", fromCode, toCode);
            return buildEmptyCalendar(days);
        }

        // 2. 查找未来 days 天内的航班（使用 dep_date 覆盖索引）
        LocalDate today = LocalDate.now();
        LocalDate startDate = today;
        LocalDate endDate = today.plusDays(days);

        List<Flight> flights = flightMapper.selectList(
                new LambdaQueryWrapper<Flight>()
                        .eq(Flight::getDepartureAirportId, depAirport.getId())
                        .eq(Flight::getArrivalAirportId, arrAirport.getId())
                        .eq(Flight::getIsArchived, false)
                        .ge(Flight::getDepDate, startDate)
                        .le(Flight::getDepDate, endDate)
                        .gt(Flight::getDepartureTime, LocalDateTime.now())
                        .last("LIMIT " + MAX_CALENDAR_FLIGHTS));

        if (flights.isEmpty()) {
            log.info("Price calendar: no flights found in DB for route {} -> {} ({} days), returning empty calendar",
                    fromCode, toCode, days);
            return buildEmptyCalendar(days);
        }

        // 3. 按日期分组
        Map<LocalDate, List<Flight>> flightsByDate = flights.stream()
                .collect(Collectors.groupingBy(f -> f.getDepartureTime().toLocalDate()));
        Map<Long, Flight> flightMap = flights.stream()
                .collect(Collectors.toMap(Flight::getId, f -> f, (a, b) -> a));
        Set<Long> flightIds = flightMap.keySet();

        // 4. 从预聚合表批量查询最低票价（避免扫描 seats 大表）
        List<FlightSeatSummary> summaries = flightSeatSummaryMapper.selectByFlightIds(flightIds);

        // 批量查询舱位名称
        List<CabinClass> allCabins = cabinClassMapper.selectList(
                new LambdaQueryWrapper<CabinClass>().in(CabinClass::getFlightId, flightIds));
        Map<Long, String> cabinNameById = allCabins.stream()
                .collect(Collectors.toMap(CabinClass::getId, CabinClass::getName, (a, b) -> a));

        // 按日期聚合最低票价
        Map<LocalDate, BigDecimal> minPriceByDate = new HashMap<>();
        Map<LocalDate, String> cabinByDate = new HashMap<>();
        for (FlightSeatSummary summary : summaries) {
            if (summary.getAvailableSeats() == null || summary.getAvailableSeats() <= 0
                    || summary.getMinPrice() == null) {
                continue;
            }
            Flight flight = flightMap.get(summary.getFlightId());
            if (flight == null) {
                continue;
            }
            LocalDate date = flight.getDepartureTime().toLocalDate();
            BigDecimal currentMin = minPriceByDate.get(date);
            if (currentMin == null || summary.getMinPrice().compareTo(currentMin) < 0) {
                minPriceByDate.put(date, summary.getMinPrice());
                cabinByDate.put(date, cabinNameById.getOrDefault(summary.getCabinClassId(), CABIN_NAMES[0]));
            }
        }

        // 5. 组装结果：只有真实航班的日期才展示价格，其余为空
        List<PriceCalendarVO> calendar = new ArrayList<>();
        for (int i = 0; i <= days; i++) {
            LocalDate date = today.plusDays(i);
            List<Flight> dayFlights = flightsByDate.getOrDefault(date, Collections.emptyList());
            BigDecimal minPrice = minPriceByDate.get(date);
            String bestCabin = minPrice != null ? cabinByDate.get(date) : null;
            calendar.add(new PriceCalendarVO(date, minPrice, bestCabin, dayFlights.size()));
        }

        log.debug("Price calendar: returned {} days of real data for route {} -> {}", calendar.size(), fromCode, toCode);
        return calendar;
    }

    /**
     * 生成空日历：所有日期均无航班/无价格，确保与真实搜索结果一致。
     */
    private List<PriceCalendarVO> buildEmptyCalendar(int days) {
        LocalDate today = LocalDate.now();
        List<PriceCalendarVO> calendar = new ArrayList<>(days + 1);
        for (int i = 0; i <= days; i++) {
            calendar.add(new PriceCalendarVO(today.plusDays(i), null, null, 0));
        }
        return calendar;
    }

    /**
     * Generate simulated price calendar data when no real flights exist in DB.
     * Uses the same pricing model as LocalFlightService.determineBasePrice():
     * distance(km) x 0.5 yuan/km, adjusted by holiday/weekend/season/advance-purchase factors.
     *
     * If LocalFlightService is available, delegates to its determineBasePrice() directly.
     * Otherwise, replicates the formula using OpenFlightsDataLoader for distance lookup.
     */
    private List<PriceCalendarVO> fallbackCalendar(String fromCode, String toCode, int days) {
        LocalDate today = LocalDate.now();
        String fromUpper = fromCode.toUpperCase(Locale.ROOT);
        String toUpper = toCode.toUpperCase(Locale.ROOT);

        List<PriceCalendarVO> calendar = new ArrayList<>();
        for (int i = 0; i <= days; i++) {
            LocalDate date = today.plusDays(i);

            // Deterministic pseudo-random based on (route, date) so prices
            // stay stable across repeated requests for the same route.
            long seed = stableSeed(fromUpper, toUpper, date);
            java.util.Random dayRng = new java.util.Random(seed);

            // ~10% chance of no flights (reduced from 20% to avoid jagged calendar)
            if (dayRng.nextDouble() < NO_FLIGHT_PROBABILITY * NO_FLIGHT_PROBABILITY_FACTOR) {
                calendar.add(new PriceCalendarVO(date, null, null, 0));
                continue;
            }

            // Compute base economy price using the same formula as determineBasePrice()
            BigDecimal economyPrice;
            if (localFlightService != null) {
                economyPrice = localFlightService.determineBasePrice(fromUpper, toUpper, date);
            } else {
                economyPrice = determineFallbackBasePrice(fromUpper, toUpper, date);
            }

            // Simulate 1-5 available flights per day (deterministic per route+date)
            int availableFlights = 1 + dayRng.nextInt(MAX_SIMULATED_FLIGHTS_PER_DAY);

            // Always use economy class for the "minimum price" — the calendar
            // should show the cheapest available fare, not a random cabin.
            BigDecimal minPrice = economyPrice.setScale(0, RoundingMode.HALF_UP);

            calendar.add(new PriceCalendarVO(date, minPrice, CABIN_NAMES[0], availableFlights));
        }

        log.info("Price calendar fallback: generated {} days of simulated data for route {} -> {}",
                calendar.size(), fromCode, toCode);

        return calendar;
    }

    /**
     * Generates a deterministic seed from (from, to, date) so that the same
     * route + date always produces the same simulated price.
     */
    private long stableSeed(String fromCode, String toCode, LocalDate date) {
        long hash = fromCode.hashCode();
        hash = hash * HASH_MULTIPLIER + toCode.hashCode();
        hash = hash * HASH_MULTIPLIER + date.toEpochDay();
        return hash;
    }

    /**
     * Replicates LocalFlightService.determineBasePrice() when LocalFlightService is not
     * injectable. Uses the same formula: distance(km) x 0.5 yuan/km, adjusted by
     * holiday / weekend / season / advance-purchase factors.
     */
    private BigDecimal determineFallbackBasePrice(String from, String to, LocalDate flightDate) {
        double distanceKm = estimateDistanceKm(from, to);

        // Economy base price: distance * 0.5 yuan/km, floor at 300 yuan
        BigDecimal basePrice = BigDecimal.valueOf(Math.max(MIN_BASE_PRICE, distanceKm * PRICE_PER_KM));

        // Holiday multiplier: Spring Festival, May Day, National Day -> +20%
        double holidayMult = getHolidayMultiplier(flightDate);

        // Weekend multiplier: Friday / Sunday -> +10%
        double weekendMult = getWeekendMultiplier(flightDate);

        // Off-season discount: March / November (non-holiday) -> -15%
        double seasonMult = getSeasonMultiplier(flightDate, holidayMult);

        // Advance-purchase multiplier (closer to departure = more expensive)
        double advanceMult = getAdvanceMultiplier(flightDate);

        return basePrice
                .multiply(BigDecimal.valueOf(holidayMult))
                .multiply(BigDecimal.valueOf(weekendMult))
                .multiply(BigDecimal.valueOf(seasonMult))
                .multiply(BigDecimal.valueOf(advanceMult))
                .setScale(0, RoundingMode.HALF_UP);
    }

    /**
     * Estimate great-circle distance (km) via Haversine formula using airport coordinates.
     * Falls back to duration-based estimation (480 km/h) if coordinates are unavailable.
     */
    private double estimateDistanceKm(String fromCode, String toCode) {
        if (openFlightsDataLoader != null) {
            Map<String, OpenFlightsDataLoader.AirportInfo> airports = openFlightsDataLoader.getAirports();
            OpenFlightsDataLoader.AirportInfo from = airports.get(fromCode);
            OpenFlightsDataLoader.AirportInfo to = airports.get(toCode);

            if (from != null && to != null) {
                double lat1 = Math.toRadians(from.getLatitude());
                double lon1 = Math.toRadians(from.getLongitude());
                double lat2 = Math.toRadians(to.getLatitude());
                double lon2 = Math.toRadians(to.getLongitude());

                double dlat = lat2 - lat1;
                double dlon = lon2 - lon1;
                double a = Math.sin(dlat / 2) * Math.sin(dlat / 2)
                         + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dlon / 2) * Math.sin(dlon / 2);
                double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
                return EARTH_RADIUS_KM * c;
            }

            // Fallback: estimate from route duration
            int dur = openFlightsDataLoader.getDurationOrDefault(fromCode, toCode, DEFAULT_DURATION_MINUTES);
            return dur * FLIGHT_SPEED_KM_PER_MIN;
        }

        // Ultimate fallback: use a reasonable default based on route hash
        long hash = ((long) fromCode.hashCode() << SEED_SHIFT_BITS) | (toCode.hashCode() & HASH_MASK_32BIT);
        return DEFAULT_DISTANCE_BASE + Math.abs(hash % DEFAULT_DISTANCE_RANGE);
    }

    /**
     * Returns 1.2 (20% uplift) for major Chinese holidays, 1.0 otherwise.
     */
    private double getHolidayMultiplier(LocalDate date) {
        int month = date.getMonthValue();
        int day = date.getDayOfMonth();

        // Spring Festival (late Jan to mid Feb)
        if ((month == 1 && day >= SPRING_FESTIVAL_START_DAY) || (month == 2 && day <= SPRING_FESTIVAL_END_DAY)) {
            return HOLIDAY_MULTIPLIER;
        }
        // May Day (May 1-5)
        if (month == MAY_MONTH && day <= MAY_DAY_END_DAY) {
            return HOLIDAY_MULTIPLIER;
        }
        // National Day (Oct 1-7)
        if (month == OCTOBER_MONTH && day <= NATIONAL_DAY_END_DAY) {
            return HOLIDAY_MULTIPLIER;
        }
        return 1.0;
    }

    /**
     * Returns 1.1 (10% uplift) for Friday and Sunday, 1.0 otherwise.
     */
    private double getWeekendMultiplier(LocalDate date) {
        java.time.DayOfWeek dow = date.getDayOfWeek();
        if (dow == java.time.DayOfWeek.FRIDAY || dow == java.time.DayOfWeek.SUNDAY) {
            return WEEKEND_MULTIPLIER;
        }
        return 1.0;
    }

    /**
     * Returns 0.85 (15% discount) for March and November off-season, unless holiday.
     */
    private double getSeasonMultiplier(LocalDate date, double holidayMultiplier) {
        if (holidayMultiplier > 1.0) {
            return 1.0;
        }
        int month = date.getMonthValue();
        if (month == OFF_SEASON_MONTH_1 || month == OFF_SEASON_MONTH_2) {
            return OFF_SEASON_DISCOUNT;
        }
        return 1.0;
    }

    /**
     * Advance-purchase multiplier: closer to departure = more expensive.
     */
    private double getAdvanceMultiplier(LocalDate flightDate) {
        long daysBefore = ChronoUnit.DAYS.between(LocalDate.now(), flightDate);
        if (daysBefore <= 0) {
            return ADVANCE_SAME_DAY_MULTIPLIER;
        } else if (daysBefore <= ADVANCE_3_DAY_THRESHOLD) {
            return ADVANCE_3_DAY_MULTIPLIER;
        } else if (daysBefore <= ADVANCE_7_DAY_THRESHOLD) {
            return ADVANCE_7_DAY_MULTIPLIER;
        } else if (daysBefore <= ADVANCE_14_DAY_THRESHOLD) {
            return 1.0;
        } else if (daysBefore <= ADVANCE_30_DAY_THRESHOLD) {
            return OFF_SEASON_DISCOUNT;
        } else {
            return ADVANCE_LONG_MULTIPLIER;
        }
    }
}