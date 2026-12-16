package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.Flight;
import com.flight.es.FlightDocument;
import com.flight.es.FlightSearchRepository;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.FlightMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FlightSearchSyncService {

    /**
     * Max documents per ES bulk request. Exceeding ~5-10MB per batch risks
     * ES rejecting with "es_rejected_execution_exception" (429) when
     * coordinating_bytes exceeds max_coordinating_and_primary_bytes (default 512MB / 10).
     */
    private static final int BULK_BATCH_SIZE = 500;
    /** Max IDs per SELECT ... WHERE id IN (...) to avoid oversized IN clauses. */
    private static final int DB_BATCH_SIZE = 500;
    /** Max flights per incremental sync cycle (id-based cursor paging). */
    private static final int INCREMENTAL_BATCH_SIZE = 1000;

    private final FlightMapper flightMapper;
    private final AirlineMapper airlineMapper;
    private final AirportMapper airportMapper;
    private final RedissonClient redissonClient;
    @Autowired(required = false)
    private FlightSearchRepository searchRepository;

    private final MeterRegistry meterRegistry;
    private Counter esSyncFailures;

    /**
     * Incremental sync cursor: last processed flight id. Initialized to MAX(id)
     * on startup to avoid rescanning historical data, then advanced after each
     * sync cycle. Volatile because init runs on the main thread while scheduled
     * sync runs on the scheduler thread.
     */
    private volatile long lastProcessedFlightId;

    /**
     * 启动时校验 ES 可用性并注册 metrics。全量初始同步由 ElasticsearchIndexInitializer 负责。
     */
    @PostConstruct
    public void initSync() {
        this.esSyncFailures = Counter.builder("flight.es.sync.failures")
                .description("ES sync failure count")
                .register(meterRegistry);
        // Initialize incremental cursor to current MAX(id) so the first sync
        // cycle only picks up flights created AFTER startup (avoids rescanning
        // historical data that ElasticsearchIndexInitializer already indexed).
        this.lastProcessedFlightId = flightMapper.selectMaxId();
        if (searchRepository == null) {
            log.warn("Elasticsearch not available, skipping ES sync");
            return;
        }
        log.info("FlightSearchSyncService initialized, ES repository available, incremental cursor at flight id={}",
                this.lastProcessedFlightId);
    }

    /**
     * 定时增量同步（每 60 秒）
     */
    @Scheduled(fixedDelay = 60000)
    public void incrementalSync() {
        if (searchRepository == null) {
            return;
        }
        RLock lock = redissonClient.getLock("lock:flight:search-sync");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running incrementalSync, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("incrementalSync lock acquisition interrupted, skipping");
            return;
        }
        try {
            // Id-based incremental cursor: avoids created_at index scan and
            // timestamp precision issues. Uses primary key (clustered) for
            // efficient range access. LIMIT caps per-cycle work; if more than
            // INCREMENTAL_BATCH_SIZE rows arrive between cycles, the next
            // cycle picks up where this one left off.
            List<Flight> recentFlights = flightMapper.selectList(
                    new LambdaQueryWrapper<Flight>()
                            .gt(Flight::getId, lastProcessedFlightId)
                            .orderByAsc(Flight::getId)
                            .last("LIMIT " + INCREMENTAL_BATCH_SIZE));

            if (!recentFlights.isEmpty()) {
                List<FlightDocument> docs = toDocuments(recentFlights);
                searchRepository.saveAll(docs);
                // Advance cursor to the max id of this batch (ordered ASC).
                lastProcessedFlightId = recentFlights.get(recentFlights.size() - 1).getId();
                log.info("ES incremental sync: {} flights synced, cursor advanced to id={}",
                        docs.size(), lastProcessedFlightId);
            }
        } catch (Exception e) {
            esSyncFailures.increment();
            log.warn("ES incremental sync failed", e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 全量同步 — 按主键游标分批读库、分批写 ES。
     *
     * <p>原实现 {@code flightMapper.selectList(null)} 会把整张 flights 表读进堆，
     * 再 {@code toDocuments()} 生成同样大小的第二份对象列表，两份常驻内存。
     * 生产库实测有 63 万行（注释里的「94k」早已过时），768MB 堆必然
     * {@code java.lang.OutOfMemoryError: Java heap space}——表现为后端启动约 40 秒后
     * 反复 OOM 重启（实测 RestartCount=20+）。
     *
     * <p>改为 keyset 分页（{@code WHERE id > cursor ORDER BY id ASC LIMIT n}）：
     * 每轮只持有 {@link #DB_BATCH_SIZE} 行实体 + 同等数量的文档，峰值内存与表规模无关。
     * 用主键游标而不是 OFFSET，避免深分页扫描。
     *
     * <p>失败时只记录并抛出，不吞异常：调用方（{@code ElasticsearchIndexInitializer}）
     * 会记 warn，且下一轮增量同步仍能补齐新数据。
     */
    public void fullSync() {
        if (searchRepository == null) {
            log.warn("Elasticsearch not available, skipping full sync");
            return;
        }
        long cursor = 0L;
        long indexed = 0L;
        int batches = 0;
        while (true) {
            List<Flight> batch = flightMapper.selectList(
                    new LambdaQueryWrapper<Flight>()
                            .gt(Flight::getId, cursor)
                            .orderByAsc(Flight::getId)
                            .last("LIMIT " + DB_BATCH_SIZE));
            if (batch.isEmpty()) {
                break;
            }
            searchRepository.saveAll(toDocuments(batch));
            cursor = batch.get(batch.size() - 1).getId();
            indexed += batch.size();
            batches++;
            log.debug("ES full sync: {} flights indexed, cursor at id={}", indexed, cursor);
        }
        if (indexed == 0) {
            log.info("Full ES sync: no flights to index");
            return;
        }
        log.info("Full ES sync: {} flights indexed in {} batches", indexed, batches);
    }

    /**
     * 单个同步 — uses single-flight query (acceptable for one-off updates)
     */
    public void syncFlight(Flight flight) {
        try {
            searchRepository.save(toDocument(flight));
        } catch (Exception e) {
            esSyncFailures.increment();
            log.warn("Failed to sync flight {}", flight.getId(), e);
        }
    }

    /**
     * 批量同步指定航班列表到 ES。
     * 用于航班生成后立即建立索引，避免增量同步窗口丢失数据。
     */
    public void syncFlights(List<Flight> flights) {
        if (flights == null || flights.isEmpty()) {
            return;
        }
        if (searchRepository == null) {
            log.warn("Elasticsearch not available, skipping sync of {} flights", flights.size());
            return;
        }
        try {
            List<FlightDocument> docs = toDocuments(flights);
            int total = docs.size();
            int indexed = 0;
            for (int i = 0; i < total; i += BULK_BATCH_SIZE) {
                int end = Math.min(i + BULK_BATCH_SIZE, total);
                searchRepository.saveAll(docs.subList(i, end));
                indexed += (end - i);
            }
            log.info("ES sync: {} flights indexed in {} batches", total,
                    (int) Math.ceil((double) total / BULK_BATCH_SIZE));
        } catch (Exception e) {
            esSyncFailures.increment();
            log.warn("ES sync failed for {} flights", flights.size(), e);
        }
    }

    /**
     * Batch-convert flights to ES documents with preloaded airline/airport maps.
     * Eliminates N+1: 3 individual selectById per flight → chunked batch queries.
     */
    private List<FlightDocument> toDocuments(List<Flight> flights) {
        Set<Long> airlineIds = new HashSet<>();
        Set<Long> airportIds = new HashSet<>();
        for (Flight f : flights) {
            if (f.getAirlineId() != null) {
                airlineIds.add(f.getAirlineId());
            }
            if (f.getDepartureAirportId() != null) {
                airportIds.add(f.getDepartureAirportId());
            }
            if (f.getArrivalAirportId() != null) {
                airportIds.add(f.getArrivalAirportId());
            }
        }
        Map<Long, Airline> airlineMap = chunkedSelectBatch(airlineIds,
                batch -> airlineMapper.selectBatchIds(batch));
        Map<Long, Airport> airportMap = chunkedSelectBatch(airportIds,
                batch -> airportMapper.selectBatchIds(batch));
        return flights.stream().map(f -> toDocument(f, airlineMap, airportMap)).collect(Collectors.toList());
    }

    /**
     * Split a potentially large ID set into chunks to avoid
     * {@code SELECT ... WHERE id IN (?, ?, ... 140 params)} anti-pattern.
     */
    private <T> Map<Long, T> chunkedSelectBatch(Set<Long> allIds,
                                                 java.util.function.Function<List<Long>, List<T>> fetcher) {
        if (allIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> idList = new ArrayList<>(allIds);
        Map<Long, T> result = new HashMap<>();
        for (int i = 0; i < idList.size(); i += DB_BATCH_SIZE) {
            int end = Math.min(i + DB_BATCH_SIZE, idList.size());
            List<T> batch = fetcher.apply(idList.subList(i, end));
            for (T entity : batch) {
                // Both Airline and Airport have getId() — use reflection-friendly approach
                // or rely on the fact that Airline/Airport extend BaseEntity with Long id
                result.put(getEntityId(entity), entity);
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private <T> Long getEntityId(T entity) {
        if (entity instanceof Airline) {
            return ((Airline) entity).getId();
        }
        if (entity instanceof Airport) {
            return ((Airport) entity).getId();
        }
        throw new IllegalArgumentException("Unsupported entity type: " + entity.getClass());
    }

    private FlightDocument toDocument(Flight flight, Map<Long, Airline> airlineMap,
                                       Map<Long, Airport> airportMap) {
        FlightDocument doc = new FlightDocument();
        doc.setId(flight.getId());
        doc.setFlightNo(flight.getFlightNo());
        doc.setAirlineId(flight.getAirlineId());
        doc.setDepartureTime(toEpochMillis(flight.getDepartureTime()));
        doc.setArrivalTime(toEpochMillis(flight.getArrivalTime()));
        doc.setDurationMinutes(flight.getDurationMinutes());
        doc.setStatus(flight.getStatus());
        doc.setAircraftType(flight.getAircraftType());
        doc.setIsDirect(flight.getIsDirect());
        doc.setLuggageAllowance(flight.getLuggageAllowance());

        Airline airline = airlineMap.get(flight.getAirlineId());
        if (airline != null) {
            doc.setAirlineCode(airline.getCode());
            doc.setAirlineName(airline.getName());
        }
        Airport dep = airportMap.get(flight.getDepartureAirportId());
        if (dep != null) {
            doc.setDepartureAirportCode(dep.getCode());
            doc.setDepartureAirportName(dep.getName());
            doc.setDepartureCity(dep.getCity());
        }
        Airport arr = airportMap.get(flight.getArrivalAirportId());
        if (arr != null) {
            doc.setArrivalAirportCode(arr.getCode());
            doc.setArrivalAirportName(arr.getName());
            doc.setArrivalCity(arr.getCity());
        }
        if (dep != null && arr != null) {
            doc.setRoute(dep.getCity() + "→" + arr.getCity());
        }
        return doc;
    }

    private FlightDocument toDocument(Flight flight) {
        FlightDocument doc = new FlightDocument();
        doc.setId(flight.getId());
        doc.setFlightNo(flight.getFlightNo());
        doc.setAirlineId(flight.getAirlineId());
        doc.setDepartureTime(toEpochMillis(flight.getDepartureTime()));
        doc.setArrivalTime(toEpochMillis(flight.getArrivalTime()));
        doc.setDurationMinutes(flight.getDurationMinutes());
        doc.setStatus(flight.getStatus());
        doc.setAircraftType(flight.getAircraftType());
        doc.setIsDirect(flight.getIsDirect());
        doc.setLuggageAllowance(flight.getLuggageAllowance());

        // 关联查询
        Airline airline = airlineMapper.selectById(flight.getAirlineId());
        if (airline != null) {
            doc.setAirlineCode(airline.getCode());
            doc.setAirlineName(airline.getName());
        }
        Airport dep = airportMapper.selectById(flight.getDepartureAirportId());
        if (dep != null) {
            doc.setDepartureAirportCode(dep.getCode());
            doc.setDepartureAirportName(dep.getName());
            doc.setDepartureCity(dep.getCity());
        }
        Airport arr = airportMapper.selectById(flight.getArrivalAirportId());
        if (arr != null) {
            doc.setArrivalAirportCode(arr.getCode());
            doc.setArrivalAirportName(arr.getName());
            doc.setArrivalCity(arr.getCity());
        }
        if (dep != null && arr != null) {
            doc.setRoute(dep.getCity() + "→" + arr.getCity());
        }

        return doc;
    }

    /**
     * 从 ES 删除航班
     */
    public void deleteFromEs(Long flightId) {
        if (searchRepository == null) {
            return;
        }
        try {
            searchRepository.deleteById(flightId);
            log.debug("Deleted flight {} from ES", flightId);
        } catch (Exception e) {
            log.warn("Failed to delete flight {} from ES", flightId, e);
        }
    }

    /** 将 LocalDateTime 按系统默认时区转换为 epoch 毫秒，与 ES 索引中的 long 存储保持一致。 */
    private static Long toEpochMillis(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}