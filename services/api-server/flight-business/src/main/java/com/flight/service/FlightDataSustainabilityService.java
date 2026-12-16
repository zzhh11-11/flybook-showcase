package com.flight.service;

import com.flight.entity.Airport;
import com.flight.entity.Route;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Keeps flight data sustainable over time:
 * <ul>
 *   <li>Preloads future flights for enabled routes (routes 表, the single
 *       authority on which routes should have flights) on a schedule so that
 *       users rarely hit the on-demand generation path.</li>
 *   <li>Soft-deletes (archives) flights that have already landed, preventing
 *       the active dataset from growing unbounded while keeping foreign keys
 *       from orders intact.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FlightDataSustainabilityService {

    private final FlightDataService flightDataService;
    private final FlightMapper flightMapper;
    private final AirportMapper airportMapper;
    private final RedissonClient redissonClient;
    private final MeterRegistry meterRegistry;
    private final InventoryService inventoryService;
    private final RouteService routeService;
    private final FlightSearchSyncService flightSearchSyncService;

    @Value("${flight.sustainability.enabled:true}")
    private boolean enabled;

    @Value("${flight.sustainability.days-ahead:7}")
    private int daysAhead;

    @Value("${flight.sustainability.min-flights-per-route-day:5}")
    private int minFlightsPerRouteDay;

    @Value("${flight.sustainability.retention-days:3}")
    private int retentionDays;

    @Value("${flight.sustainability.hard-delete-after-days:7}")
    private int hardDeleteAfterDays;

    @Value("${flight.sustainability.dynamic-routes-limit:20}")
    private int dynamicRoutesLimit;

    @Value("${flight.sustainability.preload-parallelism:1}")
    private int preloadParallelism;

    @Value("${flight.sustainability.auto-archive-dirty-flights:false}")
    private boolean autoArchiveDirtyFlights;

    private static final String FROM_CODE_KEY = "fromCode";
    private static final String TO_CODE_KEY = "toCode";
    private static final String PRELOAD_LOCK_KEY = "sustainability:lock:preload";
    private static final String CLEANUP_LOCK_KEY = "sustainability:lock:cleanup";
    private static final String SEAT_CHECK_LOCK_KEY = "sustainability:lock:seat-check";
    private static final long PRELOAD_LOCK_TTL_SECONDS = 600;
    private static final long SEAT_CHECK_LOCK_TTL_SECONDS = 300;

    /**
     * Daily preload of future flights. Runs at 02:00 to avoid peak traffic.
     * Covers enabled routes from the routes table (priority-descending order).
     *
     * <p>No outer transaction is declared so that the long-running loop does
     * not hold database locks across route/date combinations. Each individual
     * preload delegates to {@link FlightDataService#searchFlights}, which
     * manages its own transaction boundary.
     */
    @Scheduled(cron = "${flight.sustainability.preload-cron:0 0 2 * * ?}")
    public void scheduledPreload() {
        if (!enabled) {
            log.debug("Flight data sustainability preloader is disabled");
            return;
        }

        // Distributed lock ensures only one instance executes preload in a
        // multi-instance deployment.
        RLock lock = redissonClient.getLock(PRELOAD_LOCK_KEY);
        boolean acquired = false;
        try {
            acquired = lock.tryLock(0, PRELOAD_LOCK_TTL_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                log.info("Preload lock already held by another instance, skipping");
                return;
            }

            log.info("Scheduled flight sustainability preload started (daysAhead={})", daysAhead);
            long start = System.currentTimeMillis();

            List<Route> routes = collectRoutesToPreload();
            // Build airport cache once to avoid repeated DB lookups during preload.
            Map<String, Airport> airportCache = loadAirportCache();
            AtomicInteger generatedFlights = new AtomicInteger(0);
            AtomicInteger generatedRouteDays = new AtomicInteger(0);

            LocalDate today = LocalDate.now();
            // Parallelize across routes using a bounded thread pool. Each route
            // is independent, so concurrent execution is safe. The airport cache
            // is read-only after construction.
            int parallelism = Math.max(1, Math.min(preloadParallelism, routes.size()));
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(parallelism);
            try {
                List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>();
                for (Route route : routes) {
                    futures.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                        for (int i = 0; i < daysAhead; i++) {
                            LocalDate date = today.plusDays(i);
                            try {
                                int count = preloadForRouteAndDate(route.getFromCode(), route.getToCode(),
                                        date, airportCache,
                                        route.getDailyMinFlights() != null ? route.getDailyMinFlights() : 0);
                                if (count > 0) {
                                    generatedFlights.addAndGet(count);
                                    generatedRouteDays.incrementAndGet();
                                }
                            } catch (Exception e) {
                                log.warn("Failed to preload flights for {} -> {} on {}: {}",
                                        route.getFromCode(), route.getToCode(), date, e.getMessage());
                            }
                        }
                    }, pool));
                }
                java.util.concurrent.CompletableFuture.allOf(
                        futures.toArray(new java.util.concurrent.CompletableFuture[0])).join();
            } finally {
                pool.shutdown();
            }

            long elapsedMs = System.currentTimeMillis() - start;
            log.info("Scheduled flight sustainability preload completed: {} flights for {} route-days in {}ms",
                    generatedFlights.get(), generatedRouteDays.get(), elapsedMs);
            // Metrics
            meterRegistry.counter("flight.sustainability.preload.generated",
                    "status", "success").increment(generatedFlights.get());
            Timer.builder("flight.sustainability.preload.duration")
                    .description("Time taken by the sustainability preload task")
                    .register(meterRegistry)
                    .record(elapsedMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Preload lock acquisition interrupted");
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Daily cleanup of expired flights:
     * <ol>
     *   <li>Soft-delete (archive) flights that landed more than
     *       {@code retentionDays} ago — they disappear from search but
     *       foreign keys from orders remain valid.</li>
     *   <li>Hard-delete (purge) flights that were archived more than
     *       {@code hardDeleteAfterDays} ago, including their seats,
     *       cabin_classes, flight_inventory_segments and their Redis
     *       inventory keys. This prevents the seats table (208 rows/flight)
     *       from growing unbounded.</li>
     * </ol>
     *
     * <p>Both phases run in batches to avoid long-running locks.
     */
    @Scheduled(cron = "${flight.sustainability.cleanup-cron:0 30 2 * * ?}")
    public void scheduledCleanup() {
        if (!enabled) {
            log.debug("Flight data sustainability cleanup is disabled");
            return;
        }

        // Distributed lock ensures only one instance executes cleanup in a
        // multi-instance deployment.
        RLock lock = redissonClient.getLock(CLEANUP_LOCK_KEY);
        boolean acquired = false;
        try {
            // No explicit lease time -> Redisson watchdog keeps renewing the
            // lock (every lockWatchdogTimeout/3, i.e. 10s by default) for as
            // long as this thread is alive. A fixed lease is unsafe here: one
            // purge pass can run for far longer than any constant (measured
            // 497s for 4,184 flights; a cold backlog of ~770k archived flights
            // needs 26h+), and a lease that expires mid-pass lets a second
            // instance start a concurrent cleanup on the same rows. If the JVM
            // dies the watchdog stops renewing and the lock self-expires after
            // the 30s watchdog timeout, so crash safety is preserved.
            acquired = lock.tryLock(0, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                log.info("Cleanup lock already held by another instance, skipping");
                return;
            }

            // ---- Phase 1: Archive (soft-delete) recently expired flights ----
            LocalDateTime archiveCutoff = LocalDateTime.now().minusDays(retentionDays);
            log.info("Archiving flights landed before {}", archiveCutoff);
            int batchSize = 1000;
            int totalArchived = 0;
            int batchCount = 0;
            int archived;
            do {
                archived = flightMapper.archiveFlightsBeforeBatch(archiveCutoff, batchSize);
                totalArchived += archived;
                batchCount++;
            } while (archived == batchSize);
            log.info("Archived {} expired flight(s) in {} batch(es)", totalArchived, batchCount);
            meterRegistry.counter("flight.sustainability.archived.count",
                    "status", "success").increment(totalArchived);

            // ---- Phase 2: Hard-delete (purge) old archived flights ----
            // Cascade: seats → inventory_segments → cabin_classes → flights
            LocalDateTime purgeCutoff = LocalDateTime.now().minusDays(hardDeleteAfterDays);
            log.info("Purging flights archived before {}", purgeCutoff);
            int totalPurged = purgeArchivedFlights(purgeCutoff, batchSize);
            log.info("Purged {} old archived flight(s)", totalPurged);
            meterRegistry.counter("flight.sustainability.purged.count",
                    "status", "success").increment(totalPurged);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Cleanup lock acquisition interrupted");
        } catch (RuntimeException e) {
            // Never let a single failing phase kill the scheduled task: the next
            // run retries the remaining work, and an uncaught exception here
            // would surface only as a Spring scheduler error log.
            log.error("Scheduled flight data cleanup failed, next run will retry: {}", e.getMessage(), e);
            meterRegistry.counter("flight.sustainability.cleanup",
                    "status", "error").increment();
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Daily seat consistency check. Runs at 03:00 to detect non-archived
     * flights that have no rows in the seats table (dirty data). When
     * {@code flight.sustainability.auto-archive-dirty-flights} is enabled,
     * such flights are automatically archived so they disappear from search
     * results until they are regenerated.
     *
     * <p>A distributed lock ensures only one instance performs the check in
     * a multi-instance deployment.
     */
    @Scheduled(cron = "0 0 3 * * ?")
    public void seatConsistencyCheck() {
        if (!enabled) {
            log.debug("Flight data sustainability seat consistency check is disabled");
            return;
        }

        // Distributed lock ensures only one instance executes the seat
        // consistency check in a multi-instance deployment.
        RLock lock = redissonClient.getLock(SEAT_CHECK_LOCK_KEY);
        boolean acquired = false;
        try {
            acquired = lock.tryLock(0, SEAT_CHECK_LOCK_TTL_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            if (!acquired) {
                log.info("Seat consistency check lock already held by another instance, skipping");
                return;
            }

            log.info("Seat consistency check started");
            long start = System.currentTimeMillis();

            List<Map<String, Object>> dirtyFlights = flightMapper.selectFlightsWithoutSeats();
            if (dirtyFlights.isEmpty()) {
                log.info("Seat consistency check completed: no dirty flights found in {}ms",
                        System.currentTimeMillis() - start);
                return;
            }

            log.warn("Seat consistency check found {} flight(s) without seats", dirtyFlights.size());
            int archivedCount = 0;
            for (Map<String, Object> row : dirtyFlights) {
                Object idObj = row.get("id");
                Object flightNoObj = row.get("flightNo");
                Object fromCodeObj = row.get(FROM_CODE_KEY);
                Object toCodeObj = row.get(TO_CODE_KEY);
                Object departureTimeObj = row.get("departureTime");
                log.warn("Flight without seats detected: id={}, flightNo={}, route={} -> {}, departureTime={}",
                        idObj, flightNoObj, fromCodeObj, toCodeObj, departureTimeObj);

                if (autoArchiveDirtyFlights && idObj instanceof Number) {
                    Long flightId = ((Number) idObj).longValue();
                    try {
                        int updated = flightMapper.archiveFlight(flightId);
                        if (updated > 0) {
                            archivedCount++;
                            log.info("Auto-archived dirty flight id={}", flightId);
                        }
                    } catch (Exception e) {
                        log.warn("Failed to auto-archive dirty flight id={}: {}", flightId, e.getMessage());
                    }
                }
            }

            long elapsedMs = System.currentTimeMillis() - start;
            log.info("Seat consistency check completed: found {} dirty flight(s), archived {} in {}ms",
                    dirtyFlights.size(), archivedCount, elapsedMs);
            meterRegistry.counter("flight.sustainability.seat-check.dirty",
                    "status", "found").increment(dirtyFlights.size());
            if (archivedCount > 0) {
                meterRegistry.counter("flight.sustainability.seat-check.archived",
                        "status", "success").increment(archivedCount);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Seat consistency check lock acquisition interrupted");
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Permanently delete flights archived before {@code cutoff}, including
     * all dependent rows (seats, cabin_classes, flight_inventory_segments),
     * their Redis inventory keys, and their Elasticsearch documents. Processes
     * in batches: each round first selects a deterministic batch of flight IDs
     * ({@code ORDER BY id LIMIT}), cleans the corresponding Redis
     * {@code inv:seg:*} keys, deletes the MySQL rows scoped to exactly that
     * batch, then removes the batch's ES documents.
     *
     * <p>ES cleanup is a lifecycle companion of the MySQL purge: without it the
     * incremental sync (insert-only) leaves orphan documents behind forever —
     * the same asymmetry previously fixed for Redis inventory keys. ES
     * failures must not block the MySQL purge: {@code deleteFromEs} swallows
     * them internally (warn log only), and ES-disabled deployments are covered
     * by its null-safe repository guard.</p>
     *
     * @return total number of flights hard-deleted
     */
    private int purgeArchivedFlights(LocalDateTime cutoff, int batchSize) {
        int totalPurged = 0;
        long afterId = 0L;
        while (true) {
            List<Long> batch = flightMapper.selectArchivedFlightIdsBeforeBatch(cutoff, afterId, batchSize);
            if (batch == null || batch.isEmpty()) {
                break;
            }
            // Keyset cursor: advance past this batch no matter what happens
            // below, so a permanently failing batch can never make the loop
            // re-select the same ids forever.
            afterId = batch.get(batch.size() - 1);

            // Clean Redis inventory keys BEFORE deleting MySQL rows: the key list
            // is derived from flight_inventory_segments, which the purge below
            // removes. A Redis failure must not block the MySQL purge — the TTL
            // on inv:seg keys reclaims any keys this cleanup misses.
            try {
                inventoryService.cleanupInventoryKeys(batch);
            } catch (RuntimeException e) {
                log.warn("Redis inventory key cleanup failed for {} flight(s), TTL will reclaim the keys: {}",
                        batch.size(), e.getMessage());
            }

            // A foreign-key violation (e.g. an order referencing a seat of this
            // flight) used to abort the whole cleanup run at the first batch and
            // left every archived flight in place. Skip the batch, keep the
            // cursor moving and let the next run retry it: the rows that blocked
            // it are business history, not data we may delete.
            try {
                flightMapper.purgeSeatsByFlightIds(batch);
                flightMapper.purgeSeatSummaryByFlightIds(batch);
                flightMapper.purgeInventorySegmentsByFlightIds(batch);
                flightMapper.purgeCabinClassesByFlightIds(batch);
                flightMapper.purgeFlightsByFlightIds(batch);
            } catch (RuntimeException e) {
                log.error("MySQL purge failed for a batch of {} archived flight(s) starting at id {} "
                                + "(left in place, will be retried by the next run): {}",
                        batch.size(), batch.get(0), e.getMessage(), e);
                meterRegistry.counter("flight.sustainability.purged.count",
                        "status", "error").increment(batch.size());
                // Keep going: the keyset cursor already advanced past this batch,
                // so the next select returns the following batch (or nothing).
                continue;
            }

            // Remove the batch's ES documents AFTER the MySQL purge. Purged
            // flights are long-landed history (outside the 7-day search
            // window), so this is disk/memory hygiene, not correctness.
            // deleteFromEs swallows failures internally (warn log only); the
            // try/catch here is defense-in-depth so a future implementation
            // change can never block the purge loop (same pattern as the
            // Redis cleanup above).
            for (Long flightId : batch) {
                try {
                    flightSearchSyncService.deleteFromEs(flightId);
                } catch (RuntimeException e) {
                    log.warn("ES document cleanup failed for flight {}, purge continues: {}",
                            flightId, e.getMessage());
                }
            }
            totalPurged += batch.size();
            if (batch.size() < batchSize) {
                break;
            }
        }
        return totalPurged;
    }

    /**
     * Collect routes to preload from the routes table, the single authority
     * on which routes should have flights. Enabled routes are returned by
     * {@link RouteService#listEnabledRoutes()} in priority-descending order
     * (cached), so repeated scheduled runs add no DB overhead.
     */
    private List<Route> collectRoutesToPreload() {
        return routeService.listEnabledRoutes();
    }

    /**
     * Load all airports into a code -> entity map so that the preload loop
     * does not hit the database once per route/date combination.
     */
    private Map<String, Airport> loadAirportCache() {
        try {
            List<Airport> all = airportMapper.selectList(null);
            return all.stream().collect(
                    Collectors.toMap(a -> a.getCode().toUpperCase(Locale.ROOT),
                            a -> a, (a, b) -> a));
        } catch (Exception e) {
            log.warn("Failed to load airport cache, will fall back to per-query lookup: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    /**
     * Preload a single route/date combination, but only if the database does
     * not already contain enough active flights. This makes the preloader
     * idempotent and safe to run on a schedule.
     */
    private int preloadForRouteAndDate(String from, String to, LocalDate date,
                                       Map<String, Airport> airportCache, int rowMinFlights) {
        Airport depAirport = airportCache.get(from);
        Airport arrAirport = airportCache.get(to);
        // Fallback to DB lookup if cache miss (e.g. cache load failed)
        if (depAirport == null) {
            depAirport = airportMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Airport>()
                            .eq(Airport::getCode, from));
        }
        if (arrAirport == null) {
            arrAirport = airportMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Airport>()
                            .eq(Airport::getCode, to));
        }

        if (depAirport == null || arrAirport == null) {
            log.debug("Unknown airport(s) for route {} -> {}, skipping preload", from, to);
            return 0;
        }

        LocalDateTime dayStart = LocalDateTime.of(date, LocalTime.MIN);
        LocalDateTime dayEnd = LocalDateTime.of(date, LocalTime.MAX);
        long existing = flightMapper.countActiveFlightsByRouteAndDate(
                depAirport.getId(), arrAirport.getId(), dayStart, dayEnd);

        // Row-level threshold: dailyMinFlights from the routes table takes
        // precedence; fall back to the global default when unset (0 or null).
        int threshold = rowMinFlights > 0 ? rowMinFlights : minFlightsPerRouteDay;
        if (existing >= threshold) {
            log.debug("Route {} -> {} on {} already has {} active flight(s) (threshold={}), skipping preload",
                    from, to, date, existing, threshold);
            return 0;
        }

        List<?> flights = flightDataService.searchFlights(date.toString(), from, to);
        if (flights != null && !flights.isEmpty()) {
            log.debug("Preloaded {} flights for {} -> {} on {}", flights.size(), from, to, date);
            return flights.size();
        }
        return 0;
    }

    /**
     * On-demand entry point used by the startup preloader. Ensures the most
     * popular routes have data immediately after application startup.
     */
    public void preloadPopularRoutes(int days) {
        if (!enabled) {
            return;
        }
        int previousDaysAhead = this.daysAhead;
        this.daysAhead = days;
        try {
            scheduledPreload();
        } finally {
            this.daysAhead = previousDaysAhead;
        }
    }

}