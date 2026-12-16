package com.flight.service;

import com.flight.dto.response.FlightCoverageFillTaskVO;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.entity.Route;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Daily task that automatically fills missing routes with generated flights.
 * <ul>
 *   <li>Runs at 03:00 every day (after the sustainability preloader).</li>
 *   <li>Scans target routes from the routes table (enabled=1, the single
 *       authority on which routes should have flights) and skips routes that
 *       already have at least one active flight.</li>
 *   <li>For each missing route, generates flights for the next N days unless
 *       the route/date already has enough active flights.</li>
 *   <li>Stops when the configured daily maximum number of generated flights
 *       is reached.</li>
 *   <li>Uses a distributed Redisson lock so only one instance runs in a
 *       multi-instance deployment.</li>
 * </ul>
 */
@Slf4j
@Service
public class FlightCoverageFillTask {

    private final RouteService routeService;
    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;
    private final LocalFlightService localFlightService;
    private final RedissonClient redissonClient;
    private final MeterRegistry meterRegistry;
    private final Executor executor;

    @Value("${flight.coverage-fill.enabled:true}")
    private boolean enabled;

    @Value("${flight.sustainability.min-flights-per-route-day:5}")
    private int minFlightsPerRouteDay;

    @Value("${flight.coverage-fill.max-flights-per-day:30000}")
    private int maxFlightsPerDay;

    @Value("${flight.coverage-fill.days-ahead:7}")
    private int daysAhead;

    @Value("${flight.coverage-fill.lock-key:coverage:fill:lock}")
    private String lockKey;

    /** 手工补全任务允许的最大天数。 */
    private static final int MAX_FILL_DAYS = 30;
    /** 手工补全任务单次允许的最大航班数。 */
    private static final int MAX_FILL_FLIGHTS = 50000;
    private static final long LOCK_TTL_SECONDS = 600;
    private static final int MAX_ERROR_MESSAGES = 10;

    private final ConcurrentHashMap<String, FlightCoverageFillTaskVO> tasks = new ConcurrentHashMap<>();

    public FlightCoverageFillTask(RouteService routeService,
                                  FlightMapper flightMapper,
                                  AirportMapper airportMapper,
                                  LocalFlightService localFlightService,
                                  RedissonClient redissonClient,
                                  MeterRegistry meterRegistry,
                                  @Qualifier("eventExecutor") Executor executor) {
        this.routeService = routeService;
        this.flightMapper = flightMapper;
        this.airportMapper = airportMapper;
        this.localFlightService = localFlightService;
        this.redissonClient = redissonClient;
        this.meterRegistry = meterRegistry;
        this.executor = executor;
    }

    /**
     * Daily scheduled coverage fill. Runs at 03:00 after the 02:00 preloader.
     */
    @Scheduled(cron = "0 0 3 * * ?")
    public void fillCoverage() {
        if (!enabled) {
            log.debug("Flight coverage fill task is disabled");
            return;
        }
        submitTaskInternal(LocalDate.now(), daysAhead, maxFlightsPerDay, true);
    }

    /**
     * Manually submit a coverage fill task. Runs asynchronously and returns
     * the task ID immediately.
     */
    public String submitManualFill(LocalDate startDate, int days, int maxFlights) {
        if (startDate == null) {
            throw new BadRequestException("startDate 不能为空");
        }
        if (days < 1 || days > MAX_FILL_DAYS) {
            throw new BadRequestException("days 必须在 1-30 之间");
        }
        if (maxFlights < 1 || maxFlights > MAX_FILL_FLIGHTS) {
            throw new BadRequestException("maxFlights 必须在 1-50000 之间");
        }
        return submitTaskInternal(startDate, days, maxFlights, false);
    }

    /**
     * Retrieve the current status of a coverage fill task by its ID.
     *
     * @throws ResourceNotFoundException if the task does not exist
     */
    public FlightCoverageFillTaskVO getTask(String taskId) {
        FlightCoverageFillTaskVO task = tasks.get(taskId);
        if (task == null) {
            throw new ResourceNotFoundException("任务");
        }
        return task;
    }

    /**
     * Cancel a running coverage fill task. Idempotent for already-terminal tasks.
     *
     * @throws ResourceNotFoundException if the task does not exist
     */
    public void cancelTask(String taskId) {
        FlightCoverageFillTaskVO task = tasks.get(taskId);
        if (task == null) {
            throw new ResourceNotFoundException("任务");
        }
        updateTask(task, t -> {
            if (isTerminalStatus(t.getStatus())) {
                return;
            }
            t.setStatus("CANCELLED");
            t.setEndTime(LocalDateTime.now());
            t.setCancelled(true);
        });
    }

    private boolean isTerminalStatus(String status) {
        return "SUCCESS".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }

    private String submitTaskInternal(LocalDate startDate, int days, int maxFlights, boolean useLock) {
        String taskId = "cf-" + UUID.randomUUID().toString().replace("-", "");
        FlightCoverageFillTaskVO task = FlightCoverageFillTaskVO.builder()
                .taskId(taskId)
                .status("RUNNING")
                .startTime(LocalDateTime.now())
                .errors(new ArrayList<>())
                .build();
        tasks.put(taskId, task);

        CompletableFuture.runAsync(() -> {
            try {
                if (useLock) {
                    runWithLock(startDate, days, maxFlights, task);
                } else {
                    doFill(startDate, days, maxFlights, task);
                }
            } catch (Exception e) {
                log.error("Coverage fill task {} failed", taskId, e);
                updateTask(task, t -> {
                    t.setStatus("FAILED");
                    t.setEndTime(LocalDateTime.now());
                    addError(t, e.getMessage());
                });
            }
        }, executor);

        return taskId;
    }

    private void runWithLock(LocalDate startDate, int days, int maxFlights, FlightCoverageFillTaskVO task) {
        RLock lock = redissonClient.getLock(lockKey);
        boolean acquired = false;
        try {
            acquired = lock.tryLock(0, LOCK_TTL_SECONDS, TimeUnit.SECONDS);
            if (!acquired) {
                log.info("Coverage fill lock already held by another instance, skipping");
                updateTask(task, t -> {
                    t.setStatus("FAILED");
                    t.setEndTime(LocalDateTime.now());
                    addError(t, "Lock already held by another instance");
                });
                return;
            }
            doFill(startDate, days, maxFlights, task);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            updateTask(task, t -> {
                t.setStatus("FAILED");
                t.setEndTime(LocalDateTime.now());
                addError(t, "Lock acquisition interrupted");
            });
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void doFill(LocalDate startDate, int days, int maxFlights, FlightCoverageFillTaskVO task) {
        log.info("Coverage fill task {} started (startDate={}, days={}, maxFlights={})",
                task.getTaskId(), startDate, days, maxFlights);
        long overallStart = System.currentTimeMillis();

        List<Route> targetRoutes = routeService.listEnabledRoutes();
        if (targetRoutes == null || targetRoutes.isEmpty()) {
            log.warn("Coverage fill task {}: no target routes loaded", task.getTaskId());
            updateTask(task, t -> {
                t.setStatus("SUCCESS");
                t.setEndTime(LocalDateTime.now());
            });
            return;
        }

        Map<String, Airport> codeToAirport = loadAirportCache();
        Map<Long, Airport> idToAirport = codeToAirport.values().stream()
                .collect(Collectors.toMap(Airport::getId, a -> a, (a, b) -> a));
        Set<String> coveredRouteKeys = loadCoveredRouteKeys(idToAirport);
        Map<LocalDate, Map<Long, Set<String>>> usedFlightNosByDate = new ConcurrentHashMap<>();

        List<Route> missingRoutes = targetRoutes.stream()
                .filter(r -> !coveredRouteKeys.contains(r.getFromCode() + "-" + r.getToCode()))
                .sorted(Comparator.comparing(Route::getPriority).reversed())
                .collect(Collectors.toList());

        int routesToProcess = missingRoutes.size();
        updateTask(task, t -> t.setTotalRoutesToProcess(routesToProcess));

        AtomicInteger processedRoutes = new AtomicInteger(0);
        AtomicInteger generatedFlights = new AtomicInteger(0);
        AtomicInteger failedRoutes = new AtomicInteger(0);

        for (Route route : missingRoutes) {
            if (task.isCancelled()) {
                log.info("Coverage fill task {} was cancelled, stopping",
                        task.getTaskId());
                break;
            }
            if (generatedFlights.get() >= maxFlights) {
                log.info("Coverage fill task {} reached flight limit ({}), stopping",
                        task.getTaskId(), maxFlights);
                break;
            }

            processedRoutes.incrementAndGet();
            boolean anyDateGenerated = false;
            boolean anyDateEligible = false;
            int routeGenerated = 0;

            for (int i = 0; i < days; i++) {
                if (task.isCancelled()) {
                    break;
                }

                LocalDate date = startDate.plusDays(i);
                try {
                    Airport depAirport = codeToAirport.get(route.getFromCode());
                    Airport arrAirport = codeToAirport.get(route.getToCode());
                    if (depAirport == null || arrAirport == null) {
                        log.warn("Unknown airport(s) for route {} -> {}, skipping",
                                route.getFromCode(), route.getToCode());
                        addError(task, route.getFromCode() + "-" + route.getToCode() + ": unknown airport");
                        break;
                    }

                    LocalDateTime dayStart = LocalDateTime.of(date, LocalTime.MIN);
                    LocalDateTime dayEnd = LocalDateTime.of(date, LocalTime.MAX);
                    long existing = flightMapper.countActiveFlightsByRouteAndDate(
                            depAirport.getId(), arrAirport.getId(), dayStart, dayEnd);
                    int threshold = route.getDailyMinFlights() != null && route.getDailyMinFlights() > 0
                            ? route.getDailyMinFlights() : minFlightsPerRouteDay;
                    if (existing >= threshold) {
                        log.debug("Route {} -> {} on {} already has {} active flight(s) (threshold={}), skipping",
                                route.getFromCode(), route.getToCode(), date, existing, threshold);
                        continue;
                    }

                    anyDateEligible = true;

                    // Bypass the ordinary-route guard in FlightDataService.searchFlights
                    // by directly using the local fallback generator. Coverage fill is
                    // explicitly allowed to generate flights for ordinary routes.
                    // Pass allowPast=true so historical dates can be backfilled.
                    Map<Long, Set<String>> preloaded = usedFlightNosByDate.computeIfAbsent(date,
                            d -> localFlightService.loadExistingFlightNosByAirlineForDate(d));
                    int remaining = maxFlights - generatedFlights.get();
                    if (remaining <= 0) {
                        break;
                    }
                    List<Flight> flights = localFlightService.generateFlights(
                            date.toString(), route.getFromCode(), route.getToCode(), true, preloaded, remaining);
                    if (flights != null && !flights.isEmpty()) {
                        int count = flights.size();
                        generatedFlights.addAndGet(count);
                        routeGenerated += count;
                        anyDateGenerated = true;
                        log.debug("Generated {} flights for {} -> {} on {}",
                                count, route.getFromCode(), route.getToCode(), date);
                        if (generatedFlights.get() >= maxFlights) {
                            log.info("Coverage fill task {} reached flight limit ({}) after generating {} flights",
                                    task.getTaskId(), maxFlights, generatedFlights.get());
                            break;
                        }
                    }
                } catch (Exception e) {
                    String msg = e.getMessage();
                    if (msg != null && msg.contains("uk_flight_no_departure")) {
                        log.warn("Flight number conflict for {} -> {} on {}: {}",
                                route.getFromCode(), route.getToCode(), date, msg);
                        addError(task, route.getFromCode() + "-" + route.getToCode() + "@" + date + ": flight number conflict");
                    } else {
                        log.warn("Failed to generate flights for {} -> {} on {}: {}",
                                route.getFromCode(), route.getToCode(), date, msg);
                        addError(task, route.getFromCode() + "-" + route.getToCode() + "@" + date + ": " + msg);
                    }
                }
            }

            // A route is considered failed only if it was eligible for generation
            // (at least one date had fewer flights than the threshold) but no
            // flights could be generated. Routes whose dates are all already
            // covered are treated as successful no-ops.
            if (!anyDateGenerated && anyDateEligible) {
                failedRoutes.incrementAndGet();
            }

            updateTask(task, t -> {
                t.setProcessedRoutes(processedRoutes.get());
                t.setGeneratedFlights(generatedFlights.get());
                t.setFailedRoutes(failedRoutes.get());
            });

            if (routeGenerated > 0) {
                log.debug("Coverage fill route {} -> {} generated {} flights",
                        route.getFromCode(), route.getToCode(), routeGenerated);
            }
        }

        long elapsedMs = System.currentTimeMillis() - overallStart;
        boolean allFailed = routesToProcess > 0 && failedRoutes.get() == routesToProcess;
        String finalStatus;
        if (task.isCancelled()) {
            finalStatus = "CANCELLED";
        } else {
            finalStatus = allFailed ? "FAILED" : "SUCCESS";
        }
        updateTask(task, t -> {
            t.setStatus(finalStatus);
            t.setEndTime(LocalDateTime.now());
            t.setProcessedRoutes(processedRoutes.get());
            t.setGeneratedFlights(generatedFlights.get());
            t.setFailedRoutes(failedRoutes.get());
        });

        log.info("Coverage fill task {} completed: status={}, routes={}/{}, generated={}, failed={}, elapsed={}ms",
                task.getTaskId(), finalStatus,
                processedRoutes.get(), routesToProcess,
                generatedFlights.get(), failedRoutes.get(), elapsedMs);

        meterRegistry.counter("flight.coverage-fill.generated",
                "status", allFailed ? "failed" : "success").increment(generatedFlights.get());
    }

    /**
     * Load all airports into a code -> entity map. Missing airports are ignored
     * per route/date rather than failing the whole task.
     */
    private Map<String, Airport> loadAirportCache() {
        try {
            List<Airport> all = airportMapper.selectList(null);
            return all.stream().collect(
                    Collectors.toMap(a -> a.getCode().toUpperCase(Locale.ROOT),
                            a -> a, (a, b) -> a));
        } catch (Exception e) {
            log.warn("Failed to load airport cache: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    /**
     * Discover routes that already have at least one active (non-archived)
     * flight. Converts airport IDs to codes using the airport cache to avoid
     * JOINing the airports table.
     */
    private Set<String> loadCoveredRouteKeys(Map<Long, Airport> idToAirport) {
        Set<String> covered = new HashSet<>();
        try {
            List<Map<String, Object>> rows = flightMapper.selectDistinctActiveRouteAirportIds();
            for (Map<String, Object> row : rows) {
                Long depId = toLong(row.get("departure_airport_id"));
                Long arrId = toLong(row.get("arrival_airport_id"));
                Airport dep = depId != null ? idToAirport.get(depId) : null;
                Airport arr = arrId != null ? idToAirport.get(arrId) : null;
                if (dep != null && arr != null) {
                    covered.add(dep.getCode() + "-" + arr.getCode());
                }
            }
        } catch (Exception e) {
            log.warn("Failed to load covered routes: {}", e.getMessage());
        }
        return covered;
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

    private void addError(FlightCoverageFillTaskVO task, String message) {
        List<String> errors = task.getErrors();
        if (errors == null) {
            errors = new ArrayList<>();
            task.setErrors(errors);
        }
        if (errors.size() < MAX_ERROR_MESSAGES) {
            errors.add(message);
        }
    }

    private void updateTask(FlightCoverageFillTaskVO task, Consumer<FlightCoverageFillTaskVO> updater) {
        synchronized (task) {
            updater.accept(task);
        }
    }
}