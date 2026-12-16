package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.exception.BadRequestException;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Slf4j
public class FlightDataService {

    private final AviationStackService aviationStackService;
    private final LocalFlightService localFlightService;
    private final FlightMapper flightMapper;
    private final MlFlightScheduleService mlScheduleService;
    private final AirportMapper airportMapper;
    private final AirlineMapper airlineMapper;
    private final RouteService routeService;

    @Value("${flight.mock.aviation-stack-enabled:false}")
    private boolean aviationStackEnabled;

    /**
     * Search flights: if active flights already exist in DB for the route/date,
     * return them directly. Otherwise, generate new flights in priority order:
     *   1. ML prediction (AI server /api/ml/generate-schedule)
     *   2. AviationStack API (if enabled)
     *   3. Local mock generation
     *
     * <p>On-demand generation is only performed for routes enabled in the
     * routes table (the single authority on which routes should have flights).
     * For disabled routes without existing flights, an empty list is returned
     * immediately so the caller can suggest transit alternatives instead.
     */
    public List<Flight> searchFlights(String date, String from, String to) {
        if (from != null && to != null && from.equalsIgnoreCase(to)) {
            throw new BadRequestException("出发城市与到达城市不能相同");
        }

        // Check database first to avoid duplicate generation on repeated calls or restarts
        List<Flight> existingFlights = findExistingFlights(date, from, to);
        if (!existingFlights.isEmpty()) {
            log.info("Using existing {} flights for {} -> {} on {}", existingFlights.size(), from, to, date);
            return existingFlights;
        }

        // Only generate flights on demand for routes enabled in the routes table.
        if (!isPopularRoute(from, to)) {
            log.info("Route {} -> {} is not enabled in the routes table and has no existing flights, returning empty list", from, to);
            return Collections.emptyList();
        }

        // 1. PRIMARY: ML prediction (LocalFlightService already persists flights)
        List<Flight> flights = mlScheduleService.generateFlights(date, from, to);
        if (flights != null && !flights.isEmpty()) {
            log.info("ML prediction: {} flights for {} -> {} on {}", flights.size(), from, to, date);
            return flights;
        }

        // 2. FALLBACK: AviationStack (raw data needs persistence + seats)
        if (aviationStackEnabled) {
            flights = aviationStackService.searchFlights(from, to, date);
            if (flights != null && !flights.isEmpty()) {
                persistAndGenerateSeats(flights, date, from, to);
                return flights;
            }
        }

        // 3. LAST RESORT: Local mock (LocalFlightService already persists flights)
        return localFlightService.generateFlights(date, from, to);
    }

    /**
     * Whether the route is enabled in the routes table (the single authority
     * on which routes should have flights). Delegates to the cached
     * {@link RouteService#isEnabledRoute(String, String)} check, replacing the
     * old popular-routes configuration lookup.
     */
    private boolean isPopularRoute(String from, String to) {
        return routeService.isEnabledRoute(from, to);
    }

    private List<Flight> findExistingFlights(String date, String from, String to) {
        if (date == null || from == null || to == null) {
            return Collections.emptyList();
        }

        Airport depAirport = findAirportByCode(from);
        Airport arrAirport = findAirportByCode(to);
        if (depAirport == null || arrAirport == null) {
            return Collections.emptyList();
        }

        LocalDate flightDate;
        try {
            flightDate = LocalDate.parse(date);
        } catch (Exception e) {
            return Collections.emptyList();
        }

        LocalDateTime dayStart = flightDate.atStartOfDay();
        LocalDateTime dayEnd = flightDate.plusDays(1).atStartOfDay();

        long count = flightMapper.countActiveFlightsByRouteAndDate(
                depAirport.getId(), arrAirport.getId(), dayStart, dayEnd);
        if (count == 0) {
            return Collections.emptyList();
        }

        return flightMapper.selectList(
                new LambdaQueryWrapper<Flight>()
                        .eq(Flight::getDepartureAirportId, depAirport.getId())
                        .eq(Flight::getArrivalAirportId, arrAirport.getId())
                        .ge(Flight::getDepartureTime, dayStart)
                        .lt(Flight::getDepartureTime, dayEnd)
                        .eq(Flight::getIsArchived, false));
    }

    private Airport findAirportByCode(String code) {
        return airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>()
                        .eq(Airport::getCode, code.toUpperCase(Locale.ROOT)));
    }

    private void persistAndGenerateSeats(List<Flight> flights, String date,
                                          String from, String to) {
        LocalDate flightDate = LocalDate.parse(date);
        String fromUpper = from.toUpperCase(Locale.ROOT);
        String toUpper = to.toUpperCase(Locale.ROOT);
        for (Flight flight : flights) {
            flight.setCreatedAt(java.time.LocalDateTime.now());
            if (flight.getDepDate() == null && flight.getDepartureTime() != null) {
                flight.setDepDate(flight.getDepartureTime().toLocalDate());
            }
            flightMapper.insert(flight);

            Airline airline = airlineMapper.selectById(flight.getAirlineId());
            String airlineCode = airline != null ? airline.getCode() : null;
            BigDecimal basePrice = localFlightService.determineBasePrice(
                    fromUpper, toUpper, flightDate,
                    flight.getDepartureTime().toLocalTime(),
                    airlineCode,
                    flight.getAircraftType(),
                    0);
            localFlightService.generateCabinsAndSeats(flight, basePrice, flightDate);
        }
    }
}