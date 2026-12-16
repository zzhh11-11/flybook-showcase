package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.response.PricePreviewVO;
import com.flight.entity.Airport;
import com.flight.mapper.AirportMapper;
import com.flight.util.HaversineUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Intelligent flight pricing service (12306-style).
 *
 * Pricing formula:
 *   basePrice = distance × 0.45 yuan/km + fixed cost 180
 *   × season factor  (Spring Festival +40%, Summer +20%, Winter -10%)
 *   × time factor    (prime time 8-10/17-19 +25%, red-eye -35%)
 *   × day factor     (weekend +10%, weekday -5%)
 *   × airline factor  (CA +10%, MU/CZ +5%, 9C -15%)
 *   × aircraft factor (A350/B777 +15%, CRJ/E190 -10%)
 *   × advance factor  (当天 +50%, 15-30天 -15%)
 *   × availability factor (<10%剩余 +30%, >50%剩余 -10%)
 *   × competition     (more routes on same pair → lower price)
 *   × demand factor   (high demand → +10~20%)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PricingService {

    private final AirportMapper airportMapper;
    private final PricingRuleService pricingRuleService;

    /** Base rate per km in yuan */
    /** 竞争度分层阈值：极高竞争。 */
    private static final int COMPETITION_VERY_HIGH = 30;
    /** 竞争度分层阈值：高竞争。 */
    private static final int COMPETITION_HIGH = 20;
    /** 竞争度分层阈值：中高竞争。 */
    private static final int COMPETITION_MODERATE_HIGH = 15;
    /** 竞争度分层阈值：中等竞争。 */
    private static final int COMPETITION_MODERATE = 10;
    /** 竞争度分层阈值：接近垄断。 */
    private static final int COMPETITION_NEAR_MONOPOLY = 3;
    /** 竞争度价格系数：极高竞争。 */
    private static final double FACTOR_VERY_HIGH = 0.70;
    /** 竞争度价格系数：高竞争。 */
    private static final double FACTOR_HIGH = 0.78;
    /** 竞争度价格系数：中高竞争。 */
    private static final double FACTOR_MODERATE_HIGH = 0.85;
    /** 竞争度价格系数：中等竞争。 */
    private static final double FACTOR_MODERATE = 0.92;
    /** 竞争度价格系数：接近垄断（轻微溢价）。 */
    private static final double FACTOR_NEAR_MONOPOLY = 1.05;
    private static final double RATE_PER_KM = 0.45;
    /** Fixed operating cost */
    private static final double FIXED_COST = 180.0;

    // ── Cabin class multipliers ──
    private static final double ECONOMY_MULTIPLIER = 1.0;
    private static final double BUSINESS_MULTIPLIER = 2.8;
    private static final double FIRST_MULTIPLIER = 5.5;

    // ── Default values ──
    private static final int DEFAULT_TOTAL_SEATS = 180;
    private static final int DEFAULT_DISTANCE_KM = 1200;

    // ── Jitter ──
    private static final double JITTER_CENTER = 0.5;
    /** ±8% deterministic jitter to provide visible price variation between flights. */
    private static final double JITTER_RANGE = 0.16;
    /** 32-bit mask used to fold long hash into a positive int. */
    private static final long HASH_MASK = 0xFFFFFFFFL;
    /** Divisor to map a positive int hash to a double in [0.0, 1.0). */
    private static final double HASH_TO_UNIT_DIVISOR = (double) (HASH_MASK + 1L);
    /** FNV-1a 32-bit offset basis. */
    private static final long FNV1A_OFFSET_BASIS = 0x811C9DC5L;
    /** FNV-1a 32-bit prime. */
    private static final long FNV1A_PRIME = 0x01000193L;

    // ── Rounding ──
    /** Round to nearest 5 yuan for finer price differentiation. */
    private static final int ROUND_TO_NEAREST_YUAN = 5;

    // ── Season factors ──
    private static final int SPRING_FESTIVAL_START_DAY = 15;
    private static final int SPRING_FESTIVAL_END_DAY = 20;
    private static final double SEASON_SPRING_FESTIVAL = 1.40;
    private static final double SEASON_SUMMER = 1.20;
    private static final int NATIONAL_DAY_END_DAY = 7;
    private static final double SEASON_NATIONAL_DAY = 1.30;
    private static final int MAY_DAY_END_DAY = 5;
    private static final double SEASON_MAY_DAY = 1.25;
    private static final double SEASON_WINTER = 0.90;

    // ── Time-of-day factors ──
    private static final int TIME_PRIME_MORNING_START = 8;
    private static final int TIME_PRIME_MORNING_END = 10;
    private static final int TIME_PRIME_EVENING_START = 17;
    private static final int TIME_PRIME_EVENING_END = 19;
    private static final int TIME_REDEYE_START = 23;
    private static final int TIME_REDEYE_END = 6;
    private static final int TIME_MORNING_START = 6;
    private static final int TIME_MORNING_END = 8;
    private static final int TIME_LATE_EVENING_START = 19;
    private static final double TIME_FACTOR_PRIME = 1.25;
    private static final double TIME_FACTOR_REDEYE = 0.65;
    private static final double TIME_FACTOR_MORNING = 1.10;
    private static final double TIME_FACTOR_LATE_EVENING = 0.85;

    // ── Day-of-week factors ──
    private static final double DAY_FACTOR_WEEKEND = 1.15;
    private static final double DAY_FACTOR_SATURDAY = 1.05;
    private static final double DAY_FACTOR_OFFPEAK = 0.95;

    // ── Advance booking factors ──
    private static final double ADVANCE_TODAY = 1.50;
    private static final double ADVANCE_1_3_DAYS = 1.30;
    private static final double ADVANCE_4_7_DAYS = 1.15;
    private static final double ADVANCE_15_30_DAYS = 0.85;
    private static final double ADVANCE_30_PLUS_DAYS = 0.75;
    private static final int ADVANCE_1_3_DAYS_THRESHOLD = 3;
    private static final int ADVANCE_4_7_DAYS_THRESHOLD = 7;
    private static final int ADVANCE_8_14_DAYS_THRESHOLD = 14;
    private static final int ADVANCE_15_30_DAYS_THRESHOLD = 30;

    // ── Seat availability factors ──
    private static final double AVAILABILITY_CRITICAL = 0.10;
    private static final double AVAILABILITY_LOW = 0.30;
    private static final double AVAILABILITY_MEDIUM = 0.50;
    private static final double AVAILABILITY_FACTOR_CRITICAL = 1.30;
    private static final double AVAILABILITY_FACTOR_LOW = 1.15;
    private static final double AVAILABILITY_FACTOR_HIGH = 0.90;

    // ── Airline pricing strategy factors ──
    private static final Map<String, Double> AIRLINE_FACTORS = Map.ofEntries(
        // Full-service carriers (brand premium)
        Map.entry("CA", 1.10),  // 中国国航
        Map.entry("MU", 1.05),  // 东方航空
        Map.entry("CZ", 1.05),  // 南方航空
        Map.entry("HU", 1.03),  // 海南航空
        // Regional carriers
        Map.entry("FM", 1.02),  // 上海航空
        Map.entry("ZH", 1.02),  // 深圳航空
        Map.entry("SC", 1.01),  // 山东航空
        Map.entry("3U", 1.00),  // 四川航空
        Map.entry("MF", 1.00),  // 厦门航空
        // Low-cost carriers
        Map.entry("9C", 0.85),  // 春秋航空 (低成本)
        Map.entry("HO", 0.90),  // 吉祥航空
        Map.entry("G5", 0.88),  // 华夏航空
        Map.entry("KY", 0.92),  // 昆明航空
        Map.entry("GS", 0.90)   // 天津航空
    );

    // ── Aircraft type factors ──
    private static final Map<String, Double> AIRCRAFT_FACTORS = Map.ofEntries(
        // Wide-body (high comfort, higher cost)
        Map.entry("350", 1.15), Map.entry("332", 1.12), Map.entry("333", 1.12),
        Map.entry("772", 1.15), Map.entry("773", 1.15),
        Map.entry("787", 1.13), Map.entry("789", 1.13),
        // Narrow-body (standard)
        Map.entry("320", 1.00), Map.entry("321", 1.02), Map.entry("319", 1.00),
        Map.entry("738", 1.00), Map.entry("73M", 1.02), Map.entry("C91", 1.00),
        // Regional jets (lower cost)
        Map.entry("ARJ", 0.88), Map.entry("E90", 0.90), Map.entry("E95", 0.92)
    );

    /**
     * Calculate economy price for a route on a specific date.
     *
     * @param depCode departure airport code (e.g. "PEK")
     * @param arrCode arrival airport code (e.g. "SHA")
     * @param depTime departure time (used for time-of-day factor)
     * @param date    flight date (used for season/day-of-week factor)
     * @return economy price in yuan (rounded to nearest 10)
     */
    public BigDecimal calculatePrice(String depCode, String arrCode,
                                      LocalTime depTime, LocalDate date) {
        return calculatePrice(depCode, arrCode, depTime, date, ECONOMY_MULTIPLIER,
                              new PricingOptions(null, null, null, DEFAULT_TOTAL_SEATS, DEFAULT_TOTAL_SEATS, 0));
    }

    /**
     * Calculate price with airline and aircraft factors.
     *
     * @param depCode departure airport code
     * @param arrCode arrival airport code
     * @param depTime departure time
     * @param date flight date
     * @param airlineCode airline IATA code (e.g. "CA", "MU")
     * @param aircraftType aircraft type (e.g. "A320", "B738")
     * @return economy price in yuan
     */
    public BigDecimal calculatePrice(String depCode, String arrCode,
                                      LocalTime depTime, LocalDate date,
                                      String airlineCode, String aircraftType) {
        return calculatePrice(depCode, arrCode, depTime, date, ECONOMY_MULTIPLIER,
                              new PricingOptions(airlineCode, aircraftType, null, DEFAULT_TOTAL_SEATS, DEFAULT_TOTAL_SEATS, 0));
    }

    /**
     * Full price calculation with all factors.
     * 价格在生成时刻叠加命中的航线定价规则（pricing_rules，priority 升序连乘，
     * 仅影响新生成航班；已生成航班与已售订单价格不变）。
     *
     * @param depCode departure airport code
     * @param arrCode arrival airport code
     * @param depTime departure time
     * @param flightDate flight date
     * @param cabinMultiplier cabin class multiplier
     * @param options pricing options (airline, aircraft, booking date, seat availability)
     * @return price in yuan (rounded to nearest 10)
     */
    public BigDecimal calculatePrice(String depCode, String arrCode,
                                      LocalTime depTime, LocalDate flightDate,
                                      double cabinMultiplier,
                                      PricingOptions options) {
        double factor = safeRouteRuleFactor(depCode, arrCode, flightDate);
        double finalPrice = rawPrice(depCode, arrCode, depTime, flightDate, cabinMultiplier, options, factor);
        long rounded = roundWithFloor(finalPrice);
        return BigDecimal.valueOf(rounded).setScale(0, RoundingMode.HALF_UP);
    }

    /**
     * 定价规则试算（dry-run，供 AdminController 试算端点调用；放在本服务而非
     * PricingRuleService 是为避免循环依赖）。
     *
     * <p>对给定航线/日期/时刻（可选航司与机型）计算「无规则价 priceBefore」与
     * 「规则叠加后价 priceAfter」（经济舱，均含 5 元取整与 100 元下限），并返回
     * 叠乘系数 ruleFactor 与命中规则明细 matchedRules（priority 升序）。</p>
     *
     * <p>纯计算不落库：不影响已生成航班与任何订单的价格，供管理员在配置规则后、
     * 航班生成前预览规则的确切效果。</p>
     *
     * @param depCode departure airport code
     * @param arrCode arrival airport code
     * @param depTime departure time (used for time-of-day factor)
     * @param flightDate flight date (used for season/day-of-week factor and rule date window)
     * @param airlineCode airline IATA code (optional, e.g. "CA")
     * @param aircraftType aircraft type (optional, e.g. "A320")
     * @return preview with price before/after rules, combined factor and matched rules
     */
    public PricePreviewVO previewPrice(String depCode, String arrCode,
                                       LocalTime depTime, LocalDate flightDate,
                                       String airlineCode, String aircraftType) {
        PricingOptions options = new PricingOptions(airlineCode, aircraftType, null,
                DEFAULT_TOTAL_SEATS, DEFAULT_TOTAL_SEATS, 0);
        double factor = safeRouteRuleFactor(depCode, arrCode, flightDate);
        long before = roundWithFloor(rawPrice(depCode, arrCode, depTime, flightDate, 1.0, options, 1.0));
        long after = roundWithFloor(rawPrice(depCode, arrCode, depTime, flightDate, 1.0, options, factor));
        List<PricePreviewVO.MatchedRuleVO> matched = safeMatchedRules(depCode, arrCode, flightDate);
        return new PricePreviewVO(BigDecimal.valueOf(before), BigDecimal.valueOf(after), factor, matched);
    }

    /**
     * Raw (unrounded) price computation with all multiplicative factors,
     * including the route rule factor.
     */
    private double rawPrice(String depCode, String arrCode,
                            LocalTime depTime, LocalDate flightDate,
                            double cabinMultiplier,
                            PricingOptions options, double routeRuleFactor) {
        Airport dep = findAirport(depCode);
        Airport arr = findAirport(arrCode);

        double distanceKm;
        if (dep != null && arr != null
            && dep.getLatitude() != null && dep.getLongitude() != null
            && arr.getLatitude() != null && arr.getLongitude() != null) {
            distanceKm = HaversineUtil.distanceKm(
                    dep.getLatitude(), dep.getLongitude(),
                    arr.getLatitude(), arr.getLongitude());
        } else {
            log.debug("No coordinates for {}-{}, using default distance", depCode, arrCode);
            distanceKm = DEFAULT_DISTANCE_KM;
        }

        double basePrice = distanceKm * RATE_PER_KM + FIXED_COST;

        // ── Season factor ──
        double seasonFactor = getSeasonFactor(flightDate);

        // ── Time-of-day factor ──
        double timeFactor = getTimeFactor(depTime);

        // ── Day-of-week factor ──
        double dayFactor = getDayFactor(flightDate.getDayOfWeek());

        // ── Airline factor (new) ──
        double airlineFactor = getAirlineFactor(options.getAirlineCode());

        // ── Aircraft factor (new) ──
        double aircraftFactor = getAircraftFactor(options.getAircraftType());

        // ── Advance booking factor (new) ──
        double advanceFactor = getAdvanceFactor(options.getBookingDate(), flightDate);

        // ── Seat availability factor (new) ──
        double availabilityFactor = getAvailabilityFactor(options.getRemainingSeats(), options.getTotalSeats());

        // ── Competition factor ──
        double competitionFactor = getCompetitionFactor(options.getCompetitionCount());

        // ── Deterministic jitter (±3%) ──
        // Derived from a stable hash of the route + date + time so that the
        // same flight always yields the same price.  This preserves the
        // price-variation effect while keeping results cache-friendly and
        // consistent for users across refreshes.
        double jitter = 1.0 + (deterministicUnit(depCode, arrCode, depTime, flightDate) - JITTER_CENTER) * JITTER_RANGE;

        return basePrice * seasonFactor * timeFactor
             * dayFactor * airlineFactor * aircraftFactor
             * advanceFactor * availabilityFactor * competitionFactor
             * cabinMultiplier * jitter * routeRuleFactor;
    }

    /** Round to nearest 5 yuan with a 100 yuan floor. */
    private long roundWithFloor(double price) {
        long rounded = Math.round(price / ROUND_TO_NEAREST_YUAN) * ROUND_TO_NEAREST_YUAN;
        if (rounded < 100) {
            rounded = 100;
        }
        return rounded;
    }

    /**
     * Route rule factor with a second-layer guard (PricingRuleService.combinedFactor
     * already clamps; this also covers unstubbed mocks returning 0.0/NaN or throwing):
     * invalid or unavailable results fall back to 1.0 so pricing never collapses.
     */
    private double safeRouteRuleFactor(String depCode, String arrCode, LocalDate flightDate) {
        try {
            double f = pricingRuleService.combinedFactor(depCode, arrCode, flightDate);
            if (!Double.isFinite(f) || f <= 0) {
                log.warn("Route pricing rule factor invalid ({}), clamped to 1.0 for {}-{}", f, depCode, arrCode);
                return 1.0;
            }
            return f;
        } catch (RuntimeException e) {
            log.warn("Pricing rules unavailable, fallback to factor 1.0 for {}-{}: {}", depCode, arrCode, e.getMessage());
            return 1.0;
        }
    }

    private List<PricePreviewVO.MatchedRuleVO> safeMatchedRules(String depCode, String arrCode, LocalDate flightDate) {
        try {
            return pricingRuleService.matchedRules(depCode, arrCode, flightDate)
                    .stream()
                    .map(r -> new PricePreviewVO.MatchedRuleVO(r.getId(), r.getName(), r.getAdjustPercent(), r.getPriority()))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Failed to load matched pricing rules for {}-{}: {}", depCode, arrCode, e.getMessage());
            return List.of();
        }
    }

    // ── Sub-factors ─────────────────────────────────────────────────────

    private double getSeasonFactor(LocalDate date) {
        Month month = date.getMonth();
        int day = date.getDayOfMonth();

        // Spring Festival (late Jan ~ mid Feb): +40%
        if ((month == Month.JANUARY && day >= SPRING_FESTIVAL_START_DAY)
            || (month == Month.FEBRUARY && day <= SPRING_FESTIVAL_END_DAY)) {
            return SEASON_SPRING_FESTIVAL;
        }
        // Summer peak (Jul-Aug): +20%
        if (month == Month.JULY || month == Month.AUGUST) {
            return SEASON_SUMMER;
        }
        // National Day week (Oct 1-7): +30%
        if (month == Month.OCTOBER && day <= NATIONAL_DAY_END_DAY) {
            return SEASON_NATIONAL_DAY;
        }
        // May Day (May 1-5): +25%
        if (month == Month.MAY && day <= MAY_DAY_END_DAY) {
            return SEASON_MAY_DAY;
        }
        // Winter low season (Nov-Feb excluding Spring Festival): -10%
        if (month == Month.NOVEMBER || month == Month.DECEMBER
            || month == Month.JANUARY || month == Month.FEBRUARY) {
            return SEASON_WINTER;
        }
        // Shoulder season
        return 1.0;
    }

    private double getTimeFactor(LocalTime depTime) {
        int hour = depTime.getHour();
        // Prime time 08:00-10:00: +25%
        if (hour >= TIME_PRIME_MORNING_START && hour < TIME_PRIME_MORNING_END) {
            return TIME_FACTOR_PRIME;
        }
        // Prime time 17:00-19:00: +25%
        if (hour >= TIME_PRIME_EVENING_START && hour < TIME_PRIME_EVENING_END) {
            return TIME_FACTOR_PRIME;
        }
        // Red-eye 23:00-06:00: -35%
        if (hour >= TIME_REDEYE_START || hour < TIME_REDEYE_END) {
            return TIME_FACTOR_REDEYE;
        }
        // Morning 06:00-08:00: +10%
        if (hour < TIME_MORNING_END) {
            return TIME_FACTOR_MORNING;
        }
        // Late evening 19:00-23:00: -15%
        if (hour >= TIME_LATE_EVENING_START) {
            return TIME_FACTOR_LATE_EVENING;
        }
        return 1.0;
    }

    private double getDayFactor(DayOfWeek day) {
        return switch (day) {
            case FRIDAY, SUNDAY -> DAY_FACTOR_WEEKEND;  // weekend rush
            case SATURDAY -> DAY_FACTOR_SATURDAY;
            case TUESDAY, WEDNESDAY -> DAY_FACTOR_OFFPEAK;
            default -> 1.0;
        };
    }

    /**
     * Competition-based pricing factor.
     * More flights on the same route → lower price (supply pressure).
     *
     * @param competitionCount number of competing flights on same route/date (0 = unknown/not set)
     * @return factor 0.70–1.05; 1.0 for unknown
     */
    private double getCompetitionFactor(int competitionCount) {
        if (competitionCount <= 0) {
            return 1.0;          // unknown
        }
        if (competitionCount >= COMPETITION_VERY_HIGH) {
            return FACTOR_VERY_HIGH;      // 极高竞争（如 PEK-SHA）：-30%
        }
        if (competitionCount >= COMPETITION_HIGH) {
            return FACTOR_HIGH;           // 高竞争
        }
        if (competitionCount >= COMPETITION_MODERATE_HIGH) {
            return FACTOR_MODERATE_HIGH;  // 中高竞争
        }
        if (competitionCount >= COMPETITION_MODERATE) {
            return FACTOR_MODERATE;       // 中等竞争
        }
        if (competitionCount <= COMPETITION_NEAR_MONOPOLY) {
            return FACTOR_NEAR_MONOPOLY;  // 接近垄断：轻微溢价
        }
        return 1.0;
    }

    // ── New factors ─────────────────────────────────────────────────────

    /**
     * Airline pricing strategy factor.
     * Full-service carriers charge premium; low-cost carriers offer discounts.
     */
    private double getAirlineFactor(String airlineCode) {
        if (airlineCode == null || airlineCode.isBlank()) {
            return 1.0;
        }
        return AIRLINE_FACTORS.getOrDefault(airlineCode.toUpperCase(Locale.ROOT), 1.0);
    }

    /**
     * Aircraft operating cost factor.
     * Wide-body jets have higher comfort and cost; regional jets have lower cost.
     */
    private double getAircraftFactor(String aircraftType) {
        if (aircraftType == null || aircraftType.isBlank()) {
            return 1.0;
        }
        String code = aircraftType.toUpperCase(Locale.ROOT);
        // Exact match
        if (AIRCRAFT_FACTORS.containsKey(code)) {
            return AIRCRAFT_FACTORS.get(code);
        }
        // Prefix match for IATA codes (e.g., "320N" matches "32" -> A320 series)
        for (String prefix : new String[]{"35", "33", "32", "77", "78", "73", "ARJ", "E9"}) {
            if (code.startsWith(prefix)) {
                for (Map.Entry<String, Double> entry : AIRCRAFT_FACTORS.entrySet()) {
                    if (entry.getKey().startsWith(prefix)) {
                        return entry.getValue();
                    }
                }
            }
        }
        return 1.0;
    }

    /**
     * Advance booking discount factor.
     * Earlier booking = lower price (airline industry standard).
     */
    private double getAdvanceFactor(LocalDate bookingDate, LocalDate flightDate) {
        LocalDate effectiveBookingDate = bookingDate == null ? LocalDate.now() : bookingDate;
        long daysBefore = ChronoUnit.DAYS.between(effectiveBookingDate, flightDate);
        if (daysBefore <= 0) {
            return ADVANCE_TODAY;      // last-minute: +50%
        }
        if (daysBefore <= ADVANCE_1_3_DAYS_THRESHOLD) {
            return ADVANCE_1_3_DAYS;      // 1-3 days: +30%
        }
        if (daysBefore <= ADVANCE_4_7_DAYS_THRESHOLD) {
            return ADVANCE_4_7_DAYS;      // 4-7 days: +15%
        }
        if (daysBefore <= ADVANCE_8_14_DAYS_THRESHOLD) {
            return 1.0;     // 8-14 days: baseline
        }
        if (daysBefore <= ADVANCE_15_30_DAYS_THRESHOLD) {
            return ADVANCE_15_30_DAYS;     // 15-30 days: -15%
        }
        return ADVANCE_30_PLUS_DAYS;                            // 30+ days: -25%
    }

    /**
     * Seat availability pricing factor.
     * Fewer remaining seats = higher price (dynamic pricing).
     */
    private double getAvailabilityFactor(Integer remainingSeats, int totalSeats) {
        if (remainingSeats == null) {
            return 1.0;
        }
        if (totalSeats <= 0) {
            return 1.0;
        }
        double pct = remainingSeats / (double) totalSeats;
        if (pct < AVAILABILITY_CRITICAL) {
            return AVAILABILITY_FACTOR_CRITICAL;           // <10% remaining: +30%
        }
        if (pct < AVAILABILITY_LOW) {
            return AVAILABILITY_FACTOR_LOW;           // 10-30%: +15%
        }
        if (pct < AVAILABILITY_MEDIUM) {
            return 1.0;           // 30-50%: baseline
        }
        return AVAILABILITY_FACTOR_HIGH;                            // >50%: -10%
    }

    @Cacheable(value = "airports", key = "#code")
    public Airport findAirport(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            return airportMapper.selectOne(
                    new LambdaQueryWrapper<Airport>()
                            .eq(Airport::getCode, code.toUpperCase(Locale.ROOT)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Compute a deterministic pseudo-random value in {@code [0.0, 1.0)} from
     * the route and schedule inputs.  The same inputs always produce the same
     * value, which keeps pricing stable across calls (and cache-friendly).
     *
     * @param depCode    departure airport code
     * @param arrCode    arrival airport code
     * @param depTime    departure time
     * @param flightDate flight date
     * @return a double in {@code [0.0, 1.0)}
     */
    private double deterministicUnit(String depCode, String arrCode,
                                    LocalTime depTime, LocalDate flightDate) {
        String key = String.valueOf(depCode) + '|' + arrCode + '|'
                + (depTime != null ? depTime.toString() : "") + '|'
                + (flightDate != null ? flightDate.toString() : "");
        long hash = fnv1a32(key);
        return (hash & HASH_MASK) / HASH_TO_UNIT_DIVISOR;
    }

    /**
     * FNV-1a 32-bit hash.  Simple, fast, and well-distributed for short keys.
     *
     * @param input the string to hash
     * @return a 32-bit hash as a long (only the low 32 bits are meaningful)
     */
    private static long fnv1a32(String input) {
        long hash = FNV1A_OFFSET_BASIS;
        for (int i = 0; i < input.length(); i++) {
            hash ^= input.charAt(i);
            hash *= FNV1A_PRIME;
            hash &= HASH_MASK;
        }
        return hash;
    }

    /**
     * Optional pricing parameters for full price calculation.
     */
    public static class PricingOptions {
        private final String airlineCode;
        private final String aircraftType;
        private final LocalDate bookingDate;
        private final Integer remainingSeats;
        private final int totalSeats;
        private final int competitionCount;

        public PricingOptions(String airlineCode, String aircraftType,
                              LocalDate bookingDate, Integer remainingSeats,
                              int totalSeats, int competitionCount) {
            this.airlineCode = airlineCode;
            this.aircraftType = aircraftType;
            this.bookingDate = bookingDate;
            this.remainingSeats = remainingSeats;
            this.totalSeats = totalSeats;
            this.competitionCount = competitionCount;
        }

        public String getAirlineCode() {
            return airlineCode;
        }
        public String getAircraftType() {
            return aircraftType;
        }
        public LocalDate getBookingDate() {
            return bookingDate;
        }
        public Integer getRemainingSeats() {
            return remainingSeats;
        }
        public int getTotalSeats() {
            return totalSeats;
        }
        public int getCompetitionCount() {
            return competitionCount;
        }
    }
}