package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.config.OpenFlightsDataLoader;
import com.flight.entity.Aircraft;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.CabinClass;
import com.flight.entity.Flight;
import com.flight.entity.FlightSeatSummary;
import com.flight.entity.Seat;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AircraftMapper;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.SeatMapper;
import com.flight.util.FlightNoGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
public class LocalFlightService {

    private final AircraftMapper aircraftMapper;
    private final AirlineMapper airlineMapper;
    private final AirportMapper airportMapper;
    private final FlightMapper flightMapper;
    private final CabinClassMapper cabinClassMapper;
    private final SeatMapper seatMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final InventoryService inventoryService;
    private final JdbcTemplate jdbcTemplate;
    private final FlightSearchSyncService flightSearchSyncService;

    /** 航班时长随机扰动幅度（±分钟）。 */
    private static final int DURATION_JITTER_MINUTES = 20;
    /** 航班号自动生成的最大尝试次数。 */
    private static final int MAX_FLIGHT_NO_ATTEMPTS = 50;
    /** 航班号数字段下界（含）。 */
    private static final int FLIGHT_NO_MIN = 1000;
    /** 航班号数字段上界（不含）。 */
    private static final int FLIGHT_NO_MAX = 10000;
    /** 机型缺失时兜底：经济舱座位数。 */
    private static final int FALLBACK_SEATS_ECONOMY = 180;
    /** 机型缺失时兜底：商务舱座位数。 */
    private static final int FALLBACK_SEATS_BUSINESS = 20;
    /** 机型缺失时兜底：头等舱座位数。 */
    private static final int FALLBACK_SEATS_FIRST = 8;
    /** 兜底竞争度（用于基础价计算）。 */
    private static final int DEFAULT_COMPETITION_COUNT = 10;
    /** 经济舱座位列数。 */
    private static final int ECONOMY_COLUMNS = 6;
    /** 商务舱座位列数。 */
    private static final int BUSINESS_COLUMNS = 4;
    /** 头等舱座位列数。 */
    private static final int FIRST_CLASS_COLUMNS = 4;
    /** 舱位序号：经济舱。 */
    private static final int CABIN_INDEX_ECONOMY = 0;
    /** 舱位序号：商务舱。 */
    private static final int CABIN_INDEX_BUSINESS = 1;
    /** 舱位序号：头等舱。 */
    private static final int CABIN_INDEX_FIRST = 2;
    private static final String[] CABIN_NAMES = {"经济舱", "商务舱", "头等舱"};
    // Economy: 1.0, Business: 2.8, First: 5.5
    private static final BigDecimal[] CABIN_MULTIPLIERS = {
            new BigDecimal("1.0"), new BigDecimal("2.8"), new BigDecimal("5.5")
    };

    private static final String[] COL_LETTERS = {"A", "B", "C", "D", "E", "F", "G", "H"};

    // Flight generation constants
    private static final int FLIGHT_COUNT_MIN = 8;
    private static final int FLIGHT_COUNT_RANGE = 12;
    private static final int DEFAULT_DURATION_MINUTES = 135;
    private static final double NORMAL_PROB_THRESHOLD = 0.95;
    private static final double DELAYED_PROB_THRESHOLD = 0.98;
    private static final double NORMAL_PUNCTUALITY_MIN = 85.0;
    private static final double NORMAL_PUNCTUALITY_RANGE = 14.0;
    private static final double DELAYED_PUNCTUALITY_MIN = 60.0;
    private static final double DELAYED_PUNCTUALITY_RANGE = 25.0;
    private static final double CANCELLED_PUNCTUALITY_MIN = 40.0;
    private static final double CANCELLED_PUNCTUALITY_RANGE = 20.0;
    private static final int LUGGAGE_ALLOWANCE_KG = 20;
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    // Flights PreparedStatement parameter indices
    private static final int FLIGHTS_PARAM_DEP_AIRPORT_ID = 3;
    private static final int FLIGHTS_PARAM_ARR_AIRPORT_ID = 4;
    private static final int FLIGHTS_PARAM_DEP_TIME = 5;
    private static final int FLIGHTS_PARAM_ARR_TIME = 6;
    private static final int FLIGHTS_PARAM_DURATION = 7;
    private static final int FLIGHTS_PARAM_STATUS = 8;
    private static final int FLIGHTS_PARAM_PUNCTUALITY = 9;
    private static final int FLIGHTS_PARAM_AIRCRAFT = 10;
    private static final int FLIGHTS_PARAM_IS_DIRECT = 11;
    private static final int FLIGHTS_PARAM_LUGGAGE = 12;
    private static final int FLIGHTS_PARAM_DATA_SOURCE = 13;
    private static final int FLIGHTS_PARAM_CREATED_AT = 14;

    // Departure times
    private static final int START_HOUR = 6;
    private static final int END_HOUR = 22;
    private static final int MINUTES_PER_HOUR = 60;
    private static final int MIN_INTERVAL_MINUTES = 90;
    private static final int SPREAD_ALLOWANCE_MINUTES = 120;
    private static final int JITTER_MIN = -15;
    private static final int JITTER_MAX_EXCLUSIVE = 16;
    private static final int NOON_HOUR = 12;

    // Distance
    private static final double BLOCK_SPEED_KM_H = 8.0;

    // Holiday multipliers
    private static final double HOLIDAY_MULTIPLIER = 1.2;
    private static final int SPRING_FESTIVAL_START_DAY = 20;
    private static final int SPRING_FESTIVAL_END_DAY = 10;
    private static final int MAY_DAY_MONTH = 5;
    private static final int MAY_DAY_END_DAY = 5;
    private static final int NATIONAL_DAY_MONTH = 10;
    private static final int NATIONAL_DAY_END_DAY = 7;

    // Weekend multiplier
    private static final double WEEKEND_MULTIPLIER = 1.1;

    // Season multiplier
    private static final double OFF_SEASON_DISCOUNT = 0.85;
    private static final int MARCH = 3;
    private static final int NOVEMBER = 11;

    // Advance multipliers
    private static final double ADVANCE_TODAY = 1.5;
    private static final double ADVANCE_1_3_DAYS = 1.3;
    private static final double ADVANCE_4_7_DAYS = 1.15;
    private static final double ADVANCE_15_30_DAYS = 0.85;
    private static final double ADVANCE_30_PLUS_DAYS = 0.7;
    private static final int ADVANCE_1_3_DAYS_THRESHOLD = 3;
    private static final int ADVANCE_4_7_DAYS_THRESHOLD = 7;
    private static final int ADVANCE_8_14_DAYS_THRESHOLD = 14;
    private static final int ADVANCE_15_30_DAYS_THRESHOLD = 30;

    // Emergency exit rows
    private static final int EMERGENCY_EXIT_ROW_1 = 12;
    private static final int EMERGENCY_EXIT_ROW_2 = 13;

    /** Economy cabin multiplier matching PricingService.ECONOMY_MULTIPLIER. */
    private static final double ECONOMY_MULTIPLIER = 1.0;
    /** Default total seats for a new flight (economy cabin). */
    private static final int DEFAULT_TOTAL_SEATS = 180;

    // Seats PreparedStatement parameter indices (compact schema after V31)
    // INSERT columns: flight_id, cabin_class_id, seat_no, row_no, col_no, attrs, status, price, version, created_at
    private static final int SEAT_PARAM_SEAT_NO = 3;
    private static final int SEAT_PARAM_ROW_NO = 4;
    private static final int SEAT_PARAM_COL_NO = 5;
    private static final int SEAT_PARAM_ATTRS = 6;
    private static final int SEAT_PARAM_STATUS = 7;
    private static final int SEAT_PARAM_PRICE = 8;
    private static final int SEAT_PARAM_VERSION = 9;
    private static final int SEAT_PARAM_CREATED_AT = 10;

    @Autowired
    private OpenFlightsDataLoader openFlightsDataLoader;

    private final PricingService pricingService;

    /**
     * Pre-seed flights for popular domestic routes across the next 7 days.
     * Runs asynchronously after startup to avoid blocking the application.
     * Only generates flights for routes that don't already have flights for that date.
     */
    /** Pre-seeding is handled by the Python seed_routes.py script. */

    /**
     * Generate 15-30 mock flights for a given date and route.
     * Uses JDBC batch inserts for flights, cabin classes, and seats
     * wrapped in a single transaction for performance.
     * <p>
     * By default, departure slots that are already in the past are skipped so
     * that ordinary search/booking flows do not expose departed flights.
     */
    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode) {
        return generateFlights(dateStr, fromCode, toCode, "LOCAL");
    }

    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode, String dataSource) {
        return generateFlights(dateStr, fromCode, toCode, false, null, Integer.MAX_VALUE, dataSource);
    }

    /**
     * Generate 15-30 mock flights for a given date and route.
     *
     * @param allowPast if true, also generate departure slots that are already
     *                  in the past; used for coverage backfill
     */
    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode, boolean allowPast) {
        return generateFlights(dateStr, fromCode, toCode, allowPast, null);
    }

    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode,
                                         boolean allowPast,
                                         Map<Long, Set<String>> preloadedUsedFlightNos) {
        return generateFlights(dateStr, fromCode, toCode, allowPast, preloadedUsedFlightNos, Integer.MAX_VALUE);
    }

    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode,
                                         boolean allowPast,
                                         Map<Long, Set<String>> preloadedUsedFlightNos,
                                         int maxToGenerate) {
        return generateFlights(dateStr, fromCode, toCode, allowPast, preloadedUsedFlightNos, maxToGenerate, "LOCAL");
    }

    @Transactional(timeout = 30)
    public List<Flight> generateFlights(String dateStr, String fromCode, String toCode,
                                         boolean allowPast,
                                         Map<Long, Set<String>> preloadedUsedFlightNos,
                                         int maxToGenerate,
                                         String dataSource) {
        // Guard: departure and arrival must be different cities
        if (fromCode.equalsIgnoreCase(toCode)) {
            throw new BadRequestException("出发城市与到达城市不能相同");
        }

        LocalDate date = LocalDate.parse(dateStr);
        Airport departureAirport = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, fromCode.toUpperCase(Locale.ROOT)));
        Airport arrivalAirport = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, toCode.toUpperCase(Locale.ROOT)));

        if (departureAirport == null) {
            throw new ResourceNotFoundException("出发机场(" + fromCode + ")");
        }
        if (arrivalAirport == null) {
            throw new ResourceNotFoundException("到达机场(" + toCode + ")");
        }

        List<Airline> airlines = loadAllAirlines();
        if (airlines.isEmpty()) {
            throw new BadRequestException("航空公司数据为空，无法生成航班");
        }

        Random rng = RANDOM;
        // Generate 15–30 flights per route per day to provide a realistic schedule.
        // Popular domestic routes typically operate 20+ flights daily.
        int count = rng.nextInt(FLIGHT_COUNT_RANGE) + FLIGHT_COUNT_MIN;
        if (maxToGenerate <= 0) {
            return new ArrayList<>();
        }
        count = Math.min(count, maxToGenerate);
        if (count < 1) {
            return new ArrayList<>();
        }
        String fromUpper = fromCode.toUpperCase(Locale.ROOT);
        String toUpper = toCode.toUpperCase(Locale.ROOT);
        int baseDuration = openFlightsDataLoader.getDurationOrDefault(fromUpper, toUpper, DEFAULT_DURATION_MINUTES);

        // Generate departure times between 06:00 and 22:00, at least 90 minutes apart
        List<LocalTime> departureTimes = generateDepartureTimes(count);

        // Load existing flight numbers grouped by airline for the given date to avoid
        // global unique constraint violations on (flight_no, departure_time).
        Map<Long, Set<String>> usedFlightNosByAirline = new HashMap<>();
        if (preloadedUsedFlightNos != null) {
            for (Map.Entry<Long, Set<String>> entry : preloadedUsedFlightNos.entrySet()) {
                usedFlightNosByAirline.put(entry.getKey(), new HashSet<>(entry.getValue()));
            }
        } else {
            usedFlightNosByAirline = loadExistingFlightNosByAirline(date);
        }

        List<Flight> generatedFlights = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (int i = 0; i < count; i++) {
            LocalTime depTime = departureTimes.get(i);
            LocalDateTime departureTime = LocalDateTime.of(date, depTime);
            int duration = baseDuration + (rng.nextInt(DURATION_JITTER_MINUTES * 2 + 1) - DURATION_JITTER_MINUTES);

            // Skip already-departed slots when generating for today — otherwise
            // we persist flights whose departure time is in the past, which then
            // leak into search results via the flight-number lookup path.
            // Coverage fill passes allowPast=true so it can backfill historical dates.
            if (!allowPast && departureTime.isBefore(now)) {
                continue;
            }

            Airline airline = airlines.get(rng.nextInt(airlines.size()));
            Set<String> usedFlightNos = usedFlightNosByAirline.computeIfAbsent(airline.getId(), k -> new HashSet<>());
            String flightNo = generateUniqueFlightNo(airline.getCode(), usedFlightNos);
            usedFlightNos.add(flightNo);

            LocalDateTime arrivalTime = departureTime.plusMinutes(duration);

            // Status: 95% NORMAL, 3% DELAYED, 2% CANCELLED
            double roll = rng.nextDouble();
            String status = determineStatus(roll);
            BigDecimal punctualityRate = determinePunctualityRate(roll, rng);

            String aircraftType = pickRandomAircraftCode();

            Flight flight = new Flight();
            flight.setFlightNo(flightNo);
            flight.setAirlineId(airline.getId());
            flight.setDepartureAirportId(departureAirport.getId());
            flight.setArrivalAirportId(arrivalAirport.getId());
            flight.setDepartureTime(departureTime);
            flight.setDepDate(departureTime.toLocalDate());
            flight.setArrivalTime(arrivalTime);
            flight.setDurationMinutes(duration);
            flight.setStatus(status);
            flight.setPunctualityRate(punctualityRate);
            flight.setAircraftType(aircraftType);
            flight.setIsDirect(true);
            flight.setLuggageAllowance(LUGGAGE_ALLOWANCE_KG);
            flight.setDataSource(dataSource);
            flight.setIsArchived(false);
            flight.setCreatedAt(LocalDateTime.now());

            // Insert flight with JdbcTemplate to get generated ID
            insertFlight(flight);

            // Generate base price for this flight (route + date + time + airline + aircraft + competition)
            BigDecimal basePrice = determineBasePrice(
                    fromCode.toUpperCase(Locale.ROOT),
                    toCode.toUpperCase(Locale.ROOT),
                    date,
                    depTime,
                    airline.getCode(),
                    aircraftType,
                    count);

            // Generate cabin classes and seats (date-aware)
            generateCabinsAndSeats(flight, basePrice, date);

            generatedFlights.add(flight);
        }

        // 立即同步新生成的航班到 Elasticsearch，避免依赖增量同步窗口
        try {
            flightSearchSyncService.syncFlights(generatedFlights);
        } catch (Exception e) {
            log.warn("Failed to sync {} generated flights to Elasticsearch", generatedFlights.size(), e);
        }

        log.info("generateFlights completed: {} flights for {} -> {} on {} (each with cabins+seats)",
                generatedFlights.size(), fromCode, toCode, dateStr);

        return generatedFlights;
    }

    /**
     * Load all aircraft codes from the aircrafts table. Cached to avoid repeated
     * DB queries during flight generation. The cache is evicted by AircraftService
     * when aircraft records are created/updated/deleted (cache name "allAircraft").
     *
     * @return list of IATA aircraft codes (e.g. "320", "738"), empty list if table is empty
     */
    @Cacheable(value = "allAircraft", key = "'codes'")
    public List<String> loadAircraftCodes() {
        try {
            List<Aircraft> aircraft = aircraftMapper.selectList(null);
            return aircraft.stream()
                    .map(Aircraft::getCode)
                    .filter(c -> c != null && !c.isBlank())
                    .collect(java.util.stream.Collectors.toList());
        } catch (Exception e) {
            log.warn("Failed to load aircraft codes: {}", e.getMessage());
            return java.util.Collections.emptyList();
        }
    }

    /**
     * Pick a random aircraft code from the cached list of aircrafts.code.
     * Returns null if no aircraft codes are available (FK allows NULL).
     */
    private String pickRandomAircraftCode() {
        List<String> codes = loadAircraftCodes();
        if (codes.isEmpty()) {
            return null;
        }
        return codes.get(ThreadLocalRandom.current().nextInt(codes.size()));
    }

    /**
     * Load all airlines (static reference data).
     * Cached to avoid repeated DB queries during flight generation.
     */
    @Cacheable(value = "airlines", key = "'all'")
    public List<Airline> loadAllAirlines() {
        return airlineMapper.selectList(null);
    }

    /**
     * Load existing flight numbers for the given route and date.
     * Used to avoid (flight_no, departure_time) unique constraint violations.
     */
    private Set<String> loadExistingFlightNos(Long departureAirportId, Long arrivalAirportId, LocalDate date) {
        try {
            LocalDateTime dayStart = date.atStartOfDay();
            LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();
            List<String> existing = jdbcTemplate.queryForList(
                    "SELECT flight_no FROM flights "
                            + "WHERE departure_airport_id = ? AND arrival_airport_id = ? "
                            + "AND departure_time >= ? AND departure_time < ? AND is_archived = FALSE",
                    String.class, departureAirportId, arrivalAirportId, dayStart, dayEnd);
            return new java.util.HashSet<>(existing);
        } catch (Exception e) {
            log.warn("Failed to load existing flight numbers for route {}/{} on {}: {}",
                    departureAirportId, arrivalAirportId, date, e.getMessage());
            return new java.util.HashSet<>();
        }
    }

    /**
     * Load existing flight numbers grouped by airline_id for the given date.
     * Used to avoid (flight_no, departure_time) unique constraint violations
     * across all routes, since the unique key is global.
     */
    private Map<Long, Set<String>> loadExistingFlightNosByAirline(LocalDate date) {
        try {
            LocalDateTime dayStart = date.atStartOfDay();
            LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT airline_id, flight_no FROM flights "
                            + "WHERE departure_time >= ? AND departure_time < ? AND is_archived = FALSE",
                    dayStart, dayEnd);
            Map<Long, Set<String>> result = new HashMap<>();
            for (Map<String, Object> row : rows) {
                Long airlineId = toLong(row.get("airline_id"));
                String flightNo = (String) row.get("flight_no");
                if (airlineId != null && flightNo != null) {
                    result.computeIfAbsent(airlineId, k -> new HashSet<>()).add(flightNo);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed to load existing flight numbers by airline on {}: {}", date, e.getMessage());
            return new HashMap<>();
        }
    }

    /**
     * Public entry for loading existing flight numbers grouped by airline_id for the given date.
     */
    public Map<Long, Set<String>> loadExistingFlightNosByAirlineForDate(LocalDate date) {
        return loadExistingFlightNosByAirline(date);
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Generate a flight number that is not in the used set. Retries a bounded number
     * of times to handle random collisions, then falls back to a deterministic scan.
     */
    private String generateUniqueFlightNo(String airlineCode, Set<String> usedFlightNos) {
        String code = airlineCode.toUpperCase(Locale.ROOT);
        for (int attempt = 0; attempt < MAX_FLIGHT_NO_ATTEMPTS; attempt++) {
            String flightNo = FlightNoGenerator.generate(code);
            if (!usedFlightNos.contains(flightNo)) {
                return flightNo;
            }
        }
        // Fallback: deterministic scan from 1000 to 9999
        for (int number = FLIGHT_NO_MIN; number < FLIGHT_NO_MAX; number++) {
            String flightNo = code + number;
            if (!usedFlightNos.contains(flightNo)) {
                return flightNo;
            }
        }
        throw new IllegalStateException("No available flight number for airline " + code);
    }

    /**
     * Determine flight status based on random roll.
     */
    private String determineStatus(double roll) {
        if (roll < NORMAL_PROB_THRESHOLD) {
            return "NORMAL";
        } else if (roll < DELAYED_PROB_THRESHOLD) {
            return "DELAYED";
        } else {
            return "CANCELLED";
        }
    }

    /**
     * Determine punctuality rate based on status.
     */
    private BigDecimal determinePunctualityRate(double roll, Random rng) {
        if (roll < NORMAL_PROB_THRESHOLD) {
            return BigDecimal.valueOf(rng.nextDouble() * NORMAL_PUNCTUALITY_RANGE + NORMAL_PUNCTUALITY_MIN)
                    .setScale(2, RoundingMode.HALF_UP);
        } else if (roll < DELAYED_PROB_THRESHOLD) {
            return BigDecimal.valueOf(rng.nextDouble() * DELAYED_PUNCTUALITY_RANGE + DELAYED_PUNCTUALITY_MIN)
                    .setScale(2, RoundingMode.HALF_UP);
        } else {
            return BigDecimal.valueOf(rng.nextDouble() * CANCELLED_PUNCTUALITY_RANGE + CANCELLED_PUNCTUALITY_MIN)
                    .setScale(2, RoundingMode.HALF_UP);
        }
    }

    /**
     * Insert a flight and set its generated ID.
     */
    private void insertFlight(Flight flight) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO flights (flight_no, airline_id, departure_airport_id, "
                + "arrival_airport_id, departure_time, arrival_time, duration_minutes, "
                + "status, punctuality_rate, aircraft_type, is_direct, luggage_allowance, "
                + "data_source, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, flight.getFlightNo());
            ps.setLong(2, flight.getAirlineId());
            ps.setLong(FLIGHTS_PARAM_DEP_AIRPORT_ID, flight.getDepartureAirportId());
            ps.setLong(FLIGHTS_PARAM_ARR_AIRPORT_ID, flight.getArrivalAirportId());
            ps.setTimestamp(FLIGHTS_PARAM_DEP_TIME, Timestamp.valueOf(flight.getDepartureTime()));
            ps.setTimestamp(FLIGHTS_PARAM_ARR_TIME, Timestamp.valueOf(flight.getArrivalTime()));
            ps.setInt(FLIGHTS_PARAM_DURATION, flight.getDurationMinutes());
            ps.setString(FLIGHTS_PARAM_STATUS, flight.getStatus());
            ps.setBigDecimal(FLIGHTS_PARAM_PUNCTUALITY, flight.getPunctualityRate());
            ps.setString(FLIGHTS_PARAM_AIRCRAFT, flight.getAircraftType());
            ps.setBoolean(FLIGHTS_PARAM_IS_DIRECT, flight.getIsDirect());
            ps.setInt(FLIGHTS_PARAM_LUGGAGE, flight.getLuggageAllowance());
            ps.setString(FLIGHTS_PARAM_DATA_SOURCE, flight.getDataSource());
            ps.setTimestamp(FLIGHTS_PARAM_CREATED_AT, Timestamp.valueOf(flight.getCreatedAt()));
            return ps;
        }, keyHolder);
        // H2 returns multiple generated keys (ID + CREATED_AT); MySQL returns GENERATED_KEY.
        // Use getKeys() to handle both, extracting the ID column by name or the single key.
        Map<String, Object> keys = keyHolder.getKeys();
        Number generatedId = keys == null ? null : (Number) keys.get("ID");
        if (generatedId == null) {
            generatedId = keys == null ? null : (Number) keys.get("id");
        }
        if (generatedId == null) {
            generatedId = keys == null ? null : (Number) keys.get("GENERATED_KEY");
        }
        if (generatedId == null && keyHolder.getKey() != null) {
            generatedId = keyHolder.getKey();
        }
        if (generatedId != null) {
            flight.setId(generatedId.longValue());
        }
    }

    /**
     * Generate departure times evenly spaced within 06:00-22:00,
     * with minimum 90-minute interval.
     */
    private List<LocalTime> generateDepartureTimes(int count) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int startMinute = START_HOUR * MINUTES_PER_HOUR;  // 06:00
        int endMinute = END_HOUR * MINUTES_PER_HOUR;   // 22:00

        int availableSpan = endMinute - startMinute;
        int neededSpan = (count - 1) * MIN_INTERVAL_MINUTES; // minimum span needed

        List<LocalTime> times = new ArrayList<>();

        if (count == 1) {
            int minute = startMinute + rng.nextInt(availableSpan);
            times.add(LocalTime.of(minute / MINUTES_PER_HOUR, minute % MINUTES_PER_HOUR));
        } else {
            // Spread departures across the available time range
            int maxSpan = Math.min(availableSpan, neededSpan + SPREAD_ALLOWANCE_MINUTES); // allow some spread
            int actualSpan = neededSpan;
            if (count > 1) {
                actualSpan = neededSpan + rng.nextInt(Math.max(1, maxSpan - neededSpan + 1));
            }

            // Starting point within the first feasible slot
            int offset = rng.nextInt(Math.max(1, availableSpan - actualSpan + 1));
            int interval = actualSpan / (count - 1);

            // Add small random jitter to avoid overly regular spacing
            for (int i = 0; i < count; i++) {
                int jitter = (i > 0 && i < count - 1) ? rng.nextInt(JITTER_MIN, JITTER_MAX_EXCLUSIVE) : 0;
                int minute = startMinute + offset + i * interval + jitter;
                minute = Math.max(startMinute, Math.min(endMinute, minute));
                times.add(LocalTime.of(minute / MINUTES_PER_HOUR, minute % MINUTES_PER_HOUR));
            }
        }

        times.sort(Comparator.naturalOrder());
        return times;
    }

    /**
     * Determine base economy ticket price using intelligent pricing (distance + season + time).
     * Uses deterministic randomization for airline/aircraft when not specified,
     * so that fallback prices have visible variation across flights.
     */
    public BigDecimal determineBasePrice(String from, String to, LocalDate flightDate) {
        String seed = from + to + flightDate;
        int hash = seed.hashCode();
        String[] airlineCodes = {"CA", "MU", "CZ", "HU", "FM", "ZH", "3U", "MF", "9C", "HO"};
        String[] aircraftTypes = {"320", "738", "321", "738", "332", "772", "ARJ", "E90", "350", "787"};
        String airlineCode = airlineCodes[Math.floorMod(hash, airlineCodes.length)];
        String aircraftType = aircraftTypes[Math.floorMod(hash, aircraftTypes.length)];
        return determineBasePrice(from, to, flightDate, LocalTime.of(NOON_HOUR, 0), airlineCode, aircraftType, DEFAULT_COMPETITION_COUNT);
    }

    /**
     * Determine base economy ticket price with full flight context and competition.
     * Includes time-of-day, airline, aircraft, and route competition pricing factors.
     */
    public BigDecimal determineBasePrice(String from, String to, LocalDate flightDate,
                                         LocalTime depTime, String airlineCode, String aircraftType,
                                         int competitionCount) {
        PricingService.PricingOptions opts = new PricingService.PricingOptions(
                airlineCode, aircraftType, null, DEFAULT_TOTAL_SEATS, DEFAULT_TOTAL_SEATS, competitionCount);
        return pricingService.calculatePrice(from, to, depTime, flightDate, ECONOMY_MULTIPLIER, opts);
    }

    /**
     * Resolve per-cabin seat counts for the given aircraft IATA code by reading
     * the {@code aircrafts} table. Cached under "allAircraft" (evicted by
     * AircraftService on aircraft changes).
     *
     * @param aircraftType IATA code stored on {@code flights.aircraft_type} (e.g. "320", "738")
     * @return {@code int[]{economySeats, businessSeats, firstSeats}}; falls back to
     *         {@code {180, 20, 8}} when the code is blank or not found in the table
     */
    @Cacheable(value = "allAircraft", key = "#aircraftType")
    public int[] getAircraftSeatConfig(String aircraftType) {
        if (aircraftType == null || aircraftType.isBlank()) {
            return new int[]{FALLBACK_SEATS_ECONOMY, FALLBACK_SEATS_BUSINESS, FALLBACK_SEATS_FIRST};
        }
        try {
            Aircraft aircraft = aircraftMapper.selectOne(
                    new LambdaQueryWrapper<Aircraft>().eq(Aircraft::getCode, aircraftType.toUpperCase(Locale.ROOT)));
            if (aircraft == null) {
                return new int[]{FALLBACK_SEATS_ECONOMY, FALLBACK_SEATS_BUSINESS, FALLBACK_SEATS_FIRST};
            }
            int eco = aircraft.getEconomySeats() != null ? aircraft.getEconomySeats() : 0;
            int biz = aircraft.getBusinessSeats() != null ? aircraft.getBusinessSeats() : 0;
            int first = aircraft.getFirstSeats() != null ? aircraft.getFirstSeats() : 0;
            return new int[]{eco, biz, first};
        } catch (Exception e) {
            log.warn("Failed to load aircraft seat config for {}: {}", aircraftType, e.getMessage());
            return new int[]{FALLBACK_SEATS_ECONOMY, FALLBACK_SEATS_BUSINESS, FALLBACK_SEATS_FIRST};
        }
    }

    /**
     * Generate cabin classes and their seats for a flight based on the actual
     * seat capacity of the flight's aircraft (read from the aircrafts table).
     * Only cabins with seats > 0 are created. Uses JDBC batch insert for seats
     * (one round-trip per cabin).
     */
    public void generateCabinsAndSeats(Flight flight, BigDecimal basePrice, LocalDate flightDate) {
        long daysBefore = ChronoUnit.DAYS.between(LocalDate.now(), flightDate);
        if (daysBefore < 0) {
            daysBefore = 0;
        }

        int[] seatCounts = getAircraftSeatConfig(flight.getAircraftType());
        int ecoSeats = seatCounts[0];
        int bizSeats = seatCounts[1];
        int firstSeats = seatCounts[2];

        // Build dynamic cabin config: {nameIndex, cols, seats}. Only cabins with seats > 0.
        // Columns: Economy 6, Business 4, First 4.
        List<int[]> cabinConfigs = new ArrayList<>();
        cabinConfigs.add(new int[]{CABIN_INDEX_ECONOMY, ECONOMY_COLUMNS, ecoSeats});
        if (bizSeats > 0) {
            cabinConfigs.add(new int[]{CABIN_INDEX_BUSINESS, BUSINESS_COLUMNS, bizSeats});
        }
        if (firstSeats > 0) {
            cabinConfigs.add(new int[]{CABIN_INDEX_FIRST, FIRST_CLASS_COLUMNS, firstSeats});
        }

        int cumulativeRow = 0;
        int totalSeatsGenerated = 0;
        for (int ci = 0; ci < cabinConfigs.size(); ci++) {
            int[] config = cabinConfigs.get(ci);
            int nameIdx = config[0];
            int cols = config[1];
            int seats = config[2];
            int rows = (int) Math.ceil((double) seats / cols);
            boolean isFirstCabin = (ci == 0);

            CabinClass cabin = new CabinClass();
            cabin.setFlightId(flight.getId());
            cabin.setName(CABIN_NAMES[nameIdx]);
            cabin.setPriceMultiplier(CABIN_MULTIPLIERS[nameIdx]);
            cabin.setCreatedAt(LocalDateTime.now());
            cabinClassMapper.insert(cabin);

            final BigDecimal cabinPrice = basePrice.multiply(CABIN_MULTIPLIERS[nameIdx])
                    .setScale(0, RoundingMode.HALF_UP);

            final long cabinId = cabin.getId();
            final long flightId = flight.getId();

            // Build seat list first, then batch insert
            final List<Seat> seatsList = new ArrayList<>(cols * rows);

            for (int r = 1; r <= rows; r++) {
                cumulativeRow++;
                for (int col = 0; col < cols; col++) {
                    boolean isWindow = (col == 0 || col == cols - 1);
                    int middleLeft = cols / 2 - 1;
                    int middleRight = cols / 2;
                    boolean isAisle = (col == middleLeft || col == middleRight);
                    // Emergency exit rows only apply to the first (economy) cabin.
                    boolean isEmergencyExit = isFirstCabin
                            && (cumulativeRow == EMERGENCY_EXIT_ROW_1 || cumulativeRow == EMERGENCY_EXIT_ROW_2);

                    Seat seat = new Seat();
                    seat.setFlightId(flightId);
                    seat.setCabinClassId(cabinId);
                    seat.setSeatNo(cumulativeRow + COL_LETTERS[col]);
                    seat.setRowNo(cumulativeRow);
                    seat.setColNo(col);
                    seat.setAttrs(Seat.buildAttrs(isWindow, isAisle, isEmergencyExit));
                    seat.setStatus(Seat.STATUS_AVAILABLE);
                    seat.setPrice(cabinPrice);
                    seat.setVersion(0);
                    seat.setCreatedAt(LocalDateTime.now());
                    seatsList.add(seat);
                }
            }

            // Batch insert all seats for this cabin in ONE round-trip
            insertSeatsBatch(seatsList);

            // 立即创建 flight_seat_summary 预聚合记录，避免搜索结果缺少价格和余票
            int totalSeats = cols * rows;
            totalSeatsGenerated += totalSeats;
            FlightSeatSummary summary = new FlightSeatSummary();
            summary.setFlightId(flightId);
            summary.setCabinClassId(cabinId);
            summary.setTotalSeats(totalSeats);
            summary.setAvailableSeats(totalSeats);
            summary.setLockedSeats(0);
            summary.setSoldSeats(0);
            summary.setMinPrice(cabinPrice);
            summary.setVersion(0);
            summary.setUpdatedAt(LocalDateTime.now());
            flightSeatSummaryMapper.insert(summary);

            inventoryService.initializeSegments(flightId, cabinId, cols * rows);
        }

        // Consistency guard: log total seats generated for this flight.
        // If seats were not created (e.g. due to an upstream issue), the flight
        // should not appear in search results — the caller's @Transactional will
        // roll back the flight insert if this method throws.
        if (totalSeatsGenerated == 0) {
            throw new IllegalStateException(
                    "No seats generated for flight " + flight.getId() + " — rolling back transaction");
        }
        log.info("Generated cabins and seats for flight {}: {} cabins, {} seats total",
                flight.getId(), cabinConfigs.size(), totalSeatsGenerated);
    }

    /**
     * Batch insert seats using JDBC batch update (compact schema after V31).
     * Columns: flight_id, cabin_class_id, seat_no, row_no, col_no, attrs, status, price, version, created_at
     */
    private void insertSeatsBatch(List<Seat> seats) {
        jdbcTemplate.batchUpdate(
            "INSERT INTO seats (flight_id, cabin_class_id, seat_no, row_no, col_no, "
            + "attrs, status, price, version, created_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    Seat s = seats.get(i);
                    ps.setLong(1, s.getFlightId());
                    ps.setLong(2, s.getCabinClassId());
                    ps.setString(SEAT_PARAM_SEAT_NO, s.getSeatNo());
                    ps.setInt(SEAT_PARAM_ROW_NO, s.getRowNo());
                    ps.setInt(SEAT_PARAM_COL_NO, s.getColNo());
                    ps.setInt(SEAT_PARAM_ATTRS, s.getAttrs() == null ? 0 : s.getAttrs());
                    ps.setInt(SEAT_PARAM_STATUS, s.getStatus() == null ? Seat.STATUS_AVAILABLE : s.getStatus());
                    ps.setBigDecimal(SEAT_PARAM_PRICE, s.getPrice());
                    ps.setInt(SEAT_PARAM_VERSION, s.getVersion());
                    ps.setTimestamp(SEAT_PARAM_CREATED_AT, Timestamp.valueOf(s.getCreatedAt()));
                }

                @Override
                public int getBatchSize() {
                    return seats.size();
                }
            });
    }
}