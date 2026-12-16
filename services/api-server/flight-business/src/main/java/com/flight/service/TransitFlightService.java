package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.request.SearchRequest;
import com.flight.dto.response.FlightVO;
import com.flight.dto.response.ItineraryVO;
import com.flight.dto.response.TransitV2ResultVO;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Enhanced transit flight search service (V8.0).
 *
 * Features:
 * - Specified transit city + auto-recommend optimal transit
 * - Transit time reasonability checks (domestic: 45min–4h)
 * - Price comparison: two-segment total vs direct flight
 * - Luggage through-check identification
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransitFlightService {

    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;
    private final AirlineMapper airlineMapper;
    private final FlightService flightService;
    private final FlightRouteCacheService flightRouteCacheService;

    /** Minimum connection time for domestic flights (minutes) */
    private static final int DOMESTIC_MIN_CONNECTION = 45;
    /** Maximum connection time for domestic flights (minutes) */
    private static final int DOMESTIC_MAX_CONNECTION = 240; // 4 hours
    /** Minimum connection time for international (minutes) */
    private static final int INTERNATIONAL_MIN_CONNECTION = 90;
    /** Maximum connection time for international (minutes) */
    private static final int INTERNATIONAL_MAX_CONNECTION = 480; // 8 hours

    /** Maximum results to return */
    private static final int MAX_RESULTS = 20;

    // === Simulated Annealing Parameters ===
    /** SA: initial temperature */
    private static final double SA_INITIAL_TEMPERATURE = 1000.0;
    /** SA: cooling rate (alpha) */
    private static final double SA_COOLING_RATE = 0.995;
    /** SA: minimum temperature to stop */
    private static final double SA_MIN_TEMPERATURE = 1.0;
    /** SA: maximum iterations per run */
    private static final int SA_MAX_ITERATIONS = 3000;
    /** SA: weight for price in energy function */
    private static final double SA_WEIGHT_PRICE = 0.40;
    /** SA: weight for total duration in energy function */
    private static final double SA_WEIGHT_DURATION = 0.30;
    /** SA: weight for layover deviation in energy function */
    private static final double SA_WEIGHT_LAYOVER = 0.20;
    /** SA: weight for airline consistency in energy function */
    private static final double SA_WEIGHT_AIRLINE = 0.10;
    /** SA: optimal layover for domestic flights (minutes) */
    private static final int SA_OPTIMAL_LAYOVER_DOMESTIC = 90;
    /** SA: optimal layover for international flights (minutes) */
    private static final int SA_OPTIMAL_LAYOVER_INTERNATIONAL = 180;
    /** SA: number of transit candidate airports to consider */
    private static final int SA_TRANSIT_CANDIDATE_LIMIT = 15;
    /** SA: threshold — use brute force below this, SA above */
    private static final int SA_BRUTE_FORCE_THRESHOLD = 200;
    /** SA: cap flights per leg to bound search space */
    private static final int SA_LEG_FLIGHT_LIMIT = 30;
    /** SA: max best solutions to track during annealing */
    private static final int SA_BEST_SOLUTIONS_LIMIT = 50;
    /** SA: number of neighbor operations (replace first, replace second, change transit) */
    private static final int SA_NUM_NEIGHBOR_OPS = 3;
    /** SA: BigDecimal scale for price normalization division */
    private static final int SA_PRICE_SCALE = 4;

    /** Sort modes */
    public enum TransitSortMode {
        TOTAL_DURATION,  // by total travel time
        TOTAL_PRICE,     // by total price (cheapest first)
        LAYOVER_TIME     // by shortest layover
    }

    /**
     * Container for prefetched flight data across all candidate transit airports.
     * Used by the simulated annealing optimizer to avoid repeated DB queries
     * during the annealing loop.
     */
    private static final class TransitRouteData {
        private final List<Airport> transitAirports;
        private final List<List<FlightVO>> firstLegs;
        private final List<List<FlightVO>> secondLegs;
        private final boolean isDomestic;
        private final BigDecimal minPrice;
        private final BigDecimal maxPrice;
        private final int minDuration;
        private final int maxDuration;

        @SuppressWarnings("checkstyle:ParameterNumber")
        TransitRouteData(List<Airport> transitAirports, List<List<FlightVO>> firstLegs,
                         List<List<FlightVO>> secondLegs, boolean isDomestic,
                         BigDecimal minPrice, BigDecimal maxPrice,
                         int minDuration, int maxDuration) {
            this.transitAirports = transitAirports;
            this.firstLegs = firstLegs;
            this.secondLegs = secondLegs;
            this.isDomestic = isDomestic;
            this.minPrice = minPrice;
            this.maxPrice = maxPrice;
            this.minDuration = minDuration;
            this.maxDuration = maxDuration;
        }
    }

    /**
     * Enhanced transit search v2.
     *
     * @param from       departure city/airport code
     * @param to         arrival city/airport code
     * @param date       departure date (YYYY-MM-DD)
     * @param via        preferred transit city (null for auto-discover)
     * @param sortMode   sorting preference
     * @return list of enriched itineraries with price comparison and luggage info
     */
    public List<TransitV2ResultVO> searchTransitV2(
            String from, String to, String date,
            String via, TransitSortMode sortMode) {

        List<ItineraryVO> itineraries;

        if (via != null && !via.isBlank()) {
            // Specified transit city mode
            itineraries = searchWithSpecifiedTransit(from, via, to, date);
        } else {
            // Auto-discover optimal transit cities
            itineraries = searchAutoTransitEnhanced(from, to, date);
        }

        if (itineraries.isEmpty()) {
            return Collections.emptyList();
        }

        // Enrich with price comparison and luggage info
        return enrichItineraries(itineraries, from, to, date, sortMode);
    }

    /**
     * Search with a specified transit city, using improved connection time window.
     */
    private List<ItineraryVO> searchWithSpecifiedTransit(String from, String via, String to, String date) {
        List<ItineraryVO> results = new ArrayList<>();

        // Resolve transit city
        String transitCityName = via;
        String transitAirportCode = via;
        try {
            Airport viaAirport = airportMapper.selectOne(
                    new LambdaQueryWrapper<Airport>().eq(Airport::getCode, via.toUpperCase(Locale.ROOT)));
            if (viaAirport != null) {
                transitCityName = viaAirport.getCity() != null ? viaAirport.getCity() : via;
                transitAirportCode = viaAirport.getCode();
            }
        } catch (Exception e) {
            log.debug("Failed to resolve transit airport info for {}: {}", via, e.getMessage());
        }

        // Check if domestic (Chinese airports use 3-letter codes)
        boolean isDomestic = isDomesticRoute(from, via, to);

        int minConnection = isDomestic ? DOMESTIC_MIN_CONNECTION : INTERNATIONAL_MIN_CONNECTION;
        int maxConnection = isDomestic ? DOMESTIC_MAX_CONNECTION : INTERNATIONAL_MAX_CONNECTION;

        // Search first leg A->B
        SearchRequest firstLegReq = new SearchRequest();
        firstLegReq.setFrom(from);
        firstLegReq.setTo(via);
        firstLegReq.setDate(date);
        List<FlightVO> firstLegFlights = flightService.searchFlights(firstLegReq, null, "departure_asc");

        // Search second leg B->C
        SearchRequest secondLegReq = new SearchRequest();
        secondLegReq.setFrom(via);
        secondLegReq.setTo(to);
        secondLegReq.setDate(date);
        List<FlightVO> secondLegFlights = flightService.searchFlights(secondLegReq, null, "departure_asc");

        if (firstLegFlights.isEmpty() || secondLegFlights.isEmpty()) {
            return results;
        }

        // Assemble transit itineraries with v2 connection time rules
        for (FlightVO first : firstLegFlights) {
            if (!"NORMAL".equals(first.getStatus())) {
                continue;
            }

            LocalDateTime firstArrival = first.getArrivalTime();

            for (FlightVO second : secondLegFlights) {
                if (!"NORMAL".equals(second.getStatus())) {
                    continue;
                }

                LocalDateTime secondDeparture = second.getDepartureTime();
                long connectionMinutes = Duration.between(firstArrival, secondDeparture).toMinutes();

                // Handle cross-day scenarios
                if (connectionMinutes < 0) {
                    connectionMinutes = Duration.between(firstArrival, secondDeparture.plusDays(1)).toMinutes();
                }

                // Apply v2 connection time rules
                if (connectionMinutes >= minConnection && connectionMinutes <= maxConnection) {
                    ItineraryVO itinerary = FlightService.buildItinerary(first, second, (int) connectionMinutes,
                            transitCityName, transitAirportCode);
                    results.add(itinerary);
                }
            }
        }

        // Sort by total price, then by total duration
        results.sort(Comparator
                .comparing(ItineraryVO::getTotalPrice, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(ItineraryVO::getTotalDurationMinutes));

        return results.size() > MAX_RESULTS ? results.subList(0, MAX_RESULTS) : results;
    }

    /**
     * Enhanced auto-transit search using hub airport heuristic.
     * Uses simulated annealing when the search space is large, otherwise
     * falls back to exhaustive brute-force search.
     * Uses v2 connection time rules (domestic: 45min–4h).
     */
    private List<ItineraryVO> searchAutoTransitEnhanced(String from, String to, String date) {
        Airport depAirport = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, from.toUpperCase(Locale.ROOT)));
        Airport arrAirport = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, to.toUpperCase(Locale.ROOT)));
        if (depAirport == null || arrAirport == null) {
            log.warn("Invalid airport codes in autoTransit: from={}, to={}", from, to);
            return Collections.emptyList();
        }

        boolean isDomestic = isDomesticRoute(from, to, null);
        List<Airport> candidates = findTransitCandidates(depAirport.getId(), arrAirport.getId());
        if (candidates.isEmpty()) {
            log.debug("No hub airports available as transit candidates for {}->{}", from, to);
            return Collections.emptyList();
        }

        TransitRouteData data = prefetchTransitFlights(from, to, date, candidates, isDomestic);

        int totalPairs = countTotalPairs(data);
        List<ItineraryVO> results;
        if (totalPairs <= SA_BRUTE_FORCE_THRESHOLD) {
            log.debug("Using brute-force search ({} pairs) for {}->{}", totalPairs, from, to);
            results = bruteForceSearch(data);
        } else {
            log.debug("Using simulated annealing ({} pairs) for {}->{}", totalPairs, from, to);
            results = runSimulatedAnnealing(data);
        }

        results.sort(Comparator
                .comparing(ItineraryVO::getTotalPrice, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(ItineraryVO::getTotalDurationMinutes));

        log.debug("Auto-transit search {}->{} found {} results from {} candidates",
                from, to, results.size(), candidates.size());

        return results.size() > MAX_RESULTS ? results.subList(0, MAX_RESULTS) : results;
    }

    /**
     * Count total flight-pair combinations across all transit candidates.
     */
    private int countTotalPairs(TransitRouteData data) {
        int total = 0;
        for (int i = 0; i < data.firstLegs.size(); i++) {
            total += data.firstLegs.get(i).size() * data.secondLegs.get(i).size();
        }
        return total;
    }

    /**
     * Batch-prefetch all first-leg and second-leg flights for every candidate
     * transit airport, and compute normalization bounds for the energy function.
     */
    private TransitRouteData prefetchTransitFlights(String from, String to, String date,
                                                   List<Airport> candidates, boolean isDomestic) {
        List<List<FlightVO>> firstLegs = new ArrayList<>();
        List<List<FlightVO>> secondLegs = new ArrayList<>();
        BigDecimal minPrice = null;
        BigDecimal maxPrice = null;
        int minDuration = Integer.MAX_VALUE;
        int maxDuration = 0;

        for (Airport transit : candidates) {
            List<FlightVO> firsts = searchAndFilterFlights(from, transit.getCode(), date);
            List<FlightVO> seconds = searchAndFilterFlights(transit.getCode(), to, date);
            if (firsts.size() > SA_LEG_FLIGHT_LIMIT) {
                firsts = new ArrayList<>(firsts.subList(0, SA_LEG_FLIGHT_LIMIT));
            }
            if (seconds.size() > SA_LEG_FLIGHT_LIMIT) {
                seconds = new ArrayList<>(seconds.subList(0, SA_LEG_FLIGHT_LIMIT));
            }
            firstLegs.add(firsts);
            secondLegs.add(seconds);

            for (FlightVO f : firsts) {
                BigDecimal p = f.getEconomyPrice();
                if (p != null) {
                    minPrice = minPrice == null ? p : minPrice.min(p);
                    maxPrice = maxPrice == null ? p : maxPrice.max(p);
                }
                int d = f.getDurationMinutes() != null ? f.getDurationMinutes() : 0;
                minDuration = Math.min(minDuration, d);
                maxDuration = Math.max(maxDuration, d);
            }
            for (FlightVO s : seconds) {
                BigDecimal p = s.getEconomyPrice();
                if (p != null) {
                    minPrice = minPrice == null ? p : minPrice.min(p);
                    maxPrice = maxPrice == null ? p : maxPrice.max(p);
                }
                int d = s.getDurationMinutes() != null ? s.getDurationMinutes() : 0;
                minDuration = Math.min(minDuration, d);
                maxDuration = Math.max(maxDuration, d);
            }
        }

        // Pair bounds are approximately 2× individual bounds
        if (minPrice != null) {
            minPrice = minPrice.multiply(BigDecimal.valueOf(2));
        }
        if (maxPrice != null) {
            maxPrice = maxPrice.multiply(BigDecimal.valueOf(2));
        }
        minDuration = minDuration * 2;
        maxDuration = maxDuration * 2;

        return new TransitRouteData(candidates, firstLegs, secondLegs, isDomestic,
                minPrice, maxPrice, minDuration, maxDuration);
    }

    /**
     * Search flights for a leg and filter to only NORMAL-status flights.
     */
    private List<FlightVO> searchAndFilterFlights(String from, String to, String date) {
        SearchRequest req = new SearchRequest();
        req.setFrom(from);
        req.setTo(to);
        req.setDate(date);
        List<FlightVO> flights = flightService.searchFlights(req, null, "departure_asc");
        List<FlightVO> filtered = new ArrayList<>();
        for (FlightVO f : flights) {
            if ("NORMAL".equals(f.getStatus())) {
                filtered.add(f);
            }
        }
        return filtered;
    }

    /**
     * Exhaustive brute-force search over all prefetched flight pairs.
     * Used when the search space is small enough.
     */
    private List<ItineraryVO> bruteForceSearch(TransitRouteData data) {
        List<ItineraryVO> results = new ArrayList<>();
        int minConn = data.isDomestic ? DOMESTIC_MIN_CONNECTION : INTERNATIONAL_MIN_CONNECTION;
        int maxConn = data.isDomestic ? DOMESTIC_MAX_CONNECTION : INTERNATIONAL_MAX_CONNECTION;

        for (int t = 0; t < data.transitAirports.size(); t++) {
            Airport transit = data.transitAirports.get(t);
            String transitCity = transit.getCity() != null ? transit.getCity() : transit.getCode();
            List<FlightVO> firsts = data.firstLegs.get(t);
            List<FlightVO> seconds = data.secondLegs.get(t);

            for (FlightVO first : firsts) {
                for (FlightVO second : seconds) {
                    long conn = calculateConnection(first, second);
                    if (conn >= minConn && conn <= maxConn) {
                        results.add(FlightService.buildItinerary(first, second, (int) conn,
                                transitCity, transit.getCode()));
                    }
                }
            }
        }
        return results;
    }

    /**
     * Run the simulated annealing optimization loop.
     * Explores the solution space (transit airport × first-leg × second-leg)
     * using probabilistic acceptance of worse solutions to escape local optima.
     *
     * @return best itineraries found, sorted by energy (best first)
     */
    private List<ItineraryVO> runSimulatedAnnealing(TransitRouteData data) {
        SecureRandom random = new SecureRandom();
        int numTransits = data.transitAirports.size();

        int[] state = findInitialState(data, random);
        if (state.length == 0) {
            return Collections.emptyList();
        }

        double currentEnergy = calculateEnergy(state[0], state[1], state[2], data);
        double bestEnergy = currentEnergy;
        Set<String> visited = new TreeSet<>();
        List<int[]> bestSolutions = new ArrayList<>();
        bestSolutions.add(state.clone());
        visited.add(stateKey(state));

        double temperature = SA_INITIAL_TEMPERATURE;
        int iterations = 0;
        while (temperature > SA_MIN_TEMPERATURE && iterations < SA_MAX_ITERATIONS) {
            int[] neighbor = generateNeighbor(state, numTransits, data, random);
            double neighborEnergy = calculateEnergy(
                    neighbor[0], neighbor[1], neighbor[2], data);

            if (neighborEnergy < Double.MAX_VALUE) {
                double delta = neighborEnergy - currentEnergy;
                if (delta < 0 || random.nextDouble() < Math.exp(-delta / temperature)) {
                    state = neighbor;
                    currentEnergy = neighborEnergy;
                    if (currentEnergy < bestEnergy) {
                        bestEnergy = currentEnergy;
                    }
                    String key = stateKey(state);
                    if (!visited.contains(key)) {
                        visited.add(key);
                        bestSolutions.add(state.clone());
                        if (bestSolutions.size() > SA_BEST_SOLUTIONS_LIMIT) {
                            bestSolutions.remove(0);
                        }
                    }
                }
            }
            temperature *= SA_COOLING_RATE;
            iterations++;
        }

        bestSolutions.sort((a, b) -> Double.compare(
                calculateEnergy(a[0], a[1], a[2], data),
                calculateEnergy(b[0], b[1], b[2], data)));

        List<ItineraryVO> results = new ArrayList<>();
        for (int[] sol : bestSolutions) {
            ItineraryVO itinerary = buildItineraryFromState(sol, data);
            if (itinerary != null) {
                results.add(itinerary);
            }
            if (results.size() >= MAX_RESULTS) {
                break;
            }
        }
        return results;
    }

    /**
     * Find a valid initial state by random sampling.
     * @return {transitIdx, firstIdx, secondIdx} or empty array if none found
     */
    private int[] findInitialState(TransitRouteData data, SecureRandom random) {
        for (int attempt = 0; attempt < SA_MAX_ITERATIONS; attempt++) {
            int t = random.nextInt(data.transitAirports.size());
            List<FlightVO> firsts = data.firstLegs.get(t);
            List<FlightVO> seconds = data.secondLegs.get(t);
            if (firsts.isEmpty() || seconds.isEmpty()) {
                continue;
            }
            int f = random.nextInt(firsts.size());
            int s = random.nextInt(seconds.size());
            if (calculateEnergy(t, f, s, data) < Double.MAX_VALUE) {
                return new int[]{t, f, s};
            }
        }
        return new int[0];
    }

    /**
     * Generate a neighbor state by randomly perturbing one dimension.
     * Operations: (0) replace first-leg flight, (1) replace second-leg flight,
     * (2) change transit airport.
     */
    private int[] generateNeighbor(int[] state, int numTransits,
                                  TransitRouteData data, SecureRandom random) {
        int[] neighbor = state.clone();
        int op = random.nextInt(SA_NUM_NEIGHBOR_OPS);
        if (op == 0) {
            List<FlightVO> firsts = data.firstLegs.get(neighbor[0]);
            if (firsts.size() > 1) {
                neighbor[1] = random.nextInt(firsts.size());
            }
        } else if (op == 1) {
            List<FlightVO> seconds = data.secondLegs.get(neighbor[0]);
            if (seconds.size() > 1) {
                neighbor[2] = random.nextInt(seconds.size());
            }
        } else {
            if (numTransits > 1) {
                int newT = random.nextInt(numTransits);
                while (newT == neighbor[0]) {
                    newT = random.nextInt(numTransits);
                }
                neighbor[0] = newT;
                List<FlightVO> firsts = data.firstLegs.get(newT);
                List<FlightVO> seconds = data.secondLegs.get(newT);
                if (!firsts.isEmpty()) {
                    neighbor[1] = random.nextInt(firsts.size());
                }
                if (!seconds.isEmpty()) {
                    neighbor[2] = random.nextInt(seconds.size());
                }
            }
        }
        return neighbor;
    }

    /**
     * Calculate the energy (cost) of a solution state. Lower is better.
     * Returns Double.MAX_VALUE for invalid states (bad connection time).
     *
     * Energy = w_price * priceNorm + w_duration * durationNorm
     *        + w_layover * layoverDev + w_airline * airlinePenalty
     */
    private double calculateEnergy(int transitIdx, int firstIdx,
                                   int secondIdx, TransitRouteData data) {
        List<FlightVO> firsts = data.firstLegs.get(transitIdx);
        List<FlightVO> seconds = data.secondLegs.get(transitIdx);
        if (firstIdx >= firsts.size() || secondIdx >= seconds.size()) {
            return Double.MAX_VALUE;
        }
        FlightVO first = firsts.get(firstIdx);
        FlightVO second = seconds.get(secondIdx);

        long connection = calculateConnection(first, second);
        int minConn = data.isDomestic ? DOMESTIC_MIN_CONNECTION : INTERNATIONAL_MIN_CONNECTION;
        int maxConn = data.isDomestic ? DOMESTIC_MAX_CONNECTION : INTERNATIONAL_MAX_CONNECTION;
        if (connection < minConn || connection > maxConn) {
            return Double.MAX_VALUE;
        }

        BigDecimal price = BigDecimal.ZERO;
        if (first.getEconomyPrice() != null) {
            price = price.add(first.getEconomyPrice());
        }
        if (second.getEconomyPrice() != null) {
            price = price.add(second.getEconomyPrice());
        }
        int duration = calculateTotalDuration(first, second);

        double priceScore = normalizeDecimal(price, data.minPrice, data.maxPrice);
        double durationScore = normalizeInt(duration, data.minDuration, data.maxDuration);
        int optimalLayover = data.isDomestic
                ? SA_OPTIMAL_LAYOVER_DOMESTIC : SA_OPTIMAL_LAYOVER_INTERNATIONAL;
        double layoverScore = Math.abs(connection - optimalLayover) / (double) maxConn;
        double airlineScore = Objects.equals(first.getAirlineName(), second.getAirlineName())
                ? 0.0 : 1.0;

        return SA_WEIGHT_PRICE * priceScore + SA_WEIGHT_DURATION * durationScore
                + SA_WEIGHT_LAYOVER * layoverScore + SA_WEIGHT_AIRLINE * airlineScore;
    }

    /**
     * Calculate connection time in minutes between two flights, handling cross-day.
     * Tries +1 and +2 days to cover overnight connections.
     */
    private long calculateConnection(FlightVO first, FlightVO second) {
        long conn = Duration.between(first.getArrivalTime(), second.getDepartureTime()).toMinutes();
        if (conn < 0) {
            for (int days = 1; days <= 2; days++) {
                long crossDayConn = Duration.between(first.getArrivalTime(),
                        second.getDepartureTime().plusDays(days)).toMinutes();
                if (crossDayConn >= 0) {
                    conn = crossDayConn;
                    break;
                }
            }
        }
        return conn;
    }

    /**
     * Calculate total travel duration from first departure to second arrival.
     */
    private int calculateTotalDuration(FlightVO first, FlightVO second) {
        int duration = (int) Duration.between(
                first.getDepartureTime(), second.getArrivalTime()).toMinutes();
        if (duration < 0) {
            duration = (int) Duration.between(
                    first.getDepartureTime(), second.getArrivalTime().plusDays(1)).toMinutes();
        }
        return duration;
    }

    /**
     * Normalize a BigDecimal value to [0, 1] range.
     */
    private double normalizeDecimal(BigDecimal value, BigDecimal min, BigDecimal max) {
        if (min == null || max == null || max.compareTo(min) == 0) {
            return 0.0;
        }
        return value.subtract(min)
                .divide(max.subtract(min), SA_PRICE_SCALE, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * Normalize an int value to [0, 1] range.
     */
    private double normalizeInt(int value, int min, int max) {
        if (max == min) {
            return 0.0;
        }
        return (double) (value - min) / (double) (max - min);
    }

    /**
     * Build an ItineraryVO from an SA state tuple.
     * @return itinerary or null if the state is invalid
     */
    private ItineraryVO buildItineraryFromState(int[] state, TransitRouteData data) {
        FlightVO first = data.firstLegs.get(state[0]).get(state[1]);
        FlightVO second = data.secondLegs.get(state[0]).get(state[2]);

        long connection = calculateConnection(first, second);
        int minConn = data.isDomestic ? DOMESTIC_MIN_CONNECTION : INTERNATIONAL_MIN_CONNECTION;
        int maxConn = data.isDomestic ? DOMESTIC_MAX_CONNECTION : INTERNATIONAL_MAX_CONNECTION;
        if (connection < minConn || connection > maxConn) {
            return null;
        }

        Airport transit = data.transitAirports.get(state[0]);
        String transitCity = transit.getCity() != null ? transit.getCity() : transit.getCode();
        return FlightService.buildItinerary(first, second, (int) connection, transitCity, transit.getCode());
    }

    /**
     * Encode an SA state as a string key for deduplication.
     */
    private String stateKey(int[] state) {
        return state[0] + ":" + state[1] + ":" + state[2];
    }

    /**
     * Find top hub airports (by flight count) excluding departure and arrival airports.
     * Returns up to {@value #SA_TRANSIT_CANDIDATE_LIMIT} candidates for SA optimization.
     */
    private List<Airport> findTransitCandidates(Long depAirportId, Long arrAirportId) {
        List<Map<String, Object>> hubRows = flightMapper.selectMaps(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Flight>()
                        .select("departure_airport_id", "count(*) as flight_count")
                        .eq("is_archived", false)
                        .gt("departure_time", LocalDateTime.now())
                        .groupBy("departure_airport_id")
                        .orderByDesc("flight_count")
                        .last("LIMIT " + SA_TRANSIT_CANDIDATE_LIMIT));

        List<Long> hubAirportIds = new ArrayList<>();
        for (Map<String, Object> row : hubRows) {
            Long airportId = (Long) row.get("departure_airport_id");
            if (airportId != null && !airportId.equals(depAirportId) && !airportId.equals(arrAirportId)) {
                hubAirportIds.add(airportId);
            }
        }

        if (hubAirportIds.isEmpty()) {
            return Collections.emptyList();
        }

        return airportMapper.selectBatchIds(hubAirportIds);
    }

    /**
     * Enrich itineraries with price comparison and luggage through-check info.
     * Returns typed {@link TransitV2ResultVO} objects instead of untyped Maps.
     */
    public List<TransitV2ResultVO> enrichItineraries(
            List<ItineraryVO> itineraries, String from, String to, String date,
            TransitSortMode sortMode) {

        // Search direct flights for price comparison.
        // First try the L2 route cache (avoids duplicate search when the user has
        // already searched the direct route), then fall back to a fresh search.
        BigDecimal directMinPrice = null;
        try {
            LocalDate directDate = LocalDate.parse(date);
            directMinPrice = flightRouteCacheService.getDirectMinPrice(from, to, directDate);

            if (directMinPrice == null) {
                SearchRequest directReq = new SearchRequest();
                directReq.setFrom(from);
                directReq.setTo(to);
                directReq.setDate(date);
                List<FlightVO> directFlights = flightService.searchFlights(directReq, null, "price_asc");
                if (!directFlights.isEmpty()) {
                    directMinPrice = directFlights.stream()
                            .map(FlightVO::getEconomyPrice)
                            .filter(Objects::nonNull)
                            .min(BigDecimal::compareTo)
                            .orElse(null);
                }
            }
        } catch (Exception e) {
            log.debug("Failed to fetch direct flight prices for comparison: {}", e.getMessage());
        }

        List<TransitV2ResultVO> enrichedList = new ArrayList<>();
        for (ItineraryVO itinerary : itineraries) {
            BigDecimal priceDiff = null;
            Boolean isCheaperThanDirect = null;
            Boolean hasDirectFlight = false;

            if (directMinPrice != null && itinerary.getTotalPrice() != null) {
                priceDiff = itinerary.getTotalPrice().subtract(directMinPrice);
                isCheaperThanDirect = priceDiff.compareTo(BigDecimal.ZERO) < 0;
                hasDirectFlight = true;
            }

            Map<String, Object> rawLuggage = analyzeLuggageThroughCheck(itinerary.getSegments());
            TransitV2ResultVO.LuggageInfoVO luggageInfo = new TransitV2ResultVO.LuggageInfoVO(
                    (boolean) rawLuggage.get("throughCheck"),
                    (String) rawLuggage.get("reason"),
                    (String) rawLuggage.get("type"));

            TransitV2ResultVO result = new TransitV2ResultVO(
                    itinerary.getSegments(),
                    itinerary.getTotalDurationMinutes(),
                    itinerary.getConnectionMinutes(),
                    itinerary.getTotalPrice(),
                    itinerary.getDepartureCity(),
                    itinerary.getArrivalCity(),
                    itinerary.getDepartureTime(),
                    itinerary.getArrivalTime(),
                    itinerary.getTransitCity(),
                    itinerary.getTransitAirport(),
                    directMinPrice,
                    priceDiff,
                    isCheaperThanDirect,
                    hasDirectFlight,
                    luggageInfo);

            enrichedList.add(result);
        }

        // Apply requested sort
        switch (sortMode != null ? sortMode : TransitSortMode.TOTAL_PRICE) {
            case TOTAL_DURATION:
                enrichedList.sort(Comparator.comparingInt(TransitV2ResultVO::getTotalDurationMinutes));
                break;
            case TOTAL_PRICE:
                enrichedList.sort(Comparator.comparing(TransitV2ResultVO::getTotalPrice,
                        Comparator.nullsLast(Comparator.naturalOrder())));
                break;
            case LAYOVER_TIME:
                enrichedList.sort(Comparator.comparingInt(TransitV2ResultVO::getConnectionMinutes));
                break;
            default:
                break;
        }

        return enrichedList;
    }

    /**
     * Analyze luggage through-check status based on flight segments.
     *
     * Rules:
     * - Same airline on both segments: luggage through-check (checked through to final destination)
     * - Different airlines with interline agreement (simplified: major Chinese airlines): through-check
     * - Different airlines no agreement: must collect and re-check luggage at transit
     * - International-to-domestic or domestic-to-international: must collect luggage at transit
     *
     * Returns a map with { throughCheck: boolean, reason: string, icon: string }
     */
    private Map<String, Object> analyzeLuggageThroughCheck(List<FlightVO> segments) {
        Map<String, Object> luggageInfo = new LinkedHashMap<>();

        if (segments == null || segments.size() < 2) {
            luggageInfo.put("throughCheck", true);
            luggageInfo.put("reason", "直飞航班");
            luggageInfo.put("type", "DIRECT");
            return luggageInfo;
        }

        FlightVO first = segments.get(0);
        FlightVO second = segments.get(1);

        String airline1 = first.getAirlineName();
        String airline2 = second.getAirlineName();

        // Same airline -> through-check
        if (airline1 != null && airline1.equals(airline2)) {
            luggageInfo.put("throughCheck", true);
            luggageInfo.put("reason", "同一航空公司，行李直挂至目的地");
            luggageInfo.put("type", "SAME_AIRLINE");
            return luggageInfo;
        }

        // Check for major Chinese airline interline agreements
        // CA (Air China), MU (China Eastern), CZ (China Southern) have broad interline agreements
        String code1 = first.getAirlineCode();
        String code2 = second.getAirlineCode();

        Set<String> chineseMajorAirlines = Set.of("CA", "MU", "CZ", "HU", "3U", "ZH", "MF", "SC", "FM");
        if (code1 != null && code2 != null
                && chineseMajorAirlines.contains(code1.toUpperCase(Locale.ROOT))
                && chineseMajorAirlines.contains(code2.toUpperCase(Locale.ROOT))) {
            luggageInfo.put("throughCheck", true);
            luggageInfo.put("reason", "中国主要航司间通常支持行李直挂，建议在中转柜台确认");
            luggageInfo.put("type", "INTERLINE");
            return luggageInfo;
        }

        // Different airlines without known interline -> may need to re-check
        luggageInfo.put("throughCheck", false);
        luggageInfo.put("reason", "不同航空公司，可能需在中转地提取行李重新托运");
        luggageInfo.put("type", "SELF_TRANSFER");
        return luggageInfo;
    }

    /**
     * Determine if a route is domestic based on airport codes.
     * Chinese airports use 3-letter IATA codes (e.g., PEK, SHA, CAN).
     * Hong Kong/Macau/Taiwan (HKG, MFM, TPE) are treated as international for transit purposes.
     */
    private boolean isDomesticRoute(String from, String to, String via) {
        Set<String> specialRegions = Set.of("HKG", "MFM", "TPE", "KHH", "RMQ");
        return !specialRegions.contains(from.toUpperCase(Locale.ROOT))
                && !specialRegions.contains(to.toUpperCase(Locale.ROOT))
                && (via == null || !specialRegions.contains(via.toUpperCase(Locale.ROOT)));
    }
}