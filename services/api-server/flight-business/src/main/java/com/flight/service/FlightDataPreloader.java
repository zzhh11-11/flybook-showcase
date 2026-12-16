package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airport;
import com.flight.entity.Route;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Preloads flight data for enabled routes on application startup.
 *
 * <p>This service improves user experience by pre-generating flight data for
 * enabled routes (routes 表, the single authority on which routes should have
 * flights) before the first user request arrives. This eliminates the 3-8
 * second wait time for on-demand flight generation.
 *
 * <p>The preloader runs asynchronously after application startup to avoid
 * delaying the application's readiness.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FlightDataPreloader implements CommandLineRunner {

    private final FlightDataService flightDataService;
    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;
    private final RouteService routeService;

    @Value("${flight.preloader.enabled:true}")
    private boolean preloaderEnabled;

    @Value("${flight.preloader.days-ahead:7}")
    private int daysAhead;

    @Value("${flight.preloader.delay-ms:5000}")
    private long delayMs;

    @Override
    public void run(String... args) {
        if (!preloaderEnabled) {
            log.info("Flight data preloader is disabled");
            return;
        }

        log.info("Flight data preloader scheduled: {} days ahead, {}ms delay",
                daysAhead, delayMs);

        // Run preloading asynchronously to not block application startup
        preloadAsync();
    }

    @Async("eventExecutor")
    public void preloadAsync() {
        // Wait a bit for other services to initialize
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Flight preloader interrupted, skipping");
            return;
        }

        log.info("Starting flight data preloading...");
        long startTime = System.currentTimeMillis();
        AtomicInteger totalFlights = new AtomicInteger(0);
        AtomicInteger totalRoutes = new AtomicInteger(0);

        LocalDate today = LocalDate.now();

        List<Route> routes = routeService.listEnabledRoutes();
        log.info("Preloading {} enabled route(s) from the routes table", routes.size());

        for (Route route : routes) {
            String from = route.getFromCode();
            String to = route.getToCode();

            for (int i = 0; i < daysAhead; i++) {
                LocalDate date = today.plusDays(i);
                try {
                    int count = preloadForRouteAndDate(from, to, date.toString());
                    totalFlights.addAndGet(count);
                    if (count > 0) {
                        totalRoutes.incrementAndGet();
                    }
                } catch (Exception e) {
                    log.warn("Failed to preload flights for {} -> {} on {}: {}",
                            from, to, date, e.getMessage());
                }
            }
        }

        long duration = System.currentTimeMillis() - startTime;
        log.info("Flight data preloading completed: {} flights generated for {} route-date combinations in {}ms",
                totalFlights.get(), totalRoutes.get(), duration);
    }

    /**
     * Preload flights for a single route and date.
     * Returns the number of flights generated (0 if already exists).
     */
    private int preloadForRouteAndDate(String from, String to, String date) {
        if (hasActiveFlights(from, to, date)) {
            log.info("Skipping preload for {} -> {} on {}: active flights already exist", from, to, date);
            return 0;
        }

        try {
            List<?> flights = flightDataService.searchFlights(date, from, to);
            if (flights != null && !flights.isEmpty()) {
                log.debug("Preloaded {} flights for {} -> {} on {}",
                        flights.size(), from, to, date);
                return flights.size();
            }
        } catch (Exception e) {
            log.warn("Failed to preload flights for {} -> {} on {}: {}",
                    from, to, date, e.getMessage());
        }
        return 0;
    }

    private boolean hasActiveFlights(String from, String to, String date) {
        Airport depAirport = findAirportByCode(from);
        Airport arrAirport = findAirportByCode(to);
        if (depAirport == null || arrAirport == null) {
            return false;
        }

        LocalDate flightDate;
        try {
            flightDate = LocalDate.parse(date);
        } catch (Exception e) {
            return false;
        }

        LocalDateTime dayStart = flightDate.atStartOfDay();
        LocalDateTime dayEnd = flightDate.plusDays(1).atStartOfDay();

        long count = flightMapper.countActiveFlightsByRouteAndDate(
                depAirport.getId(), arrAirport.getId(), dayStart, dayEnd);
        return count > 0;
    }

    private Airport findAirportByCode(String code) {
        return airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>()
                        .eq(Airport::getCode, code.toUpperCase(Locale.ROOT)));
    }
}