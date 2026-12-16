package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flight.dto.request.FilterRequest;
import com.flight.dto.request.SearchRequest;
import com.flight.dto.response.FlightVO;
import com.flight.dto.response.ItineraryVO;
import com.flight.dto.response.PageResult;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.CabinClass;
import com.flight.entity.Flight;
import com.flight.entity.FlightSeatSummary;
import com.flight.entity.Seat;
import com.flight.es.FlightDocument;
import com.flight.es.FlightSearchRepository;
import com.flight.exception.FlightDeletionConflictException;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.SeatMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FlightService {

    private static final int DEFAULT_DATE_RANGE_DAYS = 3;
    private static final int MAX_FLEXIBLE_DATE_RANGE_DAYS = 7;
    private static final int GENERATED_FLIGHT_TIMEOUT_SECONDS = 8;
    private static final int MIN_CONNECTION_MINUTES = 60;
    private static final int MAX_CONNECTION_MINUTES = 480;
    private static final int MAX_ITINERARY_RESULTS = 20;
    /** 热门目的地最少返回条数，低于该值回退到按航班数排序。 */
    private static final int MIN_POPULAR_DESTINATIONS = 3;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_SEARCH_RESULTS = 300;
    private static final int BULK_QUERY_BATCH_SIZE = 300;
    private static final int DEFAULT_ES_LOOKAHEAD_DAYS = 7;
    private static final int NOON_HOUR = 12;
    private static final int FALLBACK_ECONOMY_SEATS = 0;
    private static final int FALLBACK_BUSINESS_SEATS = 0;
    private static final int FALLBACK_FIRST_SEATS = 0;

    /** Redisson RLock key prefix for search cache stampede protection (SubTask 5.3) */
    private static final String SEARCH_LOCK_PREFIX = "lock:flight:search:";
    /** Max wait time (seconds) to acquire the route-level search lock */
    private static final long SEARCH_LOCK_WAIT_SECONDS = 2L;
    /** Lock lease time (seconds) — auto-released if holder crashes */
    private static final long SEARCH_LOCK_LEASE_SECONDS = 10L;

    private static final int DEAL_ROUTE_LIMIT = 4;
    private final FlightMapper flightMapper;
    private final AirlineMapper airlineMapper;
    private final AirportMapper airportMapper;
    private final CabinClassMapper cabinClassMapper;
    private final SeatMapper seatMapper;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final LocalFlightService localFlightService;
    private final FlightDataService flightDataService;
    private final FlightFilterService flightFilterService;
    private final CacheService cacheService;
    private final PricingService pricingService;
    private final AirportCacheService airportCacheService;
    private final FlightRouteCacheService flightRouteCacheService;
    private final OrderMapper orderMapper;
    private final RedissonClient redissonClient;
    @Autowired(required = false)
    private FlightSearchRepository searchRepository;
    @Autowired(required = false)
    private FlightSearchSyncService flightSearchSyncService;
    @Value("${flight.search.es-enabled:true}")
    private boolean esEnabled;

    /**
     * Search flights: L1 (Caffeine) -> L2 (航线维度 Redis) -> DB,
     * then filter and sort.
     *
     * <p>三级缓存策略：</p>
     * <ul>
     *   <li>L1 Caffeine：细粒度缓存（含 filter+sort），TTL 5min，单实例命中</li>
     *   <li>L2 Redis 航线维度：缓存「出发-到达-日期」的原始航班列表（未过滤未排序），
     *       TTL 24h，跨实例共享。命中后在内存完成 filter+sort，避免重复查库</li>
     *   <li>DB：利用 idx_flights_search 覆盖索引 + flight_seat_summary 预聚合表</li>
     * </ul>
     *
     * <p>缓存击穿保护（SubTask 5.3）：当 L1+L2 均未命中时，使用 Redisson RLock
     * 在航线维度互斥构建缓存。锁键 {@code lock:flight:search:{from}:{to}:{date}}，
     * waitTime=2s、leaseTime=10s。获取锁后 double-check L2，仍未命中才查 ES/DB。
     * 未获取锁的请求会直接回源（降级，保证可用性）。</p>
     */
    @SuppressWarnings("unchecked")
    public List<FlightVO> searchFlights(SearchRequest searchReq, FilterRequest filterReq, String sortBy) {
        // ---- L1 cache lookup (含 filter+sort 的细粒度缓存) ----
        String cacheKey = buildSearchCacheKey(searchReq, filterReq, sortBy);
        List<FlightVO> cached = cacheService.get("flightSearch", cacheKey, List.class);
        if (cached != null && !cached.isEmpty()) {
            log.debug("L1 cache hit for search: {}", cacheKey);
            return cached;
        }

        // ---- L2 航线维度 Redis 缓存 ----
        // 仅单日、非flexible、非flightNo查询走航线缓存
        // 缓存的是未过滤未排序的原始航班列表，命中后在内存完成 filter+sort
        boolean routeCacheable = isRouteCacheable(searchReq);
        if (routeCacheable) {
            LocalDate routeDate = LocalDate.parse(searchReq.getDate());
            List<FlightVO> routeCached = flightRouteCacheService.get(
                    searchReq.getFrom(), searchReq.getTo(), routeDate);
            if (routeCached != null && !routeCached.isEmpty()) {
                List<FlightVO> vos = new ArrayList<>(routeCached);
                // 过滤掉已起飞的航班（缓存可能包含 24h 内已过期的航班）
                LocalDateTime now = LocalDateTime.now();
                vos.removeIf(v -> v.getDepartureTime() == null || !v.getDepartureTime().isAfter(now));
                if (filterReq != null) {
                    vos = flightFilterService.filter(vos, filterReq);
                }
                vos = flightFilterService.sort(vos, sortBy,
                        filterReq != null ? filterReq.getCabinClass() : null);
                cacheService.put("flightSearch", cacheKey, vos);
                log.debug("L2 route cache hit: {}-{}-{} -> {} results",
                        searchReq.getFrom(), searchReq.getTo(), routeDate, vos.size());
                return vos;
            }
        }

        // ---- Cache stampede protection: route-level RLock (SubTask 5.3) ----
        // 当 L1+L2 均未命中时，使用 Redisson RLock 互斥构建缓存，避免大量并发请求
        // 同时回源 ES/DB 造成 CPU 雪崩。锁粒度为「出发-到达-日期」航线维度。
        RLock lock = null;
        boolean lockAcquired = false;
        // Stampede protection is an optimisation, never a correctness requirement:
        // search must keep working when Redis is absent or unreachable. `redissonClient`
        // is null when the bean is not wired (unit tests, Redis-less deployments), and
        // getLock()/tryLock() throw at runtime when Redis is down.
        if (routeCacheable && redissonClient != null) {
            LocalDate routeDate = LocalDate.parse(searchReq.getDate());
            String lockKey = SEARCH_LOCK_PREFIX
                    + searchReq.getFrom().toUpperCase(Locale.ROOT)
                    + ":" + searchReq.getTo().toUpperCase(Locale.ROOT)
                    + ":" + routeDate;
            try {
                lock = redissonClient.getLock(lockKey);
                lockAcquired = lock.tryLock(
                        SEARCH_LOCK_WAIT_SECONDS, SEARCH_LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Search lock interrupted for {}: {}", lockKey, e.getMessage());
            } catch (RuntimeException e) {
                // Redis unreachable or Redisson misconfigured. Fall through and serve the
                // request straight from ES/DB instead of failing the entire search.
                lock = null;
                lockAcquired = false;
                log.warn("Search lock unavailable for {}, degrading to direct query: {}",
                        lockKey, e.getMessage());
            }
            if (lockAcquired) {
                // Double-check L2 after acquiring lock — another thread may have populated it
                try {
                    List<FlightVO> routeCached = flightRouteCacheService.get(
                            searchReq.getFrom(), searchReq.getTo(), routeDate);
                    if (routeCached != null && !routeCached.isEmpty()) {
                        List<FlightVO> doubleChecked = new ArrayList<>(routeCached);
                        LocalDateTime now = LocalDateTime.now();
                        doubleChecked.removeIf(v -> v.getDepartureTime() == null
                                || !v.getDepartureTime().isAfter(now));
                        if (filterReq != null) {
                            doubleChecked = flightFilterService.filter(doubleChecked, filterReq);
                        }
                        doubleChecked = flightFilterService.sort(doubleChecked, sortBy,
                                filterReq != null ? filterReq.getCabinClass() : null);
                        cacheService.put("flightSearch", cacheKey, doubleChecked);
                        log.debug("L2 route cache hit after lock: {}-{}-{} -> {} results",
                                searchReq.getFrom(), searchReq.getTo(), routeDate,
                                doubleChecked.size());
                        return doubleChecked;
                    }
                } catch (Exception e) {
                    log.warn("Double-check L2 cache failed for {}: {}", lockKey, e.getMessage());
                }
            }
        }

        try {
            // ---- ES search (graceful degradation — failure falls back to DB) ----
            if (esEnabled) {
                try {
                    List<FlightVO> esResults = searchViaElasticsearch(searchReq);
                    if (esResults != null && !esResults.isEmpty()) {
                        // 写入航线维度 L2 缓存（原始未过滤列表）
                        if (routeCacheable) {
                            flightRouteCacheService.put(searchReq.getFrom(), searchReq.getTo(),
                                    LocalDate.parse(searchReq.getDate()), esResults);
                        }
                        List<FlightVO> filtered = new ArrayList<>(esResults);
                        if (filterReq != null) {
                            filtered = flightFilterService.filter(filtered, filterReq);
                        }
                        filtered = flightFilterService.sort(filtered, sortBy,
                                filterReq != null ? filterReq.getCabinClass() : null);
                        cacheService.put("flightSearch", cacheKey, filtered);
                        return filtered;
                    }
                } catch (Exception e) {
                    log.warn("ES search unavailable, falling back to DB", e);
                }
            }

            // ---- DB search ----
            List<Flight> flights = searchViaDatabase(searchReq);

            // Convert to FlightVO (batch-optimized to avoid N+1 airline/airport lookups)
            List<FlightVO> vos = toFlightVOList(flights);
            // A cold search can race the asynchronous flight preloader.
            // Leave both cache levels cold until the route has actual flights.
            if (vos.isEmpty()) {
                return Collections.emptyList();
            }


            // 写入航线维度 L2 缓存（原始未过滤列表，仅单日非flexible查询）
            if (routeCacheable) {
                flightRouteCacheService.put(searchReq.getFrom(), searchReq.getTo(),
                        LocalDate.parse(searchReq.getDate()), vos);
            }

            // Apply filters
            if (filterReq != null) {
                vos = flightFilterService.filter(vos, filterReq);
            }

            // Apply sorting
            vos = flightFilterService.sort(vos, sortBy,
                    filterReq != null ? filterReq.getCabinClass() : null);

            // Cache the result in L1
            cacheService.put("flightSearch", cacheKey, vos);
            log.debug("L1 cache miss for search: {} -> {} results", cacheKey, vos.size());

            return vos;
        } finally {
            if (lockAcquired && lock != null) {
                try {
                    lock.unlock();
                } catch (RuntimeException e) {
                    if (e instanceof IllegalMonitorStateException) {
                        // Lock lease expired before unlock — safe to ignore
                        log.debug("Search lock already released: {}", e.getMessage());
                    } else {
                        // Redis disappeared between acquire and release. This must not mask
                        // the result the caller has already computed, so swallow and log.
                        log.warn("Search lock release failed: {}", e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * 分页搜索航班：在 {@link #searchFlights} 基础上做服务端分页。
     *
     * <p>L1/L2 缓存的是 filter+sort 后的全量列表（复用 searchFlights 逻辑），
     * 命中后仅在内存做 subList 分页，不同页码共享同一份缓存，避免重复查库。</p>
     *
     * @param page 0-based 页码
     * @param size 每页条数（调用方应做上限校验）
     * @return 分页结果（content 为当前页，total 为 filter 后总数）
     */
    public PageResult<FlightVO> searchFlightsPaged(SearchRequest searchReq, FilterRequest filterReq,
                                                   String sortBy, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = size <= 0 ? DEFAULT_PAGE_SIZE : size;
        // 复用三级缓存逻辑获取全量 filter+sort 后列表
        List<FlightVO> all = searchFlights(searchReq, filterReq, sortBy);
        int total = all.size();
        int fromIndex = safePage * safeSize;
        List<FlightVO> pageContent;
        if (fromIndex >= total) {
            pageContent = Collections.emptyList();
        } else {
            int toIndex = Math.min(fromIndex + safeSize, total);
            pageContent = new ArrayList<>(all.subList(fromIndex, toIndex));
        }
        return new PageResult<>(pageContent, total, safePage, safeSize);
    }

    /**
     * 判断查询是否可走航线维度缓存：
     * 单日（非flexible）、非flightNo查询、且包含 from+to+date。
     */
    private boolean isRouteCacheable(SearchRequest req) {
        if (req.getFlightNo() != null && !req.getFlightNo().isBlank()) {
            return false;
        }
        if (Boolean.TRUE.equals(req.getFlexible())) {
            return false;
        }
        return req.getFrom() != null && !req.getFrom().isBlank()
                && req.getTo() != null && !req.getTo().isBlank()
                && req.getDate() != null && !req.getDate().isBlank();
    }

    /**
     * Search flights via database with optional mock generation fallback.
     */
    private List<Flight> searchViaDatabase(SearchRequest searchReq) {
        List<Flight> flights = new ArrayList<>();

        // If flightNo is provided, do exact lookup — but still exclude flights
        // that have already departed (otherwise historical records leak through).
        if (searchReq.getFlightNo() != null && !searchReq.getFlightNo().isBlank()) {
            Flight flight = flightMapper.selectOne(
                    new LambdaQueryWrapper<Flight>()
                            .eq(Flight::getFlightNo, searchReq.getFlightNo())
                            .eq(Flight::getIsArchived, false)
                            .gt(Flight::getDepartureTime, LocalDateTime.now()));
            if (flight != null) {
                flights.add(flight);
            }
            return flights;
        }

        if (searchReq.getFrom() == null || searchReq.getFrom().isBlank()
                || searchReq.getTo() == null || searchReq.getTo().isBlank()
                || searchReq.getDate() == null || searchReq.getDate().isBlank()) {
            return flights;
        }

        // 使用 AirportCacheService 内存Map查询（O(1)，无DB访问）
        Airport depAirport = airportCacheService.getByCode(searchReq.getFrom());
        Airport arrAirport = airportCacheService.getByCode(searchReq.getTo());

        if (depAirport == null || arrAirport == null) {
            return Collections.emptyList();
        }

        LocalDate date = LocalDate.parse(searchReq.getDate());
        boolean isFlexible = Boolean.TRUE.equals(searchReq.getFlexible());
        int range = searchReq.getDateRange() != null ? searchReq.getDateRange() : DEFAULT_DATE_RANGE_DAYS;

        // 使用 dep_date DATE 字段查询（利用 idx_flights_search 覆盖索引）
        // 避免 DATE(departure_time) 函数导致索引失效
        LocalDate startDate;
        LocalDate endDate;
        if (isFlexible) {
            int days = Math.min(range, MAX_FLEXIBLE_DATE_RANGE_DAYS);
            startDate = date.minusDays(days);
            endDate = date.plusDays(days);
        } else {
            startDate = date;
            endDate = date;
        }

        flights = flightMapper.selectList(
                new LambdaQueryWrapper<Flight>()
                        .eq(Flight::getDepartureAirportId, depAirport.getId())
                        .eq(Flight::getArrivalAirportId, arrAirport.getId())
                        .eq(Flight::getIsArchived, false)
                        .ge(Flight::getDepDate, startDate)
                        .le(Flight::getDepDate, endDate)
                        .gt(Flight::getDepartureTime, LocalDateTime.now())
                        .last("LIMIT " + MAX_SEARCH_RESULTS));

        // On-demand flight generation has been removed. Flights are now only
        // generated by the scheduled preloader (daily at 14:00 via
        // FlightDataSustainabilityService). If no flights match the search,
        // return an empty list — the frontend will recommend transit options.

        return flights;
    }

    /**
     * 联程航班搜索（A→B→C）
     * 搜索第一段 A→B 和第二段 B→C，找出中转时间 1h-8h 的组合
     * 按总价 + 总行程时间排序，最多返回 20 条
     */
    public List<ItineraryVO> searchItinerary(String from, String via, String to, String date) {
        List<ItineraryVO> results = new ArrayList<>();

        // 解析中转机场的中文城市名（从内存Map查询）
        String transitCityName = via;
        String transitAirportCode = via;
        try {
            Airport viaAirport = airportCacheService.getByCode(via);
            if (viaAirport != null) {
                transitCityName = viaAirport.getCity() != null ? viaAirport.getCity() : via;
                transitAirportCode = viaAirport.getCode();
            }
        } catch (Exception e) {
            log.warn("Failed to resolve transit airport info for {}: {}", via, e.getMessage());
        }

        // 搜索第一段 A→B
        SearchRequest firstLegReq = new SearchRequest();
        firstLegReq.setFrom(from);
        firstLegReq.setTo(via);
        firstLegReq.setDate(date);
        List<FlightVO> firstLegFlights = searchFlights(firstLegReq, null, "departure_asc");

        // 搜索第二段 B→C（允许日期为当天或次日，因为可能跨天中转）
        SearchRequest secondLegReq = new SearchRequest();
        secondLegReq.setFrom(via);
        secondLegReq.setTo(to);
        secondLegReq.setDate(date);
        List<FlightVO> secondLegFlights = searchFlights(secondLegReq, null, "departure_asc");

        if (firstLegFlights.isEmpty() || secondLegFlights.isEmpty()) {
            return results;
        }

        // 拼接联程方案（中转时间 60min - 480min，即 1h-8h）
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

                // 如果第二段在当天第一段之前出发，说明可能跨天，依次尝试加一天、加两天，
                // 取第一个满足中转时间范围的合理衔接。
                if (connectionMinutes < 0) {
                    for (int days = 1; days <= 2; days++) {
                        long crossDayMinutes = Duration.between(firstArrival, secondDeparture.plusDays(days)).toMinutes();
                        if (crossDayMinutes >= MIN_CONNECTION_MINUTES && crossDayMinutes <= MAX_CONNECTION_MINUTES) {
                            connectionMinutes = crossDayMinutes;
                            break;
                        }
                    }
                }

                // 中转时间 60min - 480min (1h-8h)
                if (connectionMinutes >= MIN_CONNECTION_MINUTES && connectionMinutes <= MAX_CONNECTION_MINUTES) {
                    ItineraryVO itinerary = buildItinerary(first, second, (int) connectionMinutes,
                            transitCityName, transitAirportCode);
                    results.add(itinerary);
                }
            }
        }

        // 按总价排序，价格相同时按总行程时间排序
        results.sort(Comparator
                .comparing(ItineraryVO::getTotalPrice, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(ItineraryVO::getTotalDurationMinutes));

        // 最多返回20条
        return results.size() > MAX_ITINERARY_RESULTS ? results.subList(0, MAX_ITINERARY_RESULTS) : results;
    }

    /**
     * Build an {@link ItineraryVO} from two connecting flight segments.
     *
     * <p>This is a shared utility used by both {@link #searchItinerary} and
     * {@link TransitFlightService} to avoid duplicating the itinerary-assembly
     * logic.  It handles cross-day total-duration correction and null-safe
     * price summation.</p>
     *
     * @param first             the first-leg flight (A→B)
     * @param second            the second-leg flight (B→C)
     * @param connectionMinutes layover time in minutes at the transit airport
     * @param transitCity       display name of the transit city
     * @param transitAirport    IATA code of the transit airport
     * @return a populated {@link ItineraryVO}
     */
    public static ItineraryVO buildItinerary(FlightVO first, FlightVO second,
                                             int connectionMinutes,
                                             String transitCity, String transitAirport) {
        BigDecimal totalPrice = BigDecimal.ZERO;
        if (first.getEconomyPrice() != null) {
            totalPrice = totalPrice.add(first.getEconomyPrice());
        }
        if (second.getEconomyPrice() != null) {
            totalPrice = totalPrice.add(second.getEconomyPrice());
        }

        int totalDuration = (int) Duration.between(first.getDepartureTime(), second.getArrivalTime()).toMinutes();
        // Cross-day correction: if the second leg arrives "before" the first
        // departs (clock-time wrap), add one day to the arrival time.
        if (totalDuration < 0) {
            totalDuration = (int) Duration.between(
                    first.getDepartureTime(), second.getArrivalTime().plusDays(1)).toMinutes();
        }

        ItineraryVO itinerary = new ItineraryVO();
        itinerary.setSegments(List.of(first, second));
        itinerary.setTotalDurationMinutes(totalDuration);
        itinerary.setConnectionMinutes(connectionMinutes);
        itinerary.setTotalPrice(totalPrice);
        itinerary.setDepartureCity(first.getDepartureCity());
        itinerary.setArrivalCity(second.getArrivalCity());
        itinerary.setDepartureTime(first.getDepartureTime().toString());
        itinerary.setArrivalTime(second.getArrivalTime().toString());
        itinerary.setTransitCity(transitCity);
        itinerary.setTransitAirport(transitAirport);
        return itinerary;
    }

    /**
     * Get single flight by ID with full details.
     * Cache-Aside: L1 -> DB -> L1
     */
    public FlightVO getFlightById(Long id) {
        String cacheKey = "flight:" + id;
        FlightVO cached = cacheService.get("flightDetail", cacheKey, FlightVO.class);
        if (cached != null) {
            log.debug("L1 cache hit for flightDetail: {}", cacheKey);
            return cached;
        }

        Flight flight = flightMapper.selectById(id);
        if (flight == null) {
            return null;
        }

        FlightVO vo = toFlightVO(flight);
        cacheService.put("flightDetail", cacheKey, vo);
        log.debug("L1 cache miss for flightDetail: {}", cacheKey);
        return vo;
    }

    /**
     * Get flight entity by ID.
     */
    public Flight getFlightEntityById(Long id) {
        return flightMapper.selectById(id);
    }

    /**
     * Archive (soft-delete) flight by ID.
     * 执行软删除（is_archived = TRUE）而非物理删除，避免 seats/orders 外键约束冲突，
     * 同时保留历史订单数据完整性。可通过 restore 端点恢复。
     * 同时清除 ES 索引、L1 搜索缓存和 L2 航线维度缓存，避免脏数据。
     *
     * <p>删除前预检查：</p>
     * <ul>
     *   <li>该航班存在活跃订单（status ∈ PENDING/PAID/CONFIRMED/TICKETED）时抛
     *       {@link FlightDeletionConflictException}，conflictType=ACTIVE_ORDER。</li>
     *   <li>该航班存在已售座位（status=SOLD）时抛
     *       {@link FlightDeletionConflictException}，conflictType=SOLD_SEATS。</li>
     * </ul>
     */
    @Transactional
    public void deleteFlight(Long id) {
        // 预检查 1：活跃订单数
        long activeOrders = orderMapper.countActiveOrdersByFlightId(id,
                List.of("PENDING", "PAID", "CONFIRMED", "TICKETED"));
        if (activeOrders > 0) {
            throw new FlightDeletionConflictException("ACTIVE_ORDER", (int) activeOrders);
        }
        // 预检查 2：已售座位数
        long soldSeats = seatMapper.selectCount(
                new LambdaQueryWrapper<Seat>()
                        .eq(Seat::getFlightId, id)
                        .eq(Seat::getStatus, Seat.STATUS_SOLD));
        if (soldSeats > 0) {
            throw new FlightDeletionConflictException("SOLD_SEATS", (int) soldSeats);
        }

        // 先查询航班信息，用于清除航线缓存
        Flight flight = flightMapper.selectById(id);
        // 软删除（归档）而非硬删除，避免 seats/orders 外键约束冲突，
        // 同时保留历史订单数据的完整性。可通过 restore 端点恢复。
        flightMapper.archiveFlight(id);
        if (flightSearchSyncService != null) {
            flightSearchSyncService.deleteFromEs(id);
        }
        // 清除 L1 搜索缓存（细粒度，全量清除因为难以精确匹配 key）
        cacheService.clearCache("flightSearch");
        // 清除 L2 航线维度缓存（精确清除对应航线+日期）
        if (flight != null && flight.getDepartureTime() != null) {
            Airport dep = airportCacheService.getById(flight.getDepartureAirportId());
            Airport arr = airportCacheService.getById(flight.getArrivalAirportId());
            if (dep != null && arr != null) {
                flightRouteCacheService.evict(dep.getCode(), arr.getCode(),
                        flight.getDepartureTime().toLocalDate());
            }
        }
    }

    /**
     * Get popular destination cities based on future flights with available seats.
     * Delegates to FlightMapper.selectPopularDestinations() which executes
     * a single JOIN+GROUP BY query against the 170K-row flights table.
     * Cached for 5 minutes (cache.caffeine.ttl-seconds) because the underlying
     * data only changes when flights are added/archived (preloader cron at 02:00).
     *
     * <p>Fallback: if the seat-filtered query returns empty or fewer than 3
     * results, log a warning and fall back to the original flight-count-based
     * ranking so the homepage recommendation section remains useful.</p>
     */
    @org.springframework.cache.annotation.Cacheable(value = "popularDestinations", key = "'top10'")
    public List<Map<String, Object>> getPopularDestinations() {
        List<Map<String, Object>> filtered = flightMapper.selectPopularDestinations();
        if (filtered != null && filtered.size() >= MIN_POPULAR_DESTINATIONS) {
            return filtered;
        }

        log.warn("Popular destinations filtered by available seats returned empty/less than 3, "
                + "falling back to flight-count based ranking");
        List<Map<String, Object>> fallback = flightMapper.selectPopularDestinationsFallback();
        if (fallback != null && !fallback.isEmpty()) {
            return fallback;
        }
        return filtered != null ? filtered : Collections.emptyList();
    }

    /**
     * Search flights via Elasticsearch first, then enrich with real-time MySQL data.
     * Returns null when ES is unavailable or returns no results.
     *
     * Supports the following search modes:
     * - flightNo only: fuzzy match on flight number
     * - from + to + date: full route+date search
     * - from + date: all flights departing from a city on a date
     * - to + date: all flights arriving at a city on a date
     * - from only: all future flights from a city (next 7 days)
     * - to only: all future flights to a city (next 7 days)
     * - empty keywords: returns null (degrade to DB)
     */
    private List<FlightVO> searchViaElasticsearch(SearchRequest req) {
        if (searchRepository == null) {
            return null;
        }
        // Clamp start to now() so already-departed flights are excluded
        // even when the user picks today's date.
        LocalDateTime now = LocalDateTime.now();

        // Bound ES result size to match the DB path and prevent large result sets
        // from consuming heap/network before truncation in enrichFromMysql.
        Pageable pageable = PageRequest.of(0, MAX_SEARCH_RESULTS);

        List<FlightDocument> esResults;

        // FlightNo lookup — always constrained to [now, +7d] to avoid returning
        // historical flights (BUG: previously had no time filter at all).
        if (req.getFlightNo() != null && !req.getFlightNo().isBlank()) {
            esResults = searchRepository.findByFlightNoContainingAndDepartureTimeBetween(
                    req.getFlightNo().toUpperCase(Locale.ROOT),
                    toEpochMillis(now), toEpochMillis(now.plusDays(DEFAULT_ES_LOOKAHEAD_DAYS)), pageable);
            if (esResults == null || esResults.isEmpty()) {
                return null;
            }
            return enrichFromMysql(esResults);
        }

        boolean hasFrom = req.getFrom() != null && !req.getFrom().isBlank();
        boolean hasTo = req.getTo() != null && !req.getTo().isBlank();
        boolean hasDate = req.getDate() != null && !req.getDate().isBlank();

        // No search criteria at all — let DB handle it
        if (!hasFrom && !hasTo) {
            return null;
        }

        // Resolve date range (default to next 7 days if no date provided).
        // flexible=true 时按 ±dateRange 天扩展窗口（与 searchViaDatabase 保持一致，
        // 否则 ES 命中即短路返回，模糊日期永远失效）。flexible 请求已被
        // isRouteCacheable 排除在单日 L2 缓存之外，多日结果不会污染缓存。
        LocalDateTime dayStart;
        LocalDateTime dayEnd;
        if (hasDate) {
            LocalDate date = LocalDate.parse(req.getDate());
            LocalDate startDate = date;
            LocalDate endDate = date;
            if (Boolean.TRUE.equals(req.getFlexible())) {
                int range = req.getDateRange() != null ? req.getDateRange() : DEFAULT_DATE_RANGE_DAYS;
                int days = Math.min(range, MAX_FLEXIBLE_DATE_RANGE_DAYS);
                startDate = date.minusDays(days);
                endDate = date.plusDays(days);
            }
            dayStart = LocalDateTime.of(startDate, LocalTime.MIN);
            dayEnd = LocalDateTime.of(endDate, LocalTime.MAX);
            // Don't return flights that already departed today
            if (dayStart.isBefore(now)) {
                dayStart = now;
            }
        } else {
            dayStart = now;
            dayEnd = now.plusDays(DEFAULT_ES_LOOKAHEAD_DAYS);
        }

        // Use airport-code fields (SearchRequest.from/to are IATA codes like "PEK").
        // The legacy city-based queries never matched because the documents store
        // city names (e.g. "北京"), not codes — which forced every search to fall
        // through to the slow ML-generation path.
        if (hasFrom && hasTo) {
            esResults = searchRepository.findByDepartureAirportCodeAndArrivalAirportCodeAndDepartureTimeBetween(
                    req.getFrom().toUpperCase(Locale.ROOT),
                    req.getTo().toUpperCase(Locale.ROOT),
                    toEpochMillis(dayStart), toEpochMillis(dayEnd), pageable);
        } else if (hasFrom) {
            esResults = searchRepository.findByDepartureAirportCodeAndDepartureTimeBetween(
                    req.getFrom().toUpperCase(Locale.ROOT), toEpochMillis(dayStart), toEpochMillis(dayEnd), pageable);
        } else {
            esResults = searchRepository.findByArrivalAirportCodeAndDepartureTimeBetween(
                    req.getTo().toUpperCase(Locale.ROOT), toEpochMillis(dayStart), toEpochMillis(dayEnd), pageable);
        }

        if (esResults == null || esResults.isEmpty()) {
            return null;
        }
        return enrichFromMysql(esResults);
    }

    /** 将 LocalDateTime 按系统默认时区转换为 epoch 毫秒，与 ES 索引中的 long 存储保持一致。 */
    private static Long toEpochMillis(LocalDateTime dateTime) {
        return dateTime == null ? null : dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * Batch-query MySQL for real-time inventory and pricing (avoids N+1).
     *
     * <p>ES queries have no native LIMIT, so a single day's PEK→SHA search can
     * return 200+ flights. Loading seats for all of them (6M+ seats in DB)
     * triggers Java heap OOM. Truncate to {@link #MAX_SEARCH_RESULTS} to match
     * the DB search path and bound memory usage (BUG-001 fix).</p>
     */
    private List<FlightVO> enrichFromMysql(List<FlightDocument> esResults) {
        if (esResults == null || esResults.isEmpty()) {
            return Collections.emptyList();
        }
        List<FlightDocument> limited = esResults;
        if (limited.size() > MAX_SEARCH_RESULTS) {
            log.warn("ES returned {} flights — truncating to {} to prevent OOM",
                    limited.size(), MAX_SEARCH_RESULTS);
            limited = limited.subList(0, MAX_SEARCH_RESULTS);
        }
        List<Long> flightIds = limited.stream()
                .map(FlightDocument::getId)
                .collect(Collectors.toList());
        List<Flight> flights = flightMapper.selectBatchIds(flightIds);

        // Defensive: selectBatchIds does not filter by departure time, so ES
        // index/MySQL drift (or a stale document) could leak already-departed
        // flights. Strip them here as the last line of defence.
        LocalDateTime now = LocalDateTime.now();
        flights.removeIf(f -> f.getDepartureTime() == null || !f.getDepartureTime().isAfter(now));

        // Also filter out archived flights to match the DB search path behavior.
        // ES documents may lag behind the database soft-delete state.
        flights.removeIf(f -> f.getIsArchived() != null && f.getIsArchived());

        // Use batch conversion (handles airline, airport, seat, cabin in bulk)
        return toFlightVOList(flights);
    }

    /**
     * Build a deterministic cache key from search / filter / sort parameters.
     * Uses MD5 hash for consistent, collision-resistant cache key generation.
     */
    private String buildSearchCacheKey(SearchRequest req, FilterRequest filter, String sortBy) {
        StringBuilder sb = new StringBuilder();
        if (req != null) {
            sb.append("from=").append(req.getFrom() != null ? req.getFrom() : "");
            sb.append("|to=").append(req.getTo() != null ? req.getTo() : "");
            sb.append("|date=").append(req.getDate() != null ? req.getDate() : "");
            sb.append("|flightNo=").append(req.getFlightNo() != null ? req.getFlightNo() : "");
            sb.append("|flexible=").append(req.getFlexible() != null ? req.getFlexible() : "");
            sb.append("|dateRange=").append(req.getDateRange() != null ? req.getDateRange() : "");
        }
        if (filter != null) {
            sb.append("|airlines=").append(filter.getAirlines() != null ? java.util.Arrays.toString(filter.getAirlines()) : "");
            sb.append("|priceMin=").append(filter.getPriceMin() != null ? filter.getPriceMin() : "");
            sb.append("|priceMax=").append(filter.getPriceMax() != null ? filter.getPriceMax() : "");
            sb.append("|isDirect=").append(filter.getIsDirect() != null ? filter.getIsDirect() : "");
            sb.append("|departureStart=").append(filter.getDepartureStart() != null ? filter.getDepartureStart() : "");
            sb.append("|departureEnd=").append(filter.getDepartureEnd() != null ? filter.getDepartureEnd() : "");
            sb.append("|maxDuration=").append(filter.getMaxDuration() != null ? filter.getMaxDuration() : "");
            sb.append("|minLuggage=").append(filter.getMinLuggage() != null ? filter.getMinLuggage() : "");
        }
        sb.append("|sort=").append(sortBy != null ? sortBy : "");
        return md5Hash(sb.toString());
    }

    /**
     * Generate MD5 hash of input string for cache key generation.
     */
    private String md5Hash(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] hashBytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hashBytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            log.error("MD5 algorithm not found", e);
            return String.valueOf(input.hashCode());
        }
    }

    /**
     * Convert single Flight entity to FlightVO.
     * Delegates to batch-conversion to reuse cached airline/airport/seat lookups.
     */
    public FlightVO toFlightVO(Flight flight) {
        List<FlightVO> list = toFlightVOList(Collections.singletonList(flight));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Batch-convert Flight entities to FlightVOs using bulk queries for all
     * referenced entities (airlines, airports, seats, cabin classes).
     *
     * <p>优化要点（V32）：</p>
     * <ul>
     *   <li>机场数据从 AirportCacheService 内存Map获取（O(1)，无DB访问）</li>
     *   <li>座位数据从 flight_seat_summary 预聚合表获取（391K行，替代27M行seats表扫描）</li>
     *   <li>20条搜索结果：原~100次查询 → 3次批量查询（airlines + summary + cabins）</li>
     * </ul>
     */
    public List<FlightVO> toFlightVOList(List<Flight> flights) {
        if (flights == null || flights.isEmpty()) {
            return Collections.emptyList();
        }

        // ---- Step 1-5: bulk query all referenced entities ----
        Set<Long> flightIds = new HashSet<>();
        Set<Long> airlineIds = new HashSet<>();
        Set<Long> airportIds = new HashSet<>();
        for (Flight f : flights) {
            if (f.getId() != null) {
                flightIds.add(f.getId());
            }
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

        Map<Long, Airline> airlineMap = airlineIds.isEmpty()
                ? Collections.emptyMap()
                : airlineMapper.selectBatchIds(airlineIds)
                        .stream().collect(Collectors.toMap(Airline::getId, a -> a));

        // 机场数据从内存Map获取（O(1)，无DB访问）
        Map<Long, Airport> airportMap = airportCacheService.getByIds(airportIds);

        // 座位数据从预聚合表获取（替代27M行seats表扫描）
        Map<Long, List<FlightSeatSummary>> summaryByFlight = bulkQuerySeatSummary(flightIds);
        Map<Long, List<CabinClass>> cabinsByFlight = bulkQueryCabinClasses(flightIds);

        // ---- Step 6: assemble FlightVOs using cached maps ----
        List<FlightVO> results = new ArrayList<>(flights.size());
        for (Flight flight : flights) {
            FlightVO vo = new FlightVO();
            vo.setId(flight.getId());
            vo.setFlightNo(flight.getFlightNo());
            vo.setDepartureTime(flight.getDepartureTime());
            vo.setArrivalTime(flight.getArrivalTime());
            vo.setDurationMinutes(flight.getDurationMinutes());
            vo.setStatus(flight.getStatus());
            vo.setPunctualityRate(flight.getPunctualityRate());
            vo.setIsDirect(flight.getIsDirect());
            vo.setLuggageAllowance(flight.getLuggageAllowance());
            vo.setAircraftType(flight.getAircraftType());

            Airline airline = airlineMap.get(flight.getAirlineId());
            if (airline != null) {
                vo.setAirlineCode(airline.getCode());
                vo.setAirlineName(airline.getName());
            }

            Airport depAirport = airportMap.get(flight.getDepartureAirportId());
            if (depAirport != null) {
                vo.setDepartureAirportCode(depAirport.getCode());
                vo.setDepartureAirportName(depAirport.getName());
                vo.setDepartureCity(depAirport.getCity());
            }

            Airport arrAirport = airportMap.get(flight.getArrivalAirportId());
            if (arrAirport != null) {
                vo.setArrivalAirportCode(arrAirport.getCode());
                vo.setArrivalAirportName(arrAirport.getName());
                vo.setArrivalCity(arrAirport.getCity());
            }

            List<FlightSeatSummary> flightSummary = summaryByFlight.getOrDefault(flight.getId(), Collections.emptyList());
            List<CabinClass> cabins = cabinsByFlight.getOrDefault(flight.getId(), Collections.emptyList());

            BigDecimal[] fallbackPrices = computeFallbackPrices(depAirport, arrAirport, flight, cabins, flightSummary);
            populateCabinInfoFromSummary(vo, cabins, flightSummary, fallbackPrices);

            results.add(vo);
        }

        return results;
    }

    /**
     * Bulk query seat summary for all flights, grouped by flightId.
     * Uses flight_seat_summary pre-aggregated table (391K rows) instead of
     * scanning the 27M-row seats table.
     */
    private Map<Long, List<FlightSeatSummary>> bulkQuerySeatSummary(Set<Long> flightIds) {
        Map<Long, List<FlightSeatSummary>> summaryByFlight = new HashMap<>();
        if (flightIds == null || flightIds.isEmpty()) {
            return summaryByFlight;
        }
        List<Long> idList = new ArrayList<>(flightIds);
        for (int i = 0; i < idList.size(); i += BULK_QUERY_BATCH_SIZE) {
            List<Long> batch = idList.subList(i, Math.min(i + BULK_QUERY_BATCH_SIZE, idList.size()));
            List<FlightSeatSummary> batchSummary = flightSeatSummaryMapper.selectByFlightIds(batch);
            for (FlightSeatSummary s : batchSummary) {
                summaryByFlight.computeIfAbsent(s.getFlightId(), k -> new ArrayList<>()).add(s);
            }
        }
        return summaryByFlight;
    }

    /**
     * Bulk query cabin classes for all flights, grouped by flightId.
     * Batched to avoid oversized IN clauses (BUG-001 fix).
     */
    private Map<Long, List<CabinClass>> bulkQueryCabinClasses(Set<Long> flightIds) {
        Map<Long, List<CabinClass>> cabinsByFlight = new HashMap<>();
        if (flightIds == null || flightIds.isEmpty()) {
            return cabinsByFlight;
        }
        List<Long> idList = new ArrayList<>(flightIds);
        for (int i = 0; i < idList.size(); i += BULK_QUERY_BATCH_SIZE) {
            List<Long> batch = idList.subList(i, Math.min(i + BULK_QUERY_BATCH_SIZE, idList.size()));
            List<CabinClass> batchCabins = cabinClassMapper.selectList(
                    new LambdaQueryWrapper<CabinClass>().in(CabinClass::getFlightId, batch));
            for (CabinClass c : batchCabins) {
                cabinsByFlight.computeIfAbsent(c.getFlightId(), k -> new ArrayList<>()).add(c);
            }
        }
        return cabinsByFlight;
    }

    /**
     * Index seat summary by cabinClassId for fast lookup.
     */
    private Map<Long, FlightSeatSummary> indexSummaryByCabin(List<FlightSeatSummary> flightSummary) {
        Map<Long, FlightSeatSummary> summaryByCabin = new HashMap<>();
        for (FlightSeatSummary s : flightSummary) {
            summaryByCabin.put(s.getCabinClassId(), s);
        }
        return summaryByCabin;
    }

    /**
     * Compute dynamic fallback prices when no seat summary records exist.
     * Returns [economy, business, first] or [null, null, null] if not needed.
     */
    private BigDecimal[] computeFallbackPrices(Airport depAirport, Airport arrAirport,
                                               Flight flight, List<CabinClass> cabins,
                                               List<FlightSeatSummary> flightSummary) {
        BigDecimal[] fallback = {null, null, null};
        boolean needsFallback = flightSummary.isEmpty();

        if (needsFallback && depAirport != null && arrAirport != null) {
            try {
                LocalDate flightDate = flight.getDepartureTime().toLocalDate();
                LocalTime noon = LocalTime.of(NOON_HOUR, 0);
                fallback[0] = pricingService.calculatePrice(
                    depAirport.getCode(), arrAirport.getCode(), noon, flightDate);
                fallback[1] = fallback[0].multiply(new BigDecimal("2.8"))
                    .setScale(0, RoundingMode.HALF_UP);
                fallback[2] = fallback[0].multiply(new BigDecimal("5.5"))
                    .setScale(0, RoundingMode.HALF_UP);
            } catch (Exception e) {
                log.warn("Failed to compute fallback price for flight {}: {}",
                    flight.getFlightNo(), e.getMessage());
            }
        }
        return fallback;
    }

    /**
     * Populate cabin price and seat info on FlightVO from pre-aggregated summary.
     */
    private void populateCabinInfoFromSummary(FlightVO vo, List<CabinClass> cabins,
                                              List<FlightSeatSummary> flightSummary,
                                              BigDecimal[] fallbackPrices) {
        Map<Long, FlightSeatSummary> summaryByCabin = indexSummaryByCabin(flightSummary);
        for (CabinClass cabin : cabins) {
            try {
                BigDecimal multiplier = cabin.getPriceMultiplier();
                if (multiplier == null) {
                    log.warn("Cabin {} has null priceMultiplier, skipping", cabin.getId());
                    continue;
                }

                FlightSeatSummary summary = summaryByCabin.get(cabin.getId());
                int availableCount = summary != null ? summary.getAvailableSeats() : 0;
                BigDecimal price = summary != null ? summary.getMinPrice() : null;

                if (multiplier.compareTo(new BigDecimal("1.0")) == 0) {
                    vo.setEconomyPrice(price != null ? price
                        : (fallbackPrices[0] != null ? fallbackPrices[0] : BigDecimal.ZERO));
                    vo.setEconomySeats(summary != null ? availableCount : FALLBACK_ECONOMY_SEATS);
                // cache-bust: also match 2.8 (LocalFlightService) and 2.0 (AdminService)
                } else if (multiplier.compareTo(new BigDecimal("2.0")) == 0
                        || multiplier.compareTo(new BigDecimal("2.8")) == 0) {
                    vo.setBusinessPrice(price != null ? price
                        : (fallbackPrices[1] != null ? fallbackPrices[1] : BigDecimal.ZERO));
                    vo.setBusinessSeats(summary != null ? availableCount : FALLBACK_BUSINESS_SEATS);
                } else if (multiplier.compareTo(new BigDecimal("4.0")) == 0
                        || multiplier.compareTo(new BigDecimal("5.5")) == 0) {
                    vo.setFirstPrice(price != null ? price
                        : (fallbackPrices[2] != null ? fallbackPrices[2] : BigDecimal.ZERO));
                    vo.setFirstSeats(summary != null ? availableCount : FALLBACK_FIRST_SEATS);
                }
            } catch (Exception e) {
                log.warn("Failed to populate cabin info for cabin {}: {}",
                        cabin.getId(), e.getMessage());
            }
        }
    }

    /** 一次查询所选航线的次日航班，复用详情页的价格和库存转换。 */
    public List<FlightVO> getTomorrowDeals(List<String> routes) {
        List<String> keys = routes.stream().distinct().limit(DEAL_ROUTE_LIMIT).toList();
        List<Airport[]> pairs = new ArrayList<>();
        for (String key : keys) {
            Airport from = airportCacheService.getByCode(key.substring(0, 3));
            Airport to = airportCacheService.getByCode(key.substring(4));
            if (from != null && to != null && !from.getId().equals(to.getId())) {
                pairs.add(new Airport[]{from, to});
            }
        }
        if (pairs.isEmpty()) {
            return List.of();
        }
        LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1);
        List<Flight> flights = flightMapper.selectList(new LambdaQueryWrapper<Flight>()
                .eq(Flight::getDepDate, tomorrow)
                .eq(Flight::getIsArchived, false)
                .in(Flight::getStatus, "NORMAL", "DELAYED")
                .and(q -> pairs.forEach(pair -> q.or(p -> p
                        .eq(Flight::getDepartureAirportId, pair[0].getId())
                        .eq(Flight::getArrivalAirportId, pair[1].getId())))));
        Comparator<FlightVO> byPrice = Comparator.comparing(FlightVO::getEconomyPrice)
                .thenComparing(FlightVO::getDepartureTime);
        Map<String, FlightVO> cheapest = new HashMap<>();
        for (FlightVO flight : toFlightVOList(flights)) {
            if (flight.getEconomySeats() == null || flight.getEconomySeats() <= 0
                    || flight.getEconomyPrice() == null || flight.getEconomyPrice().signum() <= 0) {
                continue;
            }
            String key = flight.getDepartureAirportCode() + "-" + flight.getArrivalAirportCode();
            cheapest.merge(key, flight, (a, b) -> byPrice.compare(a, b) <= 0 ? a : b);
        }
        return keys.stream().filter(cheapest::containsKey).map(cheapest::get).toList();
    }
}
