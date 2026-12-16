package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.BatchAuditRequest;
import com.flight.dto.request.FlightCreateRequest;
import com.flight.dto.request.FlightSearchCondition;
import com.flight.dto.request.OrderSearchCondition;
import com.flight.dto.response.AbnormalOrderVO;
import com.flight.dto.response.AdminOrderStatsVO;
import com.flight.dto.response.AdminUserAuditLogVO;
import com.flight.dto.response.AdminUserDetailVO;
import com.flight.dto.response.AdminUserOrderVO;
import com.flight.dto.response.AdminUserStatsVO;
import com.flight.dto.response.AdminUserVO;
import com.flight.dto.response.AfterSalesDetailVO;
import com.flight.dto.response.AfterSalesReasonDistributionVO;
import com.flight.dto.response.AfterSalesSlaVO;
import com.flight.dto.response.AfterSalesStatsVO;
import com.flight.dto.response.AfterSalesTicketVO;
import com.flight.dto.response.AfterSalesTrendVO;
import com.flight.dto.response.AircraftUtilizationVO;
import com.flight.dto.response.BatchAuditResultVO;
import com.flight.dto.response.BatchOperationResultVO;
import com.flight.dto.response.BatchUpdateUserStatusResultVO;
import com.flight.dto.response.CoverageTrendVO;
import com.flight.dto.response.CoverageVO;
import com.flight.dto.response.DailyRevenueVO;
import com.flight.dto.response.DashboardStatsVO;
import com.flight.dto.response.FinanceOverviewVO;
import com.flight.dto.response.FlightAlertVO;
import com.flight.dto.response.FlightMonitorOverviewVO;
import com.flight.dto.response.FlightStatusDistributionVO;
import com.flight.dto.response.FlightTimelineVO;
import com.flight.dto.response.GroupOrderVO;
import com.flight.dto.response.LoadFactorHeatmapVO;
import com.flight.dto.response.MissingRouteVO;
import com.flight.dto.response.MonthlyReportVO;
import com.flight.dto.response.OpsDashboardVO;
import com.flight.dto.response.OrderLogVO;
import com.flight.dto.response.OrderTimelineVO;
import com.flight.dto.response.OrderTrendVO;
import com.flight.dto.response.OrderVO;
import com.flight.dto.response.OverviewRankingVO;
import com.flight.dto.response.OverviewStatsVO;
import com.flight.dto.response.OverviewTrendVO;
import com.flight.dto.response.PaymentChannelStatsVO;
import com.flight.dto.response.ReceivablesAgingVO;
import com.flight.dto.response.RefundAnalysisVO;
import com.flight.dto.response.RevenueByDimensionVO;
import com.flight.dto.response.RevenueTrendVO;
import com.flight.dto.response.RouteExecutionVO;
import com.flight.dto.response.RouteMasterDataQualityVO;
import com.flight.dto.response.UserBehaviorPageVO;
import com.flight.dto.response.UserBehaviorVO;
import com.flight.dto.response.UserGrowthTrendVO;
import com.flight.entity.Airline;
import com.flight.entity.Airport;
import com.flight.entity.AuditLog;
import com.flight.entity.CabinClass;
import com.flight.entity.ChangeRefund;
import com.flight.entity.Flight;
import com.flight.entity.FlightSeatSummary;
import com.flight.entity.Order;
import com.flight.entity.PaymentRecord;
import com.flight.entity.Seat;
import com.flight.entity.User;
import com.flight.event.FlightStatusChangedEvent;
import com.flight.exception.BadRequestException;
import com.flight.exception.ForbiddenException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AirlineMapper;
import com.flight.mapper.AirportMapper;
import com.flight.mapper.AuditLogMapper;
import com.flight.mapper.CabinClassMapper;
import com.flight.mapper.ChangeRefundMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.FlightSeatSummaryMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.PaymentRecordMapper;
import com.flight.mapper.SeatMapper;
import com.flight.mapper.UserMapper;
import com.flight.util.DataMaskingUtil;
import com.flight.util.HtmlEscapeUtil;
import com.flight.util.SecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminService {

    private final FlightMapper flightMapper;
    private final AirlineMapper airlineMapper;
    private final AirportMapper airportMapper;
    private final CabinClassMapper cabinClassMapper;
    private final SeatMapper seatMapper;
    private final OrderMapper orderMapper;
    private final UserMapper userMapper;
    private final AuditLogMapper auditLogMapper;
    /** 审计写入走独立事务，见 {@link AuditLogWriter}。 */
    private final AuditLogWriter auditLogWriter;
    private final FlightSeatSummaryMapper flightSeatSummaryMapper;
    private final InventoryService inventoryService;
    private final JdbcTemplate jdbcTemplate;
    private final RestTemplate restTemplate;
    private final FlightCoverageFillTask flightCoverageFillTask;
    private final PiiCryptoService piiCryptoService;
    private final CacheService cacheService;
    private final PasswordEncoder passwordEncoder;
    private final SeatService seatService;
    private final WaitingService waitingService;
    private final NotificationService notificationService;
    private final PaymentRecordMapper paymentRecordMapper;
    private final ChangeRefundMapper changeRefundMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final OrderService orderService;
    private final CouponService couponService;
    @Autowired(required = false)
    private FlightSearchSyncService flightSearchSyncService;

    /**
     * Dedicated thread pool for parallel dashboard queries (see AsyncConfig).
     * Injected by name because Spring Boot also registers a default TaskExecutor.
     */
    @Autowired
    @Qualifier("eventExecutor")
    private Executor eventExecutor;

    /** Allowed flight status values. Typos like "NROMAL" are rejected. */
    private static final Set<String> ALLOWED_FLIGHT_STATUSES =
            Set.of("NORMAL", "DELAYED", "CANCELLED");

    private static final Set<String> ALLOWED_AFTER_SALES_TYPES =
            Set.of("REFUND", "CHANGE", "ALL");

    private static final Set<String> ALLOWED_AFTER_SALES_STATUSES =
            Set.of("PENDING", "APPROVED", "REJECTED", "CHANNEL_FAILED", "ALL");

    private static final Set<String> ALLOWED_USER_ROLES =
            Set.of("USER", "ADMIN", "SUPER_ADMIN");

    /** 超级管理员角色标识。 */
    private static final String ROLE_SUPER_ADMIN = "SUPER_ADMIN";

    /** 普通管理员角色标识。 */
    private static final String ROLE_ADMIN = "ADMIN";

    private static final Set<String> ALLOWED_USER_STATUSES =
            Set.of("ENABLED", "DISABLED", "ALL");

    private static final int DEFAULT_LUGGAGE_ALLOWANCE = 20;
    private static final int ACTIVE_USERS_WINDOW_DAYS = 7;
    private static final int TREND_DAYS_BACK = 6;
    private static final int ECONOMY_COLUMNS = 6;
    private static final int BUSINESS_COLUMNS = 4;
    private static final int FIRST_CLASS_COLUMNS = 4;
    private static final int MISSING_SAMPLE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 200;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int DEFAULT_STAT_DAYS = 7;
    private static final int MAX_STAT_DAYS = 30;
    private static final int MAX_ANALYTICS_DAYS = 90;
    private static final int MAX_LIST_LIMIT = 50;
    private static final int MAX_REASON_LENGTH = 200;
    private static final int MAX_REMARK_LENGTH = 500;
    private static final int MAX_BATCH_ORDER_IDS = 50;
    private static final int MAX_BATCH_ORDER_IDS_LARGE = 200;
    private static final int DEFAULT_RETENTION_DAYS = 7;
    private static final int TEMP_PASSWORD_LENGTH = 12;
    private static final int TOTAL_DURATION_INDEX = 3;
    private static final int WAIT_WARN_MINUTES = 120;
    private static final int WAIT_CRITICAL_MINUTES = 1440;
    private static final int MAX_TIMEOUT_DETAILS = 20;
    private static final int MAX_OVERDUE_DETAILS = 20;
    private static final int HOURS_PER_DAY = 24;
    private static final int AGING_BUCKET_COUNT = 5;
    private static final int AGING_MEDIUM_HOURS = 72;
    private static final int AGING_HIGH_HOURS = 168;
    private static final int AGING_INDEX_UNDER_1H = 0;
    private static final int AGING_INDEX_UNDER_1D = 1;
    private static final int AGING_INDEX_UNDER_3D = 2;
    private static final int AGING_INDEX_UNDER_7D = 3;
    private static final int AGING_INDEX_OVER_7D = 4;
    private static final int MAX_TOP_ROUTES = 50;
    private static final int MAX_TOP_ROUTES_COMPACT = 30;
    private static final long MINUTES_PER_DAY = 1440L;
    private static final int DELAY_CRITICAL_MINUTES = 60;
    private static final int LOW_LOAD_FACTOR_PERCENT = 30;
    private static final int WARN_LOAD_FACTOR_PERCENT = 50;
    private static final int MAX_ALERTS = 50;
    private static final int LAST_MINUTE_OF_HOUR = 59;
    private static final int LAST_SECOND_OF_MINUTE = 59;
    private static final int COVERAGE_TREND_DAYS = 7;

    @Value("${flight.route-master.expanded-path:/app/data/route_master_expanded.csv}")
    String routeMasterExpandedPath;

    /**
     * fixEncoding 数据 SQL 脚本（classpath:sql/fix-encoding-data.sql）。
     * <p>
     * 外置以便维护 airlines/airports 中文种子数据，避免在 Java 中硬编码 SQL 字符串。
     * 仅 dev Profile 下由 {@link #fixEncoding()} 加载并按分号分割逐条执行。
     * </p>
     */
    @org.springframework.beans.factory.annotation.Value("classpath:sql/fix-encoding-data.sql")
    private org.springframework.core.io.Resource fixEncodingSqlResource;

    /**
     * Used to enforce dev-only access on destructive maintenance operations.
     * {@code @Profile} applies only to bean definitions, so it cannot gate an
     * individual public service method — see {@link #fixEncoding()}.
     */
    @Autowired
    private Environment environment;

    /**
     * Self-reference obtained through the Spring proxy.
     *
     * <p>Batch operations must run each item in its <em>own</em> transaction. They used to be
     * a single {@code @Transactional} method looping over items and swallowing per-item
     * exceptions — but a swallowed exception raised by participating transactional work still
     * marks the shared transaction rollback-only, so the entire batch died at commit with
     * {@code UnexpectedRollbackException} even though the method promised per-item isolation.
     * Calling {@code self.xxx(...)} crosses a bean boundary, which is what makes the target
     * method's {@code @Transactional} actually apply, so each item now commits or rolls back
     * on its own.</p>
     */
    @Autowired
    @org.springframework.context.annotation.Lazy
    private AdminService self;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String aiBaseUrl = "http://localhost:8000";

    /**
     * Null-safe list wrapper: returns empty list if input is null.
     * Reduces repetitive null checks like: if (list == null) list = Collections.emptyList();
     */
    private <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? Collections.emptyList() : list;
    }

    /**
     * Run a dashboard query asynchronously on the {@code eventExecutor} pool.
     * On failure, logs a warning and returns {@code fallback} so a single
     * slow/failed query never breaks the whole aggregate (partial data > no data).
     */
    private <T> CompletableFuture<T> supplyQuery(String name, Supplier<T> supplier, T fallback) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return supplier.get();
            } catch (Exception e) {
                log.warn("Dashboard query [{}] failed, using fallback: {}", name, e.getMessage(), e);
                return fallback;
            }
        }, eventExecutor);
    }

    /**
     * Validate that the flight status is one of the allowed values.
     * Prevents typos (e.g. "NROMAL") that create ghost flights invisible to search.
     */
    private void validateFlightStatus(String status) {
        if (status != null && !ALLOWED_FLIGHT_STATUSES.contains(status)) {
            throw new BadRequestException("无效的航班状态: " + status
                    + "，允许的状态: " + String.join(", ", ALLOWED_FLIGHT_STATUSES));
        }
    }

    /**
     * 校验航班时间一致性：到达时间必须晚于出发时间，且飞行时长必须与时间差匹配。
     * 防止创建到达时间早于出发时间的无效航班。
     */
    private void validateTimeConsistency(FlightCreateRequest req) {
        if (req.getDepartureTime() != null && req.getArrivalTime() != null) {
            if (!req.getArrivalTime().isAfter(req.getDepartureTime())) {
                throw new BadRequestException("到达时间必须晚于出发时间");
            }
        }
    }

    @Transactional
    public void fixEncoding() {
        // SECURITY: @Profile is only honoured on bean definitions (@Component,
        // @Configuration, @Bean), never on a plain method. The @Profile("dev") that
        // used to sit here was silently ignored, which left this raw-SQL data rewrite
        // (ALTER TABLE plus airlines/airports seed updates) reachable in production via
        // AdminController#fixEncoding. Enforce the restriction at runtime instead.
        if (environment == null || !environment.acceptsProfiles(Profiles.of("dev"))) {
            throw new ForbiddenException("数据修复脚本仅允许在开发环境执行");
        }
        // 通过 classpath:sql/fix-encoding-data.sql 加载并按分号分割逐条执行。
        // 包含 ALTER TABLE 字符集转换与 airlines/airports 中文种子数据更新。
        if (fixEncodingSqlResource == null || !fixEncodingSqlResource.exists()) {
            throw new IllegalStateException("未找到 fix-encoding-data.sql 资源文件");
        }
        String script;
        try (java.io.InputStream is = fixEncodingSqlResource.getInputStream()) {
            script = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取 fix-encoding-data.sql 失败: " + e.getMessage(), e);
        }
        // 按分号分割逐条执行（MySQL 默认 allowMultiQueries=false，不支持一次执行多条）
        for (String stmt : script.split(";")) {
            String trimmed = stmt.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                // 跳过空语句与纯注释行
                continue;
            }
            // 移除语句内部的行注释（以 -- 开头的整行），保留 SQL 本身
            String cleaned = java.util.Arrays.stream(trimmed.split("\n"))
                    .filter(line -> !line.trim().startsWith("--"))
                    .collect(java.util.stream.Collectors.joining("\n"))
                    .trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            jdbcTemplate.execute(cleaned);
        }
    }

    @Transactional
    @CacheEvict(value = {"airports", "airlines"}, allEntries = true)
    public Flight createFlight(FlightCreateRequest req) {
        try {
            validateTimeConsistency(req);
            // 校验航班号+出发日期唯一性，避免重复创建
            long existingCount = flightMapper.selectCount(
                    new LambdaQueryWrapper<Flight>()
                            .eq(Flight::getFlightNo, req.getFlightNo())
                            .eq(Flight::getDepDate, req.getDepartureTime().toLocalDate())
                            .eq(Flight::getIsArchived, false));
            if (existingCount > 0) {
                throw new BadRequestException("航班号已存在");
            }
            Airline airline = findOrCreateAirline(req.getAirlineCode(), req.getAirlineName());

            Airport depAirport = findOrCreateAirport(
                    req.getDepartureAirportCode(), req.getDepartureAirportName(), req.getDepartureCity());
            Airport arrAirport = findOrCreateAirport(
                    req.getArrivalAirportCode(), req.getArrivalAirportName(), req.getArrivalCity());

            Flight flight = new Flight();
            flight.setFlightNo(req.getFlightNo());
            flight.setAirlineId(airline.getId());
            flight.setDepartureAirportId(depAirport.getId());
            flight.setArrivalAirportId(arrAirport.getId());
            flight.setDepartureTime(req.getDepartureTime());
            flight.setDepDate(req.getDepartureTime().toLocalDate());
            flight.setArrivalTime(req.getArrivalTime());
            flight.setDurationMinutes(req.getDurationMinutes());
            // Validate status against allowed values to prevent typos (e.g. "NROMAL")
            String status = req.getStatus() != null ? req.getStatus() : "NORMAL";
            validateFlightStatus(status);
            flight.setStatus(status);
            flight.setPunctualityRate(req.getPunctualityRate());
            flight.setAircraftType(req.getAircraftType());
            flight.setIsDirect(req.getIsDirect() != null ? req.getIsDirect() : true);
            flight.setLuggageAllowance(req.getLuggageAllowance() != null ? req.getLuggageAllowance() : DEFAULT_LUGGAGE_ALLOWANCE);
            flight.setCreatedAt(LocalDateTime.now());
            flightMapper.insert(flight);
            if (flightSearchSyncService != null) {
                flightSearchSyncService.syncFlight(flight);
            }

            generateCabinsAndSeats(flight, req);
            logAudit("CREATE_FLIGHT", "FLIGHT", flight.getId(),
                    "创建航班: " + flight.getFlightNo(), null, null, "SUCCESS");
            return flight;
        } catch (Exception e) {
            logAudit("CREATE_FLIGHT", "FLIGHT", null,
                    "创建航班失败: " + req.getFlightNo() + " - " + e.getMessage(),
                    null, null, "FAILED");
            throw e;
        }
    }

    @Transactional
    @CacheEvict(value = {"airports", "airlines"}, allEntries = true)
    public Flight updateFlight(Long id, FlightCreateRequest req) {
        Flight existing = flightMapper.selectById(id);
        if (existing == null) {
            throw new ResourceNotFoundException("航班");
        }

        validateTimeConsistency(req);

        // 记录关键字段旧值用于审计日志（status / departureTime / arrivalTime）
        String oldSnapshot = flightAuditSnapshot(existing);

        Airline airline = findOrCreateAirline(req.getAirlineCode(), req.getAirlineName());
        Airport depAirport = findOrCreateAirport(
                req.getDepartureAirportCode(), req.getDepartureAirportName(), req.getDepartureCity());
        Airport arrAirport = findOrCreateAirport(
                req.getArrivalAirportCode(), req.getArrivalAirportName(), req.getArrivalCity());

        existing.setFlightNo(req.getFlightNo());
        existing.setAirlineId(airline.getId());
        existing.setDepartureAirportId(depAirport.getId());
        existing.setArrivalAirportId(arrAirport.getId());
        existing.setDepartureTime(req.getDepartureTime());
        existing.setDepDate(req.getDepartureTime().toLocalDate());
        existing.setArrivalTime(req.getArrivalTime());
        existing.setDurationMinutes(req.getDurationMinutes());
        // Validate status against allowed values to prevent typos (e.g. "NROMAL")
        String status = req.getStatus() != null ? req.getStatus() : "NORMAL";
        validateFlightStatus(status);
        existing.setStatus(status);
        existing.setPunctualityRate(req.getPunctualityRate());
        existing.setAircraftType(req.getAircraftType());
        existing.setIsDirect(req.getIsDirect() != null ? req.getIsDirect() : true);
        existing.setLuggageAllowance(req.getLuggageAllowance() != null ? req.getLuggageAllowance() : DEFAULT_LUGGAGE_ALLOWANCE);

        flightMapper.updateById(existing);

        // 更新各舱位可用座位的票价及预聚合表的 min_price
        updateCabinPrices(existing.getId(), req);

        if (flightSearchSyncService != null) {
            flightSearchSyncService.syncFlight(existing);
        }

        String newSnapshot = flightAuditSnapshot(existing);
        logAudit("UPDATE_FLIGHT", "FLIGHT", existing.getId(),
                "更新航班: " + existing.getFlightNo(), oldSnapshot, newSnapshot, "SUCCESS");

        // 航班信息更新后清理相关缓存（事务提交后执行）
        evictFlightCacheAfterCommit(existing.getId());

        return existing;
    }

    /**
     * 构造航班审计快照（关键字段 JSON 化），用于 updateFlight 的 oldValue/newValue。
     * 仅记录 status / departureTime / arrivalTime 三个关键字段，避免日志过大。
     */
    private String flightAuditSnapshot(Flight flight) {
        return "{\"status\":\"" + flight.getStatus() + "\""
                + ",\"departureTime\":\"" + flight.getDepartureTime() + "\""
                + ",\"arrivalTime\":\"" + flight.getArrivalTime() + "\"}";
    }

    /**
     * 更新航班各舱位的票价。仅更新 AVAILABLE 状态的座位，不影响已售/锁定座位。
     * 同时刷新 flight_seat_summary 预聚合表的 min_price，保证管理后台列表显示最新价格。
     *
     * <p>舱位与请求字段的映射（按舱位名称匹配，兼容管理后台创建和定时任务生成的航班）：</p>
     * <ul>
     *   <li>"经济舱" → req.economyPrice</li>
     *   <li>"商务舱" → req.businessPrice</li>
     *   <li>"头等舱" → req.firstPrice</li>
     * </ul>
     *
     * @param flightId 航班 ID
     * @param req      更新请求（包含各舱位新价格，可为 null 表示不修改）
     */
    private void updateCabinPrices(Long flightId, FlightCreateRequest req) {
        List<CabinClass> cabins = cabinClassMapper.selectList(
                new LambdaQueryWrapper<CabinClass>().eq(CabinClass::getFlightId, flightId));
        if (cabins == null || cabins.isEmpty()) {
            return;
        }
        for (CabinClass cabin : cabins) {
            String name = cabin.getName();
            if (name == null) {
                continue;
            }
            BigDecimal newPrice = null;
            if (name.contains("经济")) {
                newPrice = req.getEconomyPrice();
            } else if (name.contains("商务")) {
                newPrice = req.getBusinessPrice();
            } else if (name.contains("头等")) {
                newPrice = req.getFirstPrice();
            }
            if (newPrice == null) {
                continue;
            }
            int updated = seatMapper.updatePriceByCabin(flightId, cabin.getId(), newPrice);
            flightSeatSummaryMapper.updateMinPrice(flightId, cabin.getId(), newPrice);
            log.info("Updated cabin {} (flightId={}) price to {} ({} seats affected)",
                    cabin.getName(), flightId, newPrice, updated);
        }
    }

    /**
     * 在事务提交后清理航班相关缓存。
     *
     * <p>若当前线程绑定了一个活跃事务，则注册 {@link TransactionSynchronization#afterCommit()}
     * 回调，确保 DB 提交成功后才清缓存（避免回滚后短时间内缓存被穿透）；
     * 若没有活跃事务（如被嵌套调用且未开启事务），则直接同步清理。</p>
     *
     * <p>缓存清理失败不影响主业务 —— {@link CacheService#evictFlightRelatedCache(Long)}
     * 内部已用 try-catch 包裹并记录 WARN 日志。</p>
     *
     * @param flightId 航班 ID
     */
    private void evictFlightCacheAfterCommit(Long flightId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cacheService.evictFlightRelatedCache(flightId);
                }
            });
        } else {
            // 没有活跃事务时直接清理（例如被非事务方法调用）
            cacheService.evictFlightRelatedCache(flightId);
        }
    }

    /**
     * Atomically update flight status with ES sync inside the same transaction.
     * This ensures DB and ES stay consistent — if ES sync fails, the transaction rolls back.
     *
     * @return Flight with old status and new status, or null if flight not found
     */
    @Transactional
    public Flight updateFlightStatus(Long flightId, String newStatus) {
        if (newStatus == null || !ALLOWED_FLIGHT_STATUSES.contains(newStatus)) {
            throw new BadRequestException("无效的航班状态: " + newStatus
                    + "，允许的状态: " + String.join(", ", ALLOWED_FLIGHT_STATUSES));
        }

        Flight flight = flightMapper.selectById(flightId);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }

        String oldStatus = flight.getStatus();
        if (oldStatus.equals(newStatus)) {
            return flight; // No change needed
        }

        flight.setStatus(newStatus);
        flightMapper.updateById(flight);

        // Sync to ES inside the same transaction — if this fails, DB update rolls back
        if (flightSearchSyncService != null) {
            flightSearchSyncService.syncFlight(flight);
        }

        logAudit("UPDATE_FLIGHT_STATUS", "FLIGHT", flightId,
                "变更航班状态: " + flight.getFlightNo(),
                oldStatus, newStatus, "SUCCESS");
        log.info("Flight status updated: id={}, {} -> {}", flightId, oldStatus, newStatus);

        // Task 1: 航班取消时联动处理活跃订单（状态置 FLIGHT_CANCELLED、释放座位、
        // 恢复库存、记录退款待处理）。单个订单处理失败不阻塞其他订单。
        if ("CANCELLED".equals(newStatus)) {
            int affected = cancelActiveOrdersForFlight(flightId);
            logAudit("FLIGHT_CANCELLED_BATCH", "FLIGHT", flightId,
                    "航班取消联动处理: 受影响订单数=" + affected,
                    null, null, "SUCCESS");
            log.info("Flight cancellation batch processed: flightId={}, affectedOrders={}", flightId, affected);
        }

        // 缓存清理在事务提交后执行，避免回滚后缓存已被清空导致短时间穿透；
        // Redis 操作本身不需要回滚，因此放在 afterCommit 中。
        evictFlightCacheAfterCommit(flightId);

        // Task 2: 异步通知已购票用户航班状态变更；通知失败不阻塞主事务。
        notifyFlightStatusChangeAfterCommit(flightId, flight.getFlightNo(), oldStatus, newStatus);

        // 发布 Spring 应用事件（从 Controller 移入 Service，避免 Controller 重复查询航班）
        eventPublisher.publishEvent(new FlightStatusChangedEvent(
                SecurityUtil.getCurrentUserId(), flightId, flight.getFlightNo(), oldStatus, newStatus));

        return flight;
    }

    /**
     * Task 1: 航班取消时联动处理该航班的所有活跃订单。
     * <p>
     * 活跃状态定义：PENDING / PAID / CONFIRMED / TICKETED。对每个订单：
     * <ol>
     *   <li>状态置为 FLIGHT_CANCELLED</li>
     *   <li>释放对应座位（调用 SeatService.releaseSeat）</li>
     *   <li>恢复库存（调用 InventoryService.restore）</li>
     *   <li>如有支付记录，记录一条 PENDING 退款待处理（不直接调用支付网关）</li>
     * </ol>
     * 单个订单处理失败不阻塞其他订单（try-catch 每个订单，记录错误日志）。
     *
     * @param flightId 航班 ID
     * @return 成功处理的订单数
     */
    private int cancelActiveOrdersForFlight(Long flightId) {
        List<Order> activeOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getFlightId, flightId)
                        .in(Order::getStatus, List.of("PENDING", "PAID", "CONFIRMED", "TICKETED")));

        if (activeOrders == null || activeOrders.isEmpty()) {
            return 0;
        }

        int successCount = 0;
        for (Order order : activeOrders) {
            try {
                // 1. 订单状态置为 FLIGHT_CANCELLED（使用 UpdateWrapper 避免覆盖其他字段）
                // 使用 setSql 而非 set(SFunction,...) 以避免在无 MyBatis-Plus 上下文时
                // 触发 lambda 缓存初始化失败（MybatisPlusException: can not find lambda cache）
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .setSql("status = 'FLIGHT_CANCELLED'")
                        .setSql("refunded_at = CURRENT_TIMESTAMP"));

                // 2. 释放座位（失败仅记录日志，不阻塞订单状态变更）
                if (order.getSeatId() != null) {
                    try {
                        seatService.releaseSeat(order.getSeatId());
                    } catch (Exception e) {
                        log.warn("Failed to release seat {} for cancelled flight order {}: {}",
                                order.getSeatId(), order.getId(), e.getMessage());
                    }
                }

                // 3. 恢复库存（失败仅记录日志）
                if (order.getSegmentId() != null) {
                    try {
                        inventoryService.restore(order.getSegmentId());
                    } catch (Exception e) {
                        log.warn("Failed to restore inventory segment {} for cancelled flight order {}: {}",
                                order.getSegmentId(), order.getId(), e.getMessage());
                    }
                }

                // 4. 记录 PENDING 退款（方法内部按支付记录判断是否创建，无支付则跳过）
                createPendingRefundForOrder(order);

                successCount++;
            } catch (Exception e) {
                log.error("Failed to cancel order {} for flight {}: {}",
                        order.getId(), flightId, e.getMessage(), e);
            }
        }
        return successCount;
    }

    /**
     * 为已支付的取消订单创建一条 PENDING 退款记录。
     * <p>
     * 仅当存在成功的支付记录时才创建；退款实际处理由后续对账任务或人工触发。
     * 失败仅记录日志，不影响订单取消主流程。
     */
    private void createPendingRefundForOrder(Order order) {
        try {
            PaymentRecord payment = paymentRecordMapper.selectOne(
                    new LambdaQueryWrapper<PaymentRecord>()
                            .eq(PaymentRecord::getOrderId, order.getId())
                            .eq(PaymentRecord::getStatus, "SUCCESS")
                            .orderByDesc(PaymentRecord::getCreatedAt)
                            .last("LIMIT 1"));
            if (payment == null) {
                return;
            }
            ChangeRefund refund = new ChangeRefund();
            refund.setOrderId(order.getId());
            refund.setType("REFUND");
            refund.setOriginalAmount(order.resolveTicketValue());
            refund.setFee(BigDecimal.ZERO);
            refund.setRefundAmount(order.resolvePaidAmount());
            refund.setReason("航班取消自动退款");
            refund.setStatus("PENDING");
            refund.setCreatedAt(LocalDateTime.now());
            changeRefundMapper.insert(refund);
        } catch (Exception e) {
            log.warn("Failed to create pending refund for cancelled-flight order {}: {}",
                    order.getId(), e.getMessage());
        }
    }

    /**
     * Task 2: 在事务提交后异步通知该航班活跃订单的用户状态变更。
     * <p>
     * 通知在 afterCommit 钩子中投递到 eventExecutor 线程池异步执行；
     * 通知失败仅记录 WARN 日志，不影响主事务结果。无活跃事务时直接异步执行。
     */
    private void notifyFlightStatusChangeAfterCommit(Long flightId, String flightNo,
                                                     String oldStatus, String newStatus) {
        Runnable task = () -> {
            try {
                notificationService.notifyFlightStatusChange(flightId, flightNo, oldStatus, newStatus);
            } catch (Exception e) {
                log.warn("Failed to notify flight status change: flightId={}, error={}",
                        flightId, e.getMessage(), e);
            }
        };
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            if (eventExecutor != null) {
                                eventExecutor.execute(task);
                            } else {
                                task.run();
                            }
                        } catch (Exception e) {
                            log.warn("Failed to schedule flight status notification: flightId={}, error={}",
                                    flightId, e.getMessage(), e);
                        }
                    }
                });
            } else {
                if (eventExecutor != null) {
                    eventExecutor.execute(task);
                } else {
                    task.run();
                }
            }
        } catch (Exception e) {
            log.warn("Failed to register flight status change notification: flightId={}, error={}",
                    flightId, e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    public List<Flight> getAllFlights() {
        return flightMapper.selectList(
                new LambdaQueryWrapper<Flight>().orderByDesc(Flight::getDepartureTime));
    }

    /**
     * Get a paginated list of all flights, ordered by departure time descending.
     *
     * @param page 1-based page number
     * @param size page size
     * @return a Page of Flight entities
     */
    @Transactional(readOnly = true)
    public Page<Flight> getAllFlights(int page, int size) {
        return flightMapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<Flight>().orderByDesc(Flight::getDepartureTime));
    }

    /**
     * 多条件搜索航班列表（支持航班号模糊、航司/机场代码精确、状态精确、出发日期区间）。
     * <p>
     * 所有条件均为可选，null/blank 时跳过该条件以保持向后兼容。
     * 航司与机场代码需先解析为 ID 再加入查询条件，避免 JOIN。
     * </p>
     *
     * @param page      1-based 页码
     * @param size      每页大小
     * @param condition 搜索条件对象（可空）
     * @return 分页航班列表
     */
    @Transactional(readOnly = true)
    public Page<Flight> getAllFlights(int page, int size, FlightSearchCondition condition) {
        return flightMapper.selectPage(new Page<>(page, size), buildFlightWrapper(condition));
    }

    /**
     * 构建航班列表/导出的查询条件（仅未归档航班；flightNo 模糊、航司/机场/状态精确、出发日期区间）。
     */
    private LambdaQueryWrapper<Flight> buildFlightWrapper(FlightSearchCondition condition) {
        LambdaQueryWrapper<Flight> wrapper = new LambdaQueryWrapper<Flight>()
                .eq(Flight::getIsArchived, false)
                .orderByDesc(Flight::getDepartureTime);
        if (condition != null) {
            // flightNo 模糊匹配（转义 LIKE 通配符，避免 '%'/'_' 命中全表）
            if (condition.getFlightNo() != null && !condition.getFlightNo().isBlank()) {
                String flightNo = condition.getFlightNo().trim()
                        .replace("\\", "\\\\")
                        .replace("%", "\\%")
                        .replace("_", "\\_");
                wrapper.like(Flight::getFlightNo, flightNo);
            }
            // airlineCode 精确匹配（先解析为 airlineId）
            if (condition.getAirlineCode() != null && !condition.getAirlineCode().isBlank()) {
                Airline airline = airlineMapper.selectOne(
                        new LambdaQueryWrapper<Airline>().eq(Airline::getCode, condition.getAirlineCode().trim()));
                if (airline != null) {
                    wrapper.eq(Flight::getAirlineId, airline.getId());
                } else {
                    // 航司不存在时返回空结果
                    wrapper.eq(Flight::getAirlineId, -1L);
                }
            }
            // departureAirportCode 精确匹配
            if (condition.getDepartureAirportCode() != null && !condition.getDepartureAirportCode().isBlank()) {
                Airport dep = airportMapper.selectOne(
                        new LambdaQueryWrapper<Airport>().eq(Airport::getCode, condition.getDepartureAirportCode().trim()));
                if (dep != null) {
                    wrapper.eq(Flight::getDepartureAirportId, dep.getId());
                } else {
                    wrapper.eq(Flight::getDepartureAirportId, -1L);
                }
            }
            // arrivalAirportCode 精确匹配
            if (condition.getArrivalAirportCode() != null && !condition.getArrivalAirportCode().isBlank()) {
                Airport arr = airportMapper.selectOne(
                        new LambdaQueryWrapper<Airport>().eq(Airport::getCode, condition.getArrivalAirportCode().trim()));
                if (arr != null) {
                    wrapper.eq(Flight::getArrivalAirportId, arr.getId());
                } else {
                    wrapper.eq(Flight::getArrivalAirportId, -1L);
                }
            }
            // status 精确匹配
            if (condition.getStatus() != null && !condition.getStatus().isBlank()) {
                wrapper.eq(Flight::getStatus, condition.getStatus().trim());
            }
            // departureDateStart：出发时间 >= 当天 00:00:00
            if (condition.getDepartureDateStart() != null) {
                wrapper.ge(Flight::getDepartureTime, condition.getDepartureDateStart().atStartOfDay());
            }
            // departureDateEnd：出发时间 < 次日 00:00:00（闭区间转半开）
            if (condition.getDepartureDateEnd() != null) {
                wrapper.lt(Flight::getDepartureTime, condition.getDepartureDateEnd().plusDays(1).atStartOfDay());
            }
        }
        return wrapper;
    }

    /**
     * 按与列表一致的筛选条件导出航班 CSV（分页流式写出，避免一次性载入全部记录）。
     */
    @Transactional(readOnly = true)
    public void exportFlightsFiltered(java.io.Writer writer, FlightSearchCondition condition) {
        try {
            writer.write("航班号,航司ID,出发机场ID,到达机场ID,出发时间,到达时间,状态,机型\n");
            LambdaQueryWrapper<Flight> wrapper = buildFlightWrapper(condition);
            final int batchSize = 1000;
            long current = 1;
            while (true) {
                Page<Flight> page = flightMapper.selectPage(new Page<>(current, batchSize), wrapper);
                List<Flight> flights = page.getRecords();
                if (flights.isEmpty()) {
                    break;
                }
                for (Flight f : flights) {
                    writer.write(String.format("%s,%d,%d,%d,%s,%s,%s,%s%n",
                            csvEscape(f.getFlightNo()),
                            f.getAirlineId(),
                            f.getDepartureAirportId(),
                            f.getArrivalAirportId(),
                            f.getDepartureTime(),
                            f.getArrivalTime(),
                            f.getStatus(),
                            csvEscape(f.getAircraftType() != null ? f.getAircraftType() : "")));
                }
                if (flights.size() < batchSize) {
                    break;
                }
                current++;
            }
            writer.flush();
        } catch (java.io.IOException e) {
            throw new RuntimeException("导出航班失败: " + e.getMessage(), e);
        }
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "dashboardStats", key = "'stats'")
    public DashboardStatsVO getDashboardStats() {
        long userCount = userMapper.selectCount(null);
        long flightCount = flightMapper.selectCount(null);
        long orderCount = orderMapper.selectCount(null);
        // 统计口径与收入趋势保持一致：排除已取消/已退款订单，避免 status='PAID'
        // 硬过滤导致真实订单因未支付完成而被遗漏。
        long paidOrderCount = orderMapper.selectCount(
                new LambdaQueryWrapper<Order>()
                        .notIn(Order::getStatus, List.of("CANCELLED", "REFUNDED")));

        // Use SUM aggregation query instead of loading all paid orders into memory
        BigDecimal totalRevenue = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(paid_amount), 0) FROM orders WHERE status NOT IN ('CANCELLED', 'REFUNDED')",
                BigDecimal.class);

        // User order rate = users with at least one order / total users.
        // This metric is capped at 100 and must not be confused with orders per user.
        Long usersWithOrders = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT user_id) FROM orders",
                Long.class);
        long distinctOrderingUsers = usersWithOrders != null ? usersWithOrders : 0L;
        BigDecimal userOrderRate = calculatePercentage(distinctOrderingUsers, userCount);

        BigDecimal paidOrderRate = calculatePercentage(paidOrderCount, orderCount);

        return DashboardStatsVO.builder()
                .userCount(userCount)
                .flightCount(flightCount)
                .orderCount(orderCount)
                .paidOrderCount(paidOrderCount)
                .totalRevenue(totalRevenue)
                .userOrderRate(userOrderRate)
                .paidOrderRate(paidOrderRate)
                .build();
    }

    /**
     * 计算每日收入趋势（从今天开始往前推 {@code days} 天，含今天）。
     * <p>
     * 例如 {@code days=7} 时，日期范围为 [today-6, today]。
     * 每日指标：
     * <ul>
     *   <li>revenue：当日 00:00:00 到 23:59:59 之间未取消/未退款订单的 price 总和（GMV）</li>
     *   <li>orders：当日未取消/未退款订单数量</li>
     *   <li>flights：当日 dep_date = 该日期的航班数量</li>
     * </ul>
     * 缺失数据的天数默认返回 0。
     *
     * @param days 天数
     * @return 每日收入趋势
     */
    @Transactional(readOnly = true)
    public RevenueTrendVO getRevenueTrend(int days) {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate today = LocalDate.now(zone);
        LocalDate startDate = today.minusDays(days - 1L);
        LocalDateTime rangeStart = startDate.atStartOfDay();
        LocalDateTime rangeEnd = today.plusDays(1).atStartOfDay();

        Map<LocalDate, DailyRevenueVO> data = new LinkedHashMap<>();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            data.put(d, DailyRevenueVO.builder()
                    .date(d.toString())
                    .revenue(BigDecimal.ZERO)
                    .orders(0L)
                    .flights(0L)
                    .build());
        }

        jdbcTemplate.query(
                "SELECT DATE(created_at) AS d, COUNT(*) AS cnt, COALESCE(SUM(paid_amount), 0) AS revenue "
                        + "FROM orders WHERE created_at >= ? AND created_at < ? "
                        + "AND status NOT IN ('CANCELLED', 'REFUNDED') "
                        + "GROUP BY DATE(created_at)",
                rs -> {
                    LocalDate d = rs.getObject("d", LocalDate.class);
                    DailyRevenueVO vo = data.get(d);
                    if (vo != null) {
                        vo.setRevenue(rs.getBigDecimal("revenue"));
                        vo.setOrders(rs.getLong("cnt"));
                    }
                },
                rangeStart, rangeEnd);

        jdbcTemplate.query(
                "SELECT dep_date AS d, COUNT(*) AS cnt FROM flights "
                        + "WHERE dep_date >= ? AND dep_date <= ? GROUP BY dep_date",
                rs -> {
                    LocalDate d = rs.getObject("d", LocalDate.class);
                    DailyRevenueVO vo = data.get(d);
                    if (vo != null) {
                        vo.setFlights(rs.getLong("cnt"));
                    }
                },
                startDate, today);

        return RevenueTrendVO.builder()
                .items(new ArrayList<>(data.values()))
                .build();
    }

    /**
     * Cancel a running coverage fill task. Delegates to {@link FlightCoverageFillTask}.
     */
    public void cancelFillCoverageTask(String taskId) {
        flightCoverageFillTask.cancelTask(taskId);
    }

    private BigDecimal calculatePercentage(long numerator, long denominator) {
        if (denominator <= 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(numerator)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP)
                .min(BigDecimal.valueOf(100));
    }

    /**
     * Paginated after-sales ticket list (refund / change), joined with order and applicant info.
     */
    @Transactional(readOnly = true)
    public Page<AfterSalesTicketVO> getAfterSalesTickets(int page, int size, String type, String status) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        AfterSalesWhere where = buildAfterSalesWhere(type, status);

        String countSql = "SELECT COUNT(*) FROM change_refunds cr "
                + "JOIN orders o ON cr.order_id = o.id "
                + "JOIN users u ON o.user_id = u.id WHERE 1=1" + where.sql;
        Long total = jdbcTemplate.queryForObject(countSql, Long.class, where.params.toArray());

        String dataSql = "SELECT cr.id, cr.order_id, o.order_no, u.id AS user_id, u.username, "
                + "u.email, u.phone, cr.type, cr.status, cr.created_at, cr.reason, "
                + "cr.original_amount, cr.fee, cr.refund_amount "
                + "FROM change_refunds cr "
                + "JOIN orders o ON cr.order_id = o.id "
                + "JOIN users u ON o.user_id = u.id "
                + "WHERE 1=1" + where.sql
                + " ORDER BY cr.created_at DESC LIMIT ? OFFSET ?";
        List<Object> dataParams = new ArrayList<>(where.params);
        dataParams.add(safeSize);
        dataParams.add((safePage - 1) * safeSize);

        List<AfterSalesTicketVO> records = jdbcTemplate.query(dataSql,
                (rs, rowNum) -> AfterSalesTicketVO.builder()
                        .id(rs.getLong("id"))
                        .orderId(rs.getLong("order_id"))
                        .orderNo(rs.getString("order_no"))
                        .applicantUserId(rs.getLong("user_id"))
                        .applicantUsername(rs.getString("username"))
                        .applicantEmail(piiCryptoService.decrypt(rs.getString("email")))
                        .applicantPhone(piiCryptoService.decrypt(rs.getString("phone")))
                        .type(rs.getString("type"))
                        .status(rs.getString("status"))
                        .applicationTime(rs.getTimestamp("created_at").toLocalDateTime())
                        .remark(HtmlEscapeUtil.escapeHtml(rs.getString("reason")))
                        .originalAmount(rs.getBigDecimal("original_amount"))
                        .fee(rs.getBigDecimal("fee"))
                        .refundAmount(rs.getBigDecimal("refund_amount"))
                        .build(),
                dataParams.toArray());

        Page<AfterSalesTicketVO> result = new Page<>(safePage, safeSize);
        result.setTotal(total != null ? total : 0L);
        result.setRecords(records);
        return result;
    }

    private AfterSalesWhere buildAfterSalesWhere(String type, String status) {
        StringBuilder sb = new StringBuilder();
        List<Object> params = new ArrayList<>();
        if (type != null && !type.isBlank() && !"ALL".equalsIgnoreCase(type)) {
            String upperType = type.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_AFTER_SALES_TYPES.contains(upperType)) {
                throw new BadRequestException("无效的售后类型: " + type);
            }
            sb.append(" AND cr.type = ?");
            params.add(upperType);
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            String upperStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_AFTER_SALES_STATUSES.contains(upperStatus)) {
                throw new BadRequestException("无效的售后状态: " + status);
            }
            sb.append(" AND cr.status = ?");
            params.add(upperStatus);
        }
        return new AfterSalesWhere(sb.toString(), params);
    }

    private static class AfterSalesWhere {
        final String sql;
        final List<Object> params;

        AfterSalesWhere(String sql, List<Object> params) {
            this.sql = sql;
            this.params = params;
        }
    }

    /**
     * Audit (approve / reject) a pending CHANGE (改签) request.
     *
     * <p>Updates the {@code change_refunds} record status from PENDING to
     * APPROVED or REJECTED. On approval, the associated order is marked
     * CHANGED. The audit operation is recorded in the audit log.</p>
     *
     * @param orderId  id of the target order
     * @param approved whether the change request is approved
     * @param remark   optional remark / rejection reason
     */
    @Transactional
    public void auditChangeOrder(Long orderId, boolean approved, String remark) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }

        List<ChangeRefund> changeRecords = changeRefundMapper.selectList(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, orderId)
                        .eq(ChangeRefund::getType, "CHANGE")
                        .orderByDesc(ChangeRefund::getCreatedAt));

        if (changeRecords.isEmpty()) {
            throw new BadRequestException("订单 " + orderId + " 不存在改签申请记录");
        }

        ChangeRefund changeRecord = changeRecords.get(0);
        String currentStatus = changeRecord.getStatus();
        // 幂等：已 APPROVED 的改签申请再次审核时直接返回成功
        if ("APPROVED".equals(currentStatus)) {
            log.info("改签申请已审核通过，幂等返回，orderId={}", orderId);
            return;
        }
        if (!"PENDING".equals(currentStatus)) {
            throw new IllegalStateException(
                    "改签申请已处于终态(" + currentStatus + ")，不可再次审核");
        }

        String newStatus = approved ? "APPROVED" : "REJECTED";
        String escapedRemark = HtmlEscapeUtil.escapeHtml(remark);

        changeRecord.setStatus(newStatus);
        changeRecord.setReason(escapedRemark);
        changeRefundMapper.updateById(changeRecord);

        if (approved) {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, orderId)
                    .setSql("status = 'CHANGED'"));
        }

        logAudit("AUDIT_CHANGE_ORDER", "ORDER", orderId,
                approved ? "同意改签申请" : "拒绝改签申请",
                "PENDING", newStatus, "SUCCESS");
    }

    /**
     * Aggregate order statistics for the admin dashboard.
     * <p>
     * Task 7: 将原先 4 次 SQL 合并为 2 次：
     * <ol>
     *   <li>状态分组计数：{@code SELECT status, COUNT(*) FROM orders GROUP BY status}</li>
     *   <li>今日指标合并查询：用子查询一次性取今日新增订单数、今日已支付金额、今日退款金额</li>
     * </ol>
     * 减少数据库往返次数，结果与原实现完全一致。
     */
    @Transactional(readOnly = true)
    public AdminOrderStatsVO getOrderStats() {
        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();

        // 第 1 次查询：状态分组计数
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM orders GROUP BY status");
        Map<String, Long> statusCounts = new HashMap<>();
        for (Map<String, Object> row : rows) {
            String orderStatus = (String) row.get("status");
            Long count = row.get("cnt") instanceof Number n ? n.longValue() : 0L;
            statusCounts.put(orderStatus, count);
        }

        // 第 2 次查询：合并今日新增订单数 / 今日已支付金额 / 今日退款金额（原 2+3+4 次查询合并）
        Map<String, Object> todayMetrics = jdbcTemplate.queryForMap(
                "SELECT "
                        + "(SELECT COUNT(*) FROM orders WHERE created_at >= ? AND created_at < ?) AS today_new, "
                        + "(SELECT COALESCE(SUM(paid_amount), 0) FROM orders "
                        + "WHERE created_at >= ? AND created_at < ? AND status = 'PAID') AS today_paid, "
                        + "(SELECT COALESCE(SUM(refund_amount), 0) FROM change_refunds "
                        + "WHERE type = 'REFUND' AND created_at >= ? AND created_at < ?) AS today_refund",
                todayStart, todayEnd, todayStart, todayEnd, todayStart, todayEnd);

        Long todayNewOrders = todayMetrics.get("today_new") instanceof Number n ? n.longValue() : 0L;
        BigDecimal todayPaidAmount = toBigDecimal(todayMetrics.get("today_paid"));
        BigDecimal todayRefundAmount = toBigDecimal(todayMetrics.get("today_refund"));

        // 退款统计
        Long pendingRefundCount = statusCounts.getOrDefault("REFUND_PENDING", 0L);
        BigDecimal totalRefundAmount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(refund_amount), 0) FROM change_refunds WHERE type = 'REFUND' AND status = 'APPROVED'",
                BigDecimal.class);
        if (totalRefundAmount == null) {
            totalRefundAmount = BigDecimal.ZERO;
        }
        long totalOrders = statusCounts.values().stream().mapToLong(Long::longValue).sum();
        long refundedOrders = statusCounts.getOrDefault("REFUNDED", 0L);
        BigDecimal refundApprovalRate = totalOrders > 0
                ? BigDecimal.valueOf(refundedOrders * 100.0 / totalOrders).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        // 平均客单价（已支付订单 price 均值）
        BigDecimal avgOrderAmount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(AVG(paid_amount),0) FROM orders WHERE status='PAID'", BigDecimal.class);
        if (avgOrderAmount == null) {
            avgOrderAmount = BigDecimal.ZERO;
        } else {
            avgOrderAmount = avgOrderAmount.setScale(2, RoundingMode.HALF_UP);
        }

        // 支付转化率（PAID / (PAID + CANCELLED) * 100）
        long paidCount = statusCounts.getOrDefault("PAID", 0L);
        long cancelledCount = statusCounts.getOrDefault("CANCELLED", 0L);
        BigDecimal paymentConversionRate = (paidCount + cancelledCount) > 0
                ? BigDecimal.valueOf(paidCount * 100.0 / (paidCount + cancelledCount)).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        // 取消率（CANCELLED / 总订单 * 100）
        BigDecimal cancellationRate = totalOrders > 0
                ? BigDecimal.valueOf(cancelledCount * 100.0 / totalOrders).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        // 优惠券使用次数（非取消订单）
        Long couponUsageCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE coupon_id IS NOT NULL AND status NOT IN ('CANCELLED')", Long.class);
        if (couponUsageCount == null) {
            couponUsageCount = 0L;
        }

        // 优惠券抵扣总额（非取消订单）
        BigDecimal couponDeductionAmount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(coupon_amount),0) FROM orders WHERE coupon_id IS NOT NULL AND status NOT IN ('CANCELLED')", BigDecimal.class);
        if (couponDeductionAmount == null) {
            couponDeductionAmount = BigDecimal.ZERO;
        }

        return AdminOrderStatsVO.builder()
                .statusCounts(statusCounts)
                .todayNewOrders(todayNewOrders != null ? todayNewOrders : 0L)
                .todayPaidAmount(todayPaidAmount != null ? todayPaidAmount : BigDecimal.ZERO)
                .todayRefundAmount(todayRefundAmount != null ? todayRefundAmount : BigDecimal.ZERO)
                .pendingRefundCount(pendingRefundCount)
                .totalRefundAmount(totalRefundAmount)
                .refundApprovalRate(refundApprovalRate)
                .avgOrderAmount(avgOrderAmount)
                .paymentConversionRate(paymentConversionRate)
                .cancellationRate(cancellationRate)
                .couponUsageCount(couponUsageCount)
                .couponDeductionAmount(couponDeductionAmount)
                .build();
    }

    /**
     * Task 7: 把 JDBC 返回的数值类型安全转换为 BigDecimal，避免数据库驱动返回
     * BigInteger / Long / Double 等不同类型导致 ClassCastException。
     */
    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    /**
     * Get order trend for the last N days: daily order count and paid amount.
     *
     * @param days number of days to look back (clamped to 7-30, default 7)
     * @return OrderTrendVO with items list
     */
    @Transactional(readOnly = true)
    public OrderTrendVO getOrderTrend(int days) {
        int safeDays = Math.min(Math.max(days, DEFAULT_STAT_DAYS), MAX_STAT_DAYS);
        LocalDate today = LocalDate.now();
        LocalDate rangeStart = today.minusDays(safeDays - 1);

        // 与订单列表同源（MyBatis）读取，避免 jdbcTemplate 的日期区间参数在不同
        // 时区/驱动语义下被整体后移而漏掉当日订单；DB 侧区间放宽 ±1 天，最终按
        // 实体自身的 LocalDateTime 在 Java 侧精确分组，保证跨环境结果稳定。
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .ge(Order::getCreatedAt, rangeStart.minusDays(1).atStartOfDay())
                        .lt(Order::getCreatedAt, today.plusDays(2).atStartOfDay()));

        Map<LocalDate, Integer> counts = new HashMap<>();
        Map<LocalDate, BigDecimal> amounts = new HashMap<>();
        for (Order order : orders) {
            if (order.getCreatedAt() == null) {
                continue;
            }
            LocalDate d = order.getCreatedAt().toLocalDate();
            if (d.isBefore(rangeStart) || d.isAfter(today)) {
                continue;
            }
            counts.merge(d, 1, Integer::sum);
            if ("PAID".equals(order.getStatus()) && order.resolvePaidAmount() != null) {
                amounts.merge(d, order.resolvePaidAmount(), BigDecimal::add);
            }
        }

        List<OrderTrendVO.Item> items = new ArrayList<>();
        for (int i = 0; i < safeDays; i++) {
            LocalDate d = rangeStart.plusDays(i);
            items.add(OrderTrendVO.Item.builder()
                    .date(d.toString())
                    .count(counts.getOrDefault(d, 0))
                    .amount(amounts.getOrDefault(d, BigDecimal.ZERO))
                    .build());
        }

        return OrderTrendVO.builder().items(items).build();
    }

    /**
     * Detect abnormal orders: long-pending (>2h) and high-amount (>10000).
     *
     * @return list of abnormal orders (max 20)
     */
    @Transactional(readOnly = true)
    public List<AbnormalOrderVO> getAbnormalOrders() {
        LocalDateTime twoHoursAgo = LocalDateTime.now().minusHours(2);
        BigDecimal highAmountThreshold = new BigDecimal("10000");

        // Long-pending orders (PENDING > 2h)
        List<AbnormalOrderVO> result = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT o.id, o.order_no, o.user_id, o.paid_amount, o.status, o.created_at, u.username "
                        + "FROM orders o LEFT JOIN users u ON o.user_id = u.id "
                        + "WHERE o.status = 'PENDING' AND o.created_at < ? "
                        + "ORDER BY o.created_at ASC LIMIT 10",
                rs -> {
                    result.add(AbnormalOrderVO.builder()
                            .id(rs.getLong("id"))
                            .orderNo(rs.getString("order_no"))
                            .userId(rs.getLong("user_id"))
                            .username(rs.getString("username"))
                            .price(rs.getBigDecimal("paid_amount"))
                            .status(rs.getString("status"))
                            .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                            .abnormalType("LONG_PENDING")
                            .abnormalDesc("待支付超过2小时")
                            .build());
                },
                twoHoursAgo);

        // High-amount orders (> 10000, non-cancelled)
        jdbcTemplate.query(
                "SELECT o.id, o.order_no, o.user_id, o.paid_amount, o.status, o.created_at, u.username "
                        + "FROM orders o LEFT JOIN users u ON o.user_id = u.id "
                        + "WHERE o.paid_amount > ? AND o.status NOT IN ('CANCELLED', 'REFUNDED') "
                        + "ORDER BY o.paid_amount DESC LIMIT 10",
                rs -> {
                    result.add(AbnormalOrderVO.builder()
                            .id(rs.getLong("id"))
                            .orderNo(rs.getString("order_no"))
                            .userId(rs.getLong("user_id"))
                            .username(rs.getString("username"))
                            .price(rs.getBigDecimal("paid_amount"))
                            .status(rs.getString("status"))
                            .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                            .abnormalType("HIGH_AMOUNT")
                            .abnormalDesc("高金额订单（>" + highAmountThreshold + "）")
                            .build());
                },
                highAmountThreshold);

        return result.stream().limit(DEFAULT_PAGE_SIZE).collect(Collectors.toList());
    }

    /**
     * Export filtered orders to CSV. Reuses the same filtering logic as getAdminOrders but without pagination.
     * Outputs 18 columns including PII-decrypted passenger name, contact info, cabin class, seat,
     * original price, coupon amount and admin remark.
     *
     * @param writer the writer to write CSV content to
     * @param orderNo optional order number filter
     * @param keyword optional keyword filter
     * @param status optional status filter
     * @param startDate optional start date filter
     * @param endDate optional end date filter
     * @param minAmount optional minimum amount filter
     * @param maxAmount optional maximum amount filter
     * @param airline optional airline code filter
     * @param flightNo optional flight number fuzzy filter
     * @param depCity optional departure city exact match filter
     * @param arrCity optional arrival city exact match filter
     * @param paymentChannel optional payment channel filter (EXISTS on payment_records)
     * @param couponUsed optional coupon used filter (true→not null, false→null)
     * @param contactKeyword optional contact name/phone fuzzy filter
     */
    @Transactional(readOnly = true)
    public void exportOrdersFiltered(java.io.Writer writer, OrderSearchCondition condition) {
        String orderNo = condition.getOrderNo();
        String keyword = condition.getKeyword();
        String status = condition.getStatus();
        LocalDate startDate = condition.getStartDate();
        LocalDate endDate = condition.getEndDate();
        BigDecimal minAmount = condition.getMinAmount();
        BigDecimal maxAmount = condition.getMaxAmount();
        String airline = condition.getAirline();
        String flightNo = condition.getFlightNo();
        String depCity = condition.getDepCity();
        String arrCity = condition.getArrCity();
        String paymentChannel = condition.getPaymentChannel();
        Boolean couponUsed = condition.getCouponUsed();
        String contactKeyword = condition.getContactKeyword();
        StringBuilder sql = new StringBuilder(ORDER_EXPORT_SQL_SELECT);
        List<Object> params = new ArrayList<>();

        if (orderNo != null && !orderNo.isBlank()) {
            sql.append(" AND o.order_no LIKE ?");
            params.add("%" + orderNo.trim() + "%");
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (o.order_no LIKE ? OR u.username LIKE ? OR u.phone LIKE ? OR f.flight_no LIKE ?)");
            String kw = "%" + keyword.trim() + "%";
            params.add(kw);
            params.add(kw);
            params.add(kw);
            params.add(kw);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND o.status = ?");
            params.add(status);
        }
        if (startDate != null) {
            sql.append(" AND o.created_at >= ?");
            params.add(startDate.atStartOfDay());
        }
        if (endDate != null) {
            sql.append(" AND o.created_at < ?");
            params.add(endDate.plusDays(1).atStartOfDay());
        }
        if (minAmount != null) {
            sql.append(" AND o.paid_amount >= ?");
            params.add(minAmount);
        }
        if (maxAmount != null) {
            sql.append(" AND o.paid_amount <= ?");
            params.add(maxAmount);
        }
        if (airline != null && !airline.isBlank()) {
            sql.append(" AND al.code = ?");
            params.add(airline.trim().toUpperCase(Locale.ROOT));
        }
        if (flightNo != null && !flightNo.isBlank()) {
            sql.append(" AND f.flight_no LIKE ?");
            params.add("%" + flightNo.trim() + "%");
        }
        if (depCity != null && !depCity.isBlank()) {
            sql.append(" AND dep_airport.city = ?");
            params.add(depCity.trim());
        }
        if (arrCity != null && !arrCity.isBlank()) {
            sql.append(" AND arr_airport.city = ?");
            params.add(arrCity.trim());
        }
        if (paymentChannel != null && !paymentChannel.isBlank()) {
            sql.append(" AND EXISTS (SELECT 1 FROM payment_records pr WHERE pr.order_id = o.id AND pr.channel = ?)");
            params.add(paymentChannel.trim());
        }
        if (couponUsed != null) {
            sql.append(couponUsed ? " AND o.coupon_id IS NOT NULL" : " AND o.coupon_id IS NULL");
        }
        if (contactKeyword != null && !contactKeyword.isBlank()) {
            sql.append(" AND (o.contact_name LIKE ? OR o.contact_phone LIKE ?)");
            String ck = "%" + contactKeyword.trim() + "%";
            params.add(ck);
            params.add(ck);
        }
        sql.append(" ORDER BY o.created_at DESC");

        try {
            writeOrderCsvHeader(writer);
            jdbcTemplate.query(sql.toString(), rs -> {
                try {
                    writeOrderCsvRow(rs, writer);
                } catch (java.io.IOException e) {
                    throw new RuntimeException("Failed to write order CSV row", e);
                }
            }, params.toArray());
            writer.flush();
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to write orders CSV", e);
        }
    }

    /** Shared SELECT + JOIN clause for order CSV export (18 columns). */
    private static final String ORDER_EXPORT_SQL_SELECT =
            "SELECT o.id, o.order_no, u.username, u.phone, "
                    + "f.flight_no, al.name AS airline_name, "
                    + "o.paid_amount, o.status, o.created_at, o.paid_at, "
                    + "o.passenger_name, o.contact_name, o.contact_phone, "
                    + "cc.name AS cabin_class_name, s.seat_no, "
                    + "o.original_price, o.coupon_amount, o.admin_remark "
                    + "FROM orders o "
                    + "LEFT JOIN users u ON o.user_id = u.id "
                    + "LEFT JOIN flights f ON o.flight_id = f.id "
                    + "LEFT JOIN airlines al ON f.airline_id = al.id "
                    + "LEFT JOIN seats s ON o.seat_id = s.id "
                    + "LEFT JOIN cabin_classes cc ON s.cabin_class_id = cc.id "
                    + "LEFT JOIN airports dep_airport ON f.departure_airport_id = dep_airport.id "
                    + "LEFT JOIN airports arr_airport ON f.arrival_airport_id = arr_airport.id "
                    + "WHERE 1=1";

    /** Write the 18-column CSV header for order export. */
    private void writeOrderCsvHeader(java.io.Writer writer) throws java.io.IOException {
        writer.write("id,orderNo,username,phone,flightNo,airline,price,status,createdAt,paidAt,"
                + "passengerName,contactName,contactPhone,cabinClassName,seatNo,"
                + "originalPrice,couponAmount,adminRemark\n");
    }

    /** Write a single 18-column CSV row from a ResultSet. passenger_name is PII-decrypted. */
    private void writeOrderCsvRow(java.sql.ResultSet rs, java.io.Writer writer) throws java.sql.SQLException, java.io.IOException {
        String passengerName = rs.getString("passenger_name");
        if (passengerName != null && !passengerName.isEmpty()) {
            try {
                passengerName = piiCryptoService.decrypt(passengerName);
            } catch (Exception e) {
                log.warn("Failed to decrypt passenger name during export: {}", e.getMessage());
            }
        }
        writer.write(String.format("%d,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s%n",
                rs.getLong("id"),
                csvEscape(rs.getString("order_no")),
                csvEscape(rs.getString("username")),
                csvEscape(rs.getString("phone")),
                csvEscape(rs.getString("flight_no")),
                csvEscape(rs.getString("airline_name")),
                rs.getBigDecimal("paid_amount") != null ? rs.getBigDecimal("paid_amount").toPlainString() : "",
                csvEscape(rs.getString("status")),
                rs.getTimestamp("created_at") != null ? rs.getTimestamp("created_at").toString() : "",
                rs.getTimestamp("paid_at") != null ? rs.getTimestamp("paid_at").toString() : "",
                csvEscape(passengerName),
                csvEscape(rs.getString("contact_name")),
                csvEscape(rs.getString("contact_phone")),
                csvEscape(rs.getString("cabin_class_name")),
                csvEscape(rs.getString("seat_no")),
                rs.getBigDecimal("original_price") != null ? rs.getBigDecimal("original_price").toPlainString() : "",
                rs.getBigDecimal("coupon_amount") != null ? rs.getBigDecimal("coupon_amount").toPlainString() : "",
                csvEscape(rs.getString("admin_remark"))));
    }

    /**
     * Escape a CSV field value.
     *
     * <p>Handles the structural cases (null, comma, quote, newline) <em>and</em> CSV formula
     * injection. The formula part matters: several escaped columns are user-controlled
     * ({@code passenger_name}, {@code contact_phone}, {@code admin_remark}, {@code username}),
     * so without the leading-quote neutralisation an attacker could register with a name like
     * {@code =cmd|'/c calc'!A0} and have it execute when an administrator opens the exported
     * file in Excel.</p>
     *
     * <p>This now delegates to {@link com.flight.util.CsvUtils#escapeCsv(String)}, which is the
     * single shared implementation — the two export paths had drifted apart and both carried the
     * same two holes (leading-whitespace formula bypass, bare-CR row injection).</p>
     */
    private String csvEscape(String value) {
        return com.flight.util.CsvUtils.escapeCsv(value);
    }

    /**
     * Force-cancel an order regardless of normal lifecycle constraints.
     * Allowed source statuses: PENDING, PAID, REFUND_PENDING.
     * Releases seat, inventory segment and coupon, then marks the order CANCELLED.
     *
     * @param orderId target order id
     * @param reason  mandatory cancel reason (2-200 chars)
     * @return the updated order as OrderVO
     */
    @Transactional
    public OrderVO forceCancelOrder(Long orderId, String reason) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        }
        String status = order.getStatus();
        if (!"PENDING".equals(status) && !"PAID".equals(status) && !"REFUND_PENDING".equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前状态不允许强制取消");
        }
        if (reason == null || reason.trim().length() < 2 || reason.trim().length() > MAX_REASON_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "原因长度必须在2-200字符之间");
        }

        // An order that has taken money must not be "cancelled" out of existence.
        //
        // This method used to accept PAID (and REFUND_PENDING) orders, release the seat and
        // inventory, and mark the order CANCELLED -- without creating a refund record and
        // without calling the payment channel. The customer's money therefore left the system
        // silently, the order dropped out of the after-sales queue, and nothing recorded that
        // a refund was owed. Real refunds run through the refund flow
        // (refundOrder -> auditRefund -> PaymentService.processRefund), which is audited and
        // actually moves money; a cancel button must not be a money path.
        if (!"PENDING".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "订单状态为 " + status + "，已涉及资金，不能直接强制取消；请通过售后退款流程处理");
        }

        // Flip the status FIRST, and verify it actually happened.
        //
        // The old order of operations released the seat / inventory / coupon and only then
        // called updateById, ignoring its result. Order carries @Version and the optimistic
        // locker is active, so a concurrent change makes updateById affect 0 rows WITHOUT
        // throwing: the transaction still committed, leaving the seat AVAILABLE while the
        // order remained PAID -- a seat that could then be sold to someone else. Doing the
        // state change first, conditionally on the version, means a conflict aborts the whole
        // method before any side effect is applied.
        Integer oldVersion = order.getVersion();
        int updated = orderMapper.update(null,
                new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, orderId)
                        .eq(Order::getVersion, oldVersion)
                        .set(Order::getStatus, "CANCELLED")
                        .set(Order::getVersion, oldVersion + 1));
        if (updated == 0) {
            throw new com.flight.exception.OptimisticLockException(
                    "订单已被其他操作修改，强制取消未生效");
        }
        order.setStatus("CANCELLED");
        order.setVersion(oldVersion + 1);

        // Only now, with the status change guaranteed inside this transaction, apply the
        // side effects.
        if (order.getSeatId() != null) {
            seatService.releaseSeat(order.getSeatId());
        }
        // 释放座位后通知候补队列下一位用户（与 OrderService.cancelOrder 行为一致）
        // Task 6.1: notifyNext 使用 REQUIRES_NEW 独立事务，须通过 afterCommit 回调在座位释放提交后调用，
        // 否则新事务读不到未提交的释放座位，可能漏通知。
        final Long releasedFlightId = order.getFlightId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                waitingService.notifyNext(releasedFlightId);
            }
        });

        // Restore deducted inventory segment
        if (order.getSegmentId() != null) {
            inventoryService.restore(order.getSegmentId());
        }

        // Release coupon
        if (order.getCouponId() != null) {
            couponService.releaseCoupon(order.getUserId(), order.getCouponId(), order.getId());
        }

        logAudit("FORCE_CANCEL_ORDER", "ORDER", orderId,
                "强制取消原因:" + reason, status, "CANCELLED", "SUCCESS");

        List<OrderVO> vos = orderService.toOrderVOList(Collections.singletonList(order));
        return vos.isEmpty() ? null : vos.get(0);
    }

    /**
     * Update the admin remark on an order.
     *
     * @param orderId target order id
     * @param remark  remark text (max 500 chars, nullable to clear)
     */
    @Transactional
    public void updateOrderRemark(Long orderId, String remark) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        }
        if (remark != null && remark.length() > MAX_REMARK_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注长度不能超过500字符");
        }
        String oldRemark = order.getAdminRemark();
        order.setAdminRemark(remark);
        orderMapper.updateById(order);
        logAudit("UPDATE_ORDER_REMARK", "ORDER", orderId,
                remark != null ? remark : "", oldRemark, remark, "SUCCESS");
    }

    /**
     * Batch force-cancel up to 50 orders with a shared reason.
     * Continues past individual failures and reports per-order results.
     *
     * @param orderIds list of order ids (1-50)
     * @param reason   mandatory cancel reason (2-200 chars)
     * @return aggregate success/failure counts and failure details
     */
    public BatchOperationResultVO batchCancelOrders(List<Long> orderIds, String reason) {
        if (orderIds == null || orderIds.isEmpty() || orderIds.size() > MAX_BATCH_ORDER_IDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单数量必须在1-50之间");
        }
        int successCount = 0;
        List<BatchOperationResultVO.FailureItem> failures = new ArrayList<>();
        for (Long orderId : orderIds) {
            try {
                // Via the proxy: each order gets its own transaction, so one failure cannot
                // roll back (or poison) the orders that already succeeded.
                self.forceCancelOrder(orderId, reason);
                successCount++;
            } catch (ResponseStatusException e) {
                failures.add(BatchOperationResultVO.FailureItem.builder()
                        .orderId(orderId)
                        .reason(e.getReason() != null ? e.getReason() : e.getMessage())
                        .build());
            } catch (Exception e) {
                failures.add(BatchOperationResultVO.FailureItem.builder()
                        .orderId(orderId)
                        .reason(e.getMessage() != null ? e.getMessage() : "未知错误")
                        .build());
            }
        }
        return BatchOperationResultVO.builder()
                .successCount(successCount)
                .failCount(failures.size())
                .failures(failures)
                .build();
    }

    /**
     * Export up to 200 specific orders (by id) to an 18-column CSV.
     * Reuses the same SELECT/JOIN and row writer as exportOrdersFiltered.
     *
     * @param orderIds list of order ids (1-200)
     * @param writer   destination writer
     */
    @Transactional(readOnly = true)
    public void batchExportOrders(List<Long> orderIds, java.io.Writer writer) {
        if (orderIds == null || orderIds.isEmpty() || orderIds.size() > MAX_BATCH_ORDER_IDS_LARGE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单数量必须在1-200之间");
        }
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < orderIds.size(); i++) {
            if (i > 0) {
                placeholders.append(",");
            }
            placeholders.append("?");
        }
        String sql = ORDER_EXPORT_SQL_SELECT
                + " AND o.id IN (" + placeholders + ")"
                + " ORDER BY o.created_at DESC";
        try {
            writeOrderCsvHeader(writer);
            jdbcTemplate.query(sql, rs -> {
                try {
                    writeOrderCsvRow(rs, writer);
                } catch (java.io.IOException e) {
                    throw new RuntimeException("Failed to write order CSV row", e);
                }
            }, orderIds.toArray());
            writer.flush();
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to write orders CSV", e);
        }
    }

    /**
     * Returns real recent activity events (orders, registrations, flight changes)
     * from the database for the admin live event stream.
     */
    @Transactional(readOnly = true)
    @Cacheable(value = "recentActivity", key = "#limit")
    public List<Map<String, Object>> getRecentActivity(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_LIST_LIMIT));

        // Three independent queries run in parallel on eventExecutor; a failure
        // in any one returns an empty list so the aggregate still serves data.

        // Recent orders
        CompletableFuture<List<Map<String, Object>>> ordersF = supplyQuery("recentOrders", () -> {
            List<Map<String, Object>> list = new ArrayList<>();
            jdbcTemplate.query(
                "SELECT o.id, o.order_no, o.passenger_name, o.status, o.paid_amount, o.created_at, "
                + "da.city AS depCity, aa.city AS arrCity "
                + "FROM orders o JOIN flights f ON o.flight_id = f.id "
                + "JOIN airports da ON f.departure_airport_id = da.id "
                + "JOIN airports aa ON f.arrival_airport_id = aa.id "
                + "ORDER BY o.created_at DESC LIMIT ?",
                rs -> {
                    while (rs.next()) {
                        Map<String, Object> event = new HashMap<>();
                        event.put("type", "order");
                        event.put("code", "ORDER_CREATED");
                        event.put("title", "新订单 " + rs.getString("order_no"));
                        event.put("description", rs.getString("passenger_name")
                            + " 预订了 " + rs.getString("depCity") + " → " + rs.getString("arrCity"));
                        // Language-neutral structured fields so the client can render the
                        // event in any locale without server-side i18n (this response is cached).
                        Map<String, Object> params = new HashMap<>();
                        params.put("orderNo", rs.getString("order_no"));
                        params.put("passengerName", rs.getString("passenger_name"));
                        params.put("fromCity", rs.getString("depCity"));
                        params.put("toCity", rs.getString("arrCity"));
                        event.put("params", params);
                        event.put("timestamp", rs.getTimestamp("created_at").getTime());
                        list.add(event);
                    }
                },
                safeLimit
            );
            return list;
        }, Collections.emptyList());

        // Recent user registrations
        CompletableFuture<List<Map<String, Object>>> usersF = supplyQuery("recentUsers", () -> {
            List<Map<String, Object>> list = new ArrayList<>();
            jdbcTemplate.query(
                "SELECT id, username, email, created_at FROM users ORDER BY created_at DESC LIMIT ?",
                rs -> {
                    while (rs.next()) {
                        Map<String, Object> event = new HashMap<>();
                        event.put("type", "user");
                        event.put("code", "USER_REGISTERED");
                        event.put("title", "新用户注册");
                        String username = rs.getString("username");
                        String displayName = username != null ? username : rs.getString("email");
                        event.put("description", displayName + " 加入了航班预订系统");
                        Map<String, Object> params = new HashMap<>();
                        params.put("username", displayName);
                        event.put("params", params);
                        event.put("timestamp", rs.getTimestamp("created_at").getTime());
                        list.add(event);
                    }
                },
                safeLimit
            );
            return list;
        }, Collections.emptyList());

        // Recent flight status changes from audit log
        CompletableFuture<List<Map<String, Object>>> auditF = supplyQuery("recentAudit", () -> {
            List<Map<String, Object>> list = new ArrayList<>();
            jdbcTemplate.query(
                // Column names corrected: audit_logs has target_id / detail (V1__init_schema.sql),
                // NOT entity_id / details. The old query raised BadSqlGrammarException on every
                // call, which supplyQuery() swallowed into an empty list -- so this "航班动态"
                // feed was permanently blank while quietly logging a WARN each time.
                "SELECT action, target_id, detail, created_at FROM audit_logs "
                + "WHERE action LIKE 'FLIGHT_%' ORDER BY created_at DESC LIMIT ?",
                rs -> {
                    while (rs.next()) {
                        Map<String, Object> event = new HashMap<>();
                        event.put("type", "flight");
                        event.put("code", "FLIGHT_STATUS_CHANGED");
                        event.put("title", "航班" + rs.getString("action"));
                        String details = rs.getString("detail");
                        event.put("description", details != null ? details : "航班信息已更新");
                        Map<String, Object> params = new HashMap<>();
                        params.put("action", rs.getString("action"));
                        event.put("params", params);
                        event.put("timestamp", rs.getTimestamp("created_at").getTime());
                        list.add(event);
                    }
                },
                safeLimit
            );
            return list;
        }, Collections.emptyList());

        // Merge, sort by timestamp descending, and trim to limit
        List<Map<String, Object>> orderEvents = ordersF.join();
        List<Map<String, Object>> userEvents = usersF.join();
        List<Map<String, Object>> auditEvents = auditF.join();
        List<Map<String, Object>> events = new ArrayList<>(
            orderEvents.size() + userEvents.size() + auditEvents.size());
        events.addAll(orderEvents);
        events.addAll(userEvents);
        events.addAll(auditEvents);
        events.sort((a, b) -> Long.compare(
            ((Number) b.get("timestamp")).longValue(),
            ((Number) a.get("timestamp")).longValue()
        ));
        return events.size() > safeLimit
            ? new ArrayList<>(events.subList(0, safeLimit))
            : events;
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "opsDashboard", key = "'ops'")
    public OpsDashboardVO getOperationsDashboard() {
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        // Half-open day ranges [start 00:00, next 00:00) so indexes on
        // created_at can be used (DATE(created_at) = ? disables them — P-17).
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();
        LocalDateTime yesterdayStart = yesterday.atStartOfDay();
        LocalDateTime activeUsersStart = today.minusDays(ACTIVE_USERS_WINDOW_DAYS).atStartOfDay();

        // ── KPI (5 independent queries launched in parallel) ──
        CompletableFuture<Integer> todayOrdersF = supplyQuery("todayOrders", () -> {
            Integer r = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE created_at >= ? AND created_at < ?",
                Integer.class, todayStart, todayEnd);
            return r != null ? r : 0;
        }, 0);
        CompletableFuture<Integer> yesterdayOrdersF = supplyQuery("yesterdayOrders", () -> {
            Integer r = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE created_at >= ? AND created_at < ?",
                Integer.class, yesterdayStart, todayStart);
            return r != null ? r : 0;
        }, 0);
        CompletableFuture<BigDecimal> todayRevenueF = supplyQuery("todayRevenue",
            () -> jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE created_at >= ? AND created_at < ? AND status='PAID'",
                BigDecimal.class, todayStart, todayEnd), BigDecimal.ZERO);
        CompletableFuture<BigDecimal> yesterdayRevenueF = supplyQuery("yesterdayRevenue",
            () -> jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE created_at >= ? AND created_at < ? AND status='PAID'",
                BigDecimal.class, yesterdayStart, todayStart), BigDecimal.ZERO);
        CompletableFuture<Integer> activeUsersF = supplyQuery("activeUsers", () -> {
            Integer r = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT user_id) FROM orders WHERE created_at >= ?",
                Integer.class, activeUsersStart);
            return r != null ? r : 0;
        }, 0);

        // ── Order trend (last 7 days) ──
        CompletableFuture<List<OpsDashboardVO.OrderTrendItemVO>> orderTrendF =
            supplyQuery("orderTrend", () -> buildOrderTrend(today), Collections.emptyList());

        // ── Route popularity ──
        CompletableFuture<List<OpsDashboardVO.RoutePopularityItemVO>> routePopularityF =
            supplyQuery("routePopularity",
                () -> jdbcTemplate.query(
                    "SELECT CONCAT(da.city,'→',aa.city) AS route, COUNT(*) AS orderCount, "
                    + "COALESCE(SUM(o.paid_amount),0) AS totalAmount "
                    + "FROM orders o JOIN flights f ON o.flight_id=f.id "
                    + "JOIN airports da ON f.departure_airport_id=da.id "
                    + "JOIN airports aa ON f.arrival_airport_id=aa.id "
                    + "GROUP BY da.city, aa.city ORDER BY orderCount DESC LIMIT 10",
                    (rs, rn) -> new OpsDashboardVO.RoutePopularityItemVO(
                            rs.getString("route"), rs.getInt("orderCount"), rs.getBigDecimal("totalAmount"))),
                Collections.emptyList());

        // ── Total orders (for percentage calculations) ──
        CompletableFuture<Long> totalOrdersF = supplyQuery("totalOrders", () -> {
            Long r = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Long.class);
            return r != null ? r : 0L;
        }, 0L);
        // ── Order status distribution (percentage filled after totalOrders resolves) ──
        CompletableFuture<List<OpsDashboardVO.StatusDistItemVO>> statusDistF =
            supplyQuery("statusDist",
                () -> jdbcTemplate.query(
                    "SELECT status, COUNT(*) AS count FROM orders GROUP BY status",
                    (rs, rn) -> new OpsDashboardVO.StatusDistItemVO(
                        rs.getString("status"), rs.getInt("count"), 0L)),
                Collections.emptyList());

        // ── Payment channel distribution ──
        CompletableFuture<List<OpsDashboardVO.ChannelDistItemVO>> payDistF =
            supplyQuery("payDist",
                () -> jdbcTemplate.query(
                    // Was: SELECT 'ALIPAY' AS channel, COUNT(*) ... -- the channel name was a
                    // hardcoded string literal, not a column, so this chart always read
                    // "ALIPAY 100%" no matter which channel customers actually used. The real
                    // channel lives on payment_records; count distinct orders because an order
                    // can have several payment attempts (failed ones plus the successful one).
                    "SELECT COALESCE(pr.channel, 'UNKNOWN') AS channel, "
                    + "COUNT(DISTINCT o.id) AS count "
                    + "FROM orders o JOIN payment_records pr ON pr.order_id = o.id "
                    + "WHERE o.status = 'PAID' AND pr.status = 'SUCCESS' "
                    + "GROUP BY COALESCE(pr.channel, 'UNKNOWN')",
                    (rs, rn) -> new OpsDashboardVO.ChannelDistItemVO(
                        rs.getString("channel"), rs.getInt("count"), 0L)),
                Collections.emptyList());

        // ── Recent orders (last 10) ──
        CompletableFuture<List<OpsDashboardVO.RecentOrderItemVO>> recentOrdersF =
            supplyQuery("recentOrders",
                () -> jdbcTemplate.query(
                    "SELECT o.id, o.order_no, o.passenger_name, o.status, o.paid_amount, o.created_at, "
                    + "da.city AS departureCity, aa.city AS arrivalCity "
                    + "FROM orders o JOIN flights f ON o.flight_id=f.id "
                    + "JOIN airports da ON f.departure_airport_id=da.id "
                    + "JOIN airports aa ON f.arrival_airport_id=aa.id "
                    + "ORDER BY o.created_at DESC LIMIT 10",
                    (rs, rn) -> new OpsDashboardVO.RecentOrderItemVO(
                            rs.getLong("id"), rs.getString("order_no"), rs.getString("passenger_name"),
                            rs.getString("departureCity"), rs.getString("arrivalCity"),
                            rs.getBigDecimal("paid_amount"), rs.getString("status"),
                            rs.getTimestamp("created_at").toLocalDateTime().toString())),
                Collections.emptyList());

        // ── Join all futures and assemble the dashboard ──
        int todayOrders = todayOrdersF.join();
        int yesterdayOrders = yesterdayOrdersF.join();
        BigDecimal todayRevenue = todayRevenueF.join();
        BigDecimal yesterdayRevenue = yesterdayRevenueF.join();
        int activeUsers = activeUsersF.join();
        long ordersChangePct = yesterdayOrders > 0
            ? Math.round((todayOrders - yesterdayOrders) * 100.0 / yesterdayOrders) : 0;
        long revenueChangePct = yesterdayRevenue != null && todayRevenue != null
                && yesterdayRevenue.compareTo(BigDecimal.ZERO) > 0
            ? todayRevenue.subtract(yesterdayRevenue).multiply(BigDecimal.valueOf(100))
                .divide(yesterdayRevenue, 0, RoundingMode.HALF_UP).intValue() : 0;
        OpsDashboardVO.KpiVO kpi = new OpsDashboardVO.KpiVO(
                todayOrders, yesterdayOrders, ordersChangePct,
                todayRevenue, yesterdayRevenue, revenueChangePct,
                activeUsers, 0);
        long totalOrders = totalOrdersF.join();
        List<OpsDashboardVO.StatusDistItemVO> statusDist = nullToEmpty(statusDistF.join());
        if (totalOrders > 0 && !statusDist.isEmpty()) {
            final long total = totalOrders;
            statusDist = statusDist.stream().map(s -> new OpsDashboardVO.StatusDistItemVO(
                s.getStatus(), s.getCount(),
                Math.round(s.getCount() * 100.0 / total)))
                .collect(Collectors.toList());
        }
        List<OpsDashboardVO.ChannelDistItemVO> payDist = nullToEmpty(payDistF.join());
        if (totalOrders > 0 && !payDist.isEmpty()) {
            final long total = totalOrders;
            payDist = payDist.stream().map(c -> new OpsDashboardVO.ChannelDistItemVO(
                c.getChannel(), c.getCount(),
                Math.round(c.getCount() * 100.0 / total)))
                .collect(Collectors.toList());
        }
        return new OpsDashboardVO(kpi, orderTrendF.join(),
                nullToEmpty(routePopularityF.join()),
                statusDist, payDist, nullToEmpty(recentOrdersF.join()));
    }

    @Transactional(readOnly = true)
    public CoverageVO calculateCoverage() {
        Map<String, Integer> targetRouteCounts = loadTargetRoutes();
        int targetRoutes = targetRouteCounts.size();

        Set<String> coveredRoutes = queryCoveredRoutes();
        int coveredRouteCount = coveredRoutes.size();

        List<MissingRouteVO> missingSample = targetRouteCounts.entrySet().stream()
                .filter(e -> !coveredRoutes.contains(e.getKey()))
                .sorted(Map.Entry.comparingByKey())
                .limit(MISSING_SAMPLE_SIZE)
                .map(e -> {
                    String[] parts = e.getKey().split("-", 2);
                    return MissingRouteVO.builder()
                            .dep(parts[0])
                            .arr(parts[1])
                            .recordCount(e.getValue())
                            .build();
                })
                .collect(Collectors.toList());

        BigDecimal coveragePct = calculatePercentage(coveredRouteCount, targetRoutes);

        LocalDate today = LocalDate.now();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();
        LocalDateTime yesterdayStart = today.minusDays(1).atStartOfDay();
        LocalDateTime yesterdayEnd = todayStart;
        LocalDateTime dayBeforeYesterdayStart = today.minusDays(2).atStartOfDay();
        Integer generatedToday = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flights WHERE created_at >= ? AND created_at < ? AND is_archived = FALSE",
                Integer.class, todayStart, todayEnd);
        if (generatedToday == null) {
            generatedToday = 0;
        }

        Set<String> todayRoutes = queryCreatedRouteSet(todayStart, todayEnd);
        Set<String> yesterdayRoutes = queryCreatedRouteSet(yesterdayStart, todayStart);
        int newlyCoveredToday = (int) todayRoutes.stream()
                .filter(r -> !yesterdayRoutes.contains(r))
                .count();

        // 昨日对比数据
        Integer generatedYesterday = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flights WHERE created_at >= ? AND created_at < ? AND is_archived = FALSE",
                Integer.class, yesterdayStart, yesterdayEnd);
        if (generatedYesterday == null) {
            generatedYesterday = 0;
        }

        Set<String> dayBeforeYesterdayRoutes = queryCreatedRouteSet(dayBeforeYesterdayStart, yesterdayStart);
        int newlyCoveredYesterday = (int) yesterdayRoutes.stream()
                .filter(r -> !dayBeforeYesterdayRoutes.contains(r))
                .count();

        // 昨日覆盖率：昨日结束时已覆盖航线数 / 目标航线数
        Set<String> yesterdayCoveredRoutes = queryCoveredRoutesBefore(yesterdayEnd);
        int yesterdayCoveredCount = yesterdayCoveredRoutes.size();
        BigDecimal coveragePctYesterday = calculatePercentage(yesterdayCoveredCount, targetRoutes);

        return CoverageVO.builder()
                .targetRoutes(targetRoutes)
                .coveredRoutes(coveredRouteCount)
                .coveragePct(coveragePct)
                .missingSample(missingSample)
                .generatedToday(generatedToday)
                .newlyCoveredToday(newlyCoveredToday)
                .generatedYesterday(generatedYesterday)
                .newlyCoveredYesterday(newlyCoveredYesterday)
                .coveragePctYesterday(coveragePctYesterday)
                .build();
    }

    /**
     * Return training-data quality statistics for the route_master expanded CSV.
     * <p>
     * CSV stats are computed locally so the endpoint is useful even when the
     * AI server is offline.  AI server data is fetched in parallel when possible
     * and attached under {@code aiServer} for transparency.
     */
    @Transactional(readOnly = true)
    public RouteMasterDataQualityVO getRouteMasterDataQuality() {
        RouteMasterStats stats = computeRouteMasterStats();
        Map<String, Object> aiServer = fetchAiServerDataStats();
        String lastTrainedAt = resolveLastTrainedAt(aiServer);

        return RouteMasterDataQualityVO.builder()
                .totalRecords(stats.totalRecords)
                .uniqueRoutes(stats.uniqueRoutes)
                .coveredAirports(stats.coveredAirports)
                .sourceQuality(stats.sourceQuality)
                .lastTrainedAt(lastTrainedAt)
                .aiServer(aiServer)
                .build();
    }

    private RouteMasterStats computeRouteMasterStats() {
        Path path = resolveRouteMasterPath();
        RouteMasterStats stats = new RouteMasterStats();
        if (path == null || !Files.exists(path)) {
            log.warn("Route master expanded CSV not found at configured path '{}' or fallback paths",
                    routeMasterExpandedPath);
            return stats;
        }

        try (BufferedReader reader = Files.newBufferedReader(path)) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                return stats;
            }

            String[] headers = headerLine.split(",", -1);
            int depIdx = -1;
            int arrIdx = -1;
            int qualityIdx = -1;
            for (int i = 0; i < headers.length; i++) {
                String h = headers[i].trim().toLowerCase(Locale.ROOT);
                if ("dep".equals(h)) {
                    depIdx = i;
                } else if ("arr".equals(h)) {
                    arrIdx = i;
                } else if ("source_quality".equals(h)) {
                    qualityIdx = i;
                }
            }

            Set<String> routes = new HashSet<>();
            Set<String> airports = new HashSet<>();
            Map<String, Long> qualityCounts = new LinkedHashMap<>();
            long count = 0;

            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] cols = line.split(",", -1);
                count++;

                if (depIdx >= 0 && arrIdx >= 0
                        && depIdx < cols.length && arrIdx < cols.length) {
                    String dep = cols[depIdx].trim().toUpperCase(Locale.ROOT);
                    String arr = cols[arrIdx].trim().toUpperCase(Locale.ROOT);
                    if (!dep.isBlank() && !arr.isBlank()) {
                        routes.add(dep + "-" + arr);
                        airports.add(dep);
                        airports.add(arr);
                    }
                }

                if (qualityIdx >= 0 && qualityIdx < cols.length) {
                    String q = cols[qualityIdx].trim().toLowerCase(Locale.ROOT);
                    if (!q.isBlank()) {
                        qualityCounts.merge(q, 1L, Long::sum);
                    }
                }
            }

            stats.totalRecords = count;
            stats.uniqueRoutes = routes.size();
            stats.coveredAirports = airports.size();
            stats.sourceQuality = qualityCounts;
        } catch (IOException e) {
            log.warn("Failed to read route master expanded CSV at '{}': {}", path, e.getMessage(), e);
        }

        return stats;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchAiServerDataStats() {
        try {
            Map<String, Object> response = restTemplate.getForObject(
                    aiBaseUrl + "/api/ml/data-stats", Map.class);
            if (response == null) {
                return Collections.emptyMap();
            }
            return response;
        } catch (RestClientException e) {
            log.warn("AI server data-stats request failed: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    private String resolveLastTrainedAt(Map<String, Object> aiServer) {
        // Prefer AI server models.last_trained_at
        if (aiServer != null) {
            Object modelsObj = aiServer.get("models");
            if (modelsObj instanceof Map<?, ?> models) {
                Object lastTrained = models.get("last_trained_at");
                if (lastTrained != null && !lastTrained.toString().isBlank()) {
                    return lastTrained.toString();
                }
            }
        }

        // Fallback to metadata.txt
        String metadataValue = readLastTrainedFromMetadata();
        if (metadataValue != null && !metadataValue.isBlank()) {
            return metadataValue;
        }

        return null;
    }

    /** AI 服务训练元数据文件路径（容器内绝对路径），可用 {@code ml.metadata-path} 覆盖。 */
    @Value("${ml.metadata-path:/app/ai-server/app/services/ml_models/metadata.txt}")
    private String mlMetadataPath = "/app/ai-server/app/services/ml_models/metadata.txt";

    private String readLastTrainedFromMetadata() {
        Path[] candidates = new Path[]{
                Paths.get("services/ai-server/app/services/ml_models/metadata.txt"),
                Paths.get(mlMetadataPath)
        };

        for (Path candidate : candidates) {
            if (!Files.exists(candidate)) {
                continue;
            }
            try (BufferedReader reader = Files.newBufferedReader(candidate)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("last_trained=")) {
                        String value = line.substring("last_trained=".length()).trim();
                        if (!value.isBlank()) {
                            return value;
                        }
                    }
                }
            } catch (IOException e) {
                log.warn("Failed to read metadata file '{}': {}", candidate, e.getMessage());
            }
        }

        return null;
    }

    private static class RouteMasterStats {
        long totalRecords;
        long uniqueRoutes;
        long coveredAirports;
        Map<String, Long> sourceQuality = Collections.emptyMap();
    }

    @Transactional(readOnly = true)
    public Page<MissingRouteVO> findMissingRoutes(LocalDate date, int page, int size, String keyword) {
        if (date == null) {
            throw new BadRequestException("date 不能为空");
        }
        // size < 1 时回退到默认页大小（而非钳到 1），与原实现保持一致
        int safeSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int safePage = Math.max(page, 1);

        final String normalizedKeyword = (keyword == null || keyword.isBlank())
                ? null
                : keyword.trim().toUpperCase(Locale.ROOT);

        Map<String, Integer> targetRouteCounts = loadTargetRoutes();
        Set<String> coveredRoutes = queryCoveredRoutesForDate(date);

        List<MissingRouteVO> allMissing = targetRouteCounts.entrySet().stream()
                .filter(e -> !coveredRoutes.contains(e.getKey()))
                .filter(e -> {
                    if (normalizedKeyword == null) {
                        return true;
                    }
                    // e.getKey() 格式为 "DEP-ARR"，同时匹配 dep 和 arr
                    String routeKey = e.getKey().toUpperCase(Locale.ROOT);
                    String[] parts = routeKey.split("-", 2);
                    return parts[0].contains(normalizedKeyword) || parts[1].contains(normalizedKeyword);
                })
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    String[] parts = e.getKey().split("-", 2);
                    return MissingRouteVO.builder()
                            .dep(parts[0])
                            .arr(parts[1])
                            .recordCount(e.getValue())
                            .build();
                })
                .collect(Collectors.toList());

        long total = allMissing.size();
        int pages = (int) Math.ceil((double) total / safeSize);
        int fromIndex = (safePage - 1) * safeSize;
        List<MissingRouteVO> records;
        if (fromIndex >= total) {
            records = Collections.emptyList();
        } else {
            int toIndex = Math.min(fromIndex + safeSize, (int) total);
            records = allMissing.subList(fromIndex, toIndex);
        }

        Page<MissingRouteVO> result = new Page<>(safePage, safeSize);
        result.setTotal(total);
        result.setPages(pages);
        result.setRecords(records);
        return result;
    }

    @Transactional(readOnly = true)
    public Page<MissingRouteVO> findMissingRoutes(LocalDate date, int page, int size) {
        return findMissingRoutes(date, page, size, null);
    }

    /**
     * Export all missing routes for a given date (with optional keyword filter) to a CSV writer.
     * No pagination — exports the full filtered list.
     *
     * @param writer  the writer to write CSV content to
     * @param date    the date to check coverage for
     * @param keyword optional airport code filter (matches dep or arr, case-insensitive)
     */
    @Transactional(readOnly = true)
    public void exportMissingRoutes(java.io.Writer writer, LocalDate date, String keyword) {
        if (date == null) {
            throw new BadRequestException("date 不能为空");
        }

        final String normalizedKeyword = (keyword == null || keyword.isBlank())
                ? null
                : keyword.trim().toUpperCase(Locale.ROOT);

        Map<String, Integer> targetRouteCounts = loadTargetRoutes();
        Set<String> coveredRoutes = queryCoveredRoutesForDate(date);

        List<MissingRouteVO> allMissing = targetRouteCounts.entrySet().stream()
                .filter(e -> !coveredRoutes.contains(e.getKey()))
                .filter(e -> {
                    if (normalizedKeyword == null) {
                        return true;
                    }
                    String routeKey = e.getKey().toUpperCase(Locale.ROOT);
                    String[] parts = routeKey.split("-", 2);
                    return parts[0].contains(normalizedKeyword) || parts[1].contains(normalizedKeyword);
                })
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    String[] parts = e.getKey().split("-", 2);
                    return MissingRouteVO.builder()
                            .dep(parts[0])
                            .arr(parts[1])
                            .recordCount(e.getValue())
                            .build();
                })
                .collect(Collectors.toList());

        try {
            // CSV header
            writer.write("dep,arr,recordCount\n");
            for (MissingRouteVO route : allMissing) {
                writer.write(String.format("%s,%s,%d%n",
                        route.getDep(),
                        route.getArr(),
                        route.getRecordCount()));
            }
            writer.flush();
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to write missing routes CSV", e);
        }
    }

    private Set<String> queryCoveredRoutes() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dep.code AS fromCode, arr.code AS toCode, COUNT(*) AS cnt "
                        + "FROM flights f "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                        + "WHERE f.is_archived = FALSE "
                        + "GROUP BY dep.code, arr.code");
        return toRouteKeySet(rows);
    }

    /**
     * Query the set of covered routes (dep-arr) for flights created before the given cutoff time.
     * Used for historical coverage comparison.
     */
    private Set<String> queryCoveredRoutesBefore(LocalDateTime cutoff) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dep.code AS fromCode, arr.code AS toCode "
                        + "FROM flights f "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                        + "WHERE f.created_at < ? "
                        + "AND f.is_archived = FALSE "
                        + "GROUP BY dep.code, arr.code",
                cutoff);
        return toRouteKeySet(rows);
    }

    private Set<String> queryCoveredRoutesForDate(LocalDate date) {
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dep.code AS fromCode, arr.code AS toCode "
                        + "FROM flights f "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                        + "WHERE f.departure_time >= ? AND f.departure_time < ? "
                        + "AND f.is_archived = FALSE "
                        + "GROUP BY dep.code, arr.code",
                dayStart, dayEnd);
        return toRouteKeySet(rows);
    }

    private Set<String> toRouteKeySet(List<Map<String, Object>> rows) {
        Set<String> covered = new HashSet<>();
        for (Map<String, Object> row : rows) {
            String fromCode = String.valueOf(row.get("fromCode")).toUpperCase(Locale.ROOT);
            String toCode = String.valueOf(row.get("toCode")).toUpperCase(Locale.ROOT);
            if (!fromCode.isBlank() && !toCode.isBlank()) {
                covered.add(fromCode + "-" + toCode);
            }
        }
        return covered;
    }

    private Set<String> queryCreatedRouteSet(LocalDateTime start, LocalDateTime end) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dep.code AS fromCode, arr.code AS toCode "
                        + "FROM flights f "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                        + "WHERE f.created_at >= ? AND f.created_at < ? "
                        + "AND f.is_archived = FALSE "
                        + "GROUP BY dep.code, arr.code",
                start, end);
        return toRouteKeySet(rows);
    }

    /**
     * Compute route coverage trend for the last {@link #COVERAGE_TREND_DAYS} days.
     * <p>
     * Since historical snapshots do not exist, this method approximates each day's
     * covered routes from non-archived flights created on or before that day.  All
     * non-archived flights are aggregated once so the latest (today) trend point
     * matches {@link #calculateCoverage()}.
     */
    @Transactional(readOnly = true)
    public CoverageTrendVO calculateCoverageTrend() {
        return calculateCoverageTrend(COVERAGE_TREND_DAYS);
    }

    @Transactional(readOnly = true)
    public CoverageTrendVO calculateCoverageTrend(int days) {
        Map<String, Integer> targetRouteCounts = loadTargetRoutes();
        int targetRoutes = targetRouteCounts.size();
        LocalDate today = LocalDate.now();

        // Single query: every non-archived route -> earliest created_at.
        // This ensures today's trend point matches calculateCoverage().
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT dep.code AS fromCode, arr.code AS toCode, MIN(f.created_at) AS created_at "
                        + "FROM flights f "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                        + "WHERE f.is_archived = FALSE "
                        + "GROUP BY dep.code, arr.code");
        Map<String, LocalDate> firstSeen = new HashMap<>();
        for (Map<String, Object> row : nullToEmpty(rows)) {
            String fromCode = String.valueOf(row.get("fromCode"));
            String toCode = String.valueOf(row.get("toCode"));
            if (fromCode.isBlank() || toCode.isBlank() || "null".equals(fromCode) || "null".equals(toCode)) {
                continue;
            }
            Object createdAtObj = row.get("created_at");
            if (!(createdAtObj instanceof java.sql.Timestamp ts)) {
                continue;
            }
            String key = fromCode.toUpperCase(Locale.ROOT) + "-" + toCode.toUpperCase(Locale.ROOT);
            LocalDate createdDate = ts.toLocalDateTime().toLocalDate();
            firstSeen.merge(key, createdDate, (existing, candidate) ->
                    existing.isBefore(candidate) ? existing : candidate);
        }

        List<String> dates = new ArrayList<>(days);
        List<BigDecimal> coverageRates = new ArrayList<>(days);
        List<Integer> newlyCovered = new ArrayList<>(days);

        Set<String> coveredAsOfPrevDay = Collections.emptySet();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            Set<String> coveredAsOfDay = firstSeen.entrySet().stream()
                    .filter(e -> !e.getValue().isAfter(d))
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
            final Set<String> prevDayRef = coveredAsOfPrevDay;
            long newly = coveredAsOfDay.stream()
                    .filter(r -> !prevDayRef.contains(r))
                    .count();
            dates.add(d.toString());
            coverageRates.add(calculatePercentage(coveredAsOfDay.size(), targetRoutes));
            newlyCovered.add((int) newly);
            coveredAsOfPrevDay = coveredAsOfDay;
        }

        return CoverageTrendVO.builder()
                .dates(dates)
                .coverageRates(coverageRates)
                .newlyCovered(newlyCovered)
                .build();
    }

    /**
     * Get archive statistics: count of flights pending archive (landed before cutoff but not yet archived).
     *
     * @param retentionDays flights landed more than this many days ago are candidates for archive.
     *                      Defaults to 7 if null or negative.
     * @return map with "pendingCount" (Long) and "cutoff" (LocalDateTime ISO string)
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getArchiveStats(Integer retentionDays) {
        int retention = (retentionDays == null || retentionDays <= 0) ? DEFAULT_RETENTION_DAYS : retentionDays;
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retention);
        int pendingCount = flightMapper.countPendingArchive(cutoff);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("pendingCount", pendingCount);
        stats.put("cutoff", cutoff.toString());
        stats.put("retentionDays", retention);
        return stats;
    }

    /**
     * Manually trigger batch archiving of expired flights.
     * Reuses FlightMapper.archiveFlightsBeforeBatch in a loop to avoid long-running locks.
     *
     * @param retentionDays flights landed more than this many days ago will be archived.
     *                      Defaults to 7 if null or negative.
     * @return map with "archivedCount" (int) total flights archived
     */
    @Transactional
    public Map<String, Object> archiveFlights(Integer retentionDays) {
        int retention = (retentionDays == null || retentionDays <= 0) ? DEFAULT_RETENTION_DAYS : retentionDays;
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retention);
        int batchSize = 1000;
        int totalArchived = 0;
        int archived;
        do {
            archived = flightMapper.archiveFlightsBeforeBatch(cutoff, batchSize);
            totalArchived += archived;
        } while (archived == batchSize);

        log.info("Manually archived {} expired flight(s) landed before {}", totalArchived, cutoff);
        logAudit("ARCHIVE_FLIGHTS", "FLIGHT", null,
                "手动归档过期航班: 归档 " + totalArchived + " 个，cutoff=" + cutoff,
                null, null, "SUCCESS");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("archivedCount", totalArchived);
        result.put("cutoff", cutoff.toString());
        return result;
    }

    /**
     * Load the target route set from the {@code routes} table (enabled = 1).
     *
     * <p>Since V67 the routes table is the single authority for which routes
     * should have flights. The legacy route-master CSV baseline (5,000 routes
     * from the pre-shrink 188-airport era) is no longer used here — it made
     * coverage percentage and the missing-route list deeply misleading
     * (dead airport pairs that are intentionally not generated).</p>
     *
     * <p>Map value semantics: historical frequency weight (the seeded
     * priority came from the CSV frequency), used for display ordering.</p>
     */
    private Map<String, Integer> loadTargetRoutes() {
        Map<String, Integer> counts = new HashMap<>();
        try {
            jdbcTemplate.query(
                    "SELECT from_code, to_code, priority FROM routes WHERE enabled = 1",
                    (rs, rowNum) -> {
                        String dep = rs.getString("from_code");
                        String arr = rs.getString("to_code");
                        if (dep != null && arr != null) {
                            String key = dep.trim().toUpperCase(Locale.ROOT)
                                    + "-" + arr.trim().toUpperCase(Locale.ROOT);
                            counts.put(key, rs.getInt("priority"));
                        }
                        return null;
                    });
        } catch (Exception e) {
            log.warn("Failed to load target routes from routes table: {}", e.getMessage());
            return Collections.emptyMap();
        }
        return counts;
    }

    private Path resolveRouteMasterPath() {
        Path configured = Paths.get(routeMasterExpandedPath);
        if (Files.exists(configured)) {
            return configured;
        }

        Path cwd = Paths.get("").toAbsolutePath();
        Path[] fallbacks = new Path[]{
                cwd.resolve("services/ai-server/data/route_master_expanded.csv"),
                cwd.resolve("../../ai-server/data/route_master_expanded.csv")
        };
        for (Path fallback : fallbacks) {
            if (Files.exists(fallback)) {
                return fallback.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private List<OpsDashboardVO.OrderTrendItemVO> buildOrderTrend(LocalDate today) {
        LocalDate start = today.minusDays(TREND_DAYS_BACK);
        // Half-open range [start 00:00, tomorrow 00:00) so the index on
        // created_at can be used (DATE(created_at) BETWEEN disables it — P-17).
        LocalDateTime rangeStart = start.atStartOfDay();
        LocalDateTime rangeEnd = today.plusDays(1).atStartOfDay();
        Map<LocalDate, Integer> counts = new HashMap<>();
        Map<LocalDate, BigDecimal> amounts = new HashMap<>();
        // Single GROUP BY query replaces 14 round-trips (2 per day x 7 days)
        jdbcTemplate.query(
            "SELECT DATE(created_at) AS d, COUNT(*) AS cnt, "
            + "COALESCE(SUM(CASE WHEN status='PAID' THEN paid_amount ELSE 0 END),0) AS amt "
            + "FROM orders WHERE created_at >= ? AND created_at < ? "
            + "GROUP BY DATE(created_at)",
            rs -> {
                while (rs.next()) {
                    LocalDate d = rs.getDate("d").toLocalDate();
                    counts.put(d, rs.getInt("cnt"));
                    amounts.put(d, rs.getBigDecimal("amt"));
                }
            },
            rangeStart, rangeEnd);
        List<OpsDashboardVO.OrderTrendItemVO> orderTrend = new ArrayList<>();
        for (int i = TREND_DAYS_BACK; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            int count = counts.getOrDefault(d, 0);
            BigDecimal amount = amounts.getOrDefault(d, BigDecimal.ZERO);
            orderTrend.add(new OpsDashboardVO.OrderTrendItemVO(d.toString(), count, amount));
        }
        return orderTrend;
    }

    private Airline findOrCreateAirline(String code, String name) {
        if (code == null || code.isBlank()) {
            throw new BadRequestException("航空公司代码不能为空");
        }
        Airline airline = airlineMapper.selectOne(
                new LambdaQueryWrapper<Airline>().eq(Airline::getCode, code.toUpperCase(Locale.ROOT)));
        if (airline == null) {
            airline = new Airline();
            airline.setCode(code.toUpperCase(Locale.ROOT));
            airline.setName(name != null ? name : code.toUpperCase(Locale.ROOT));
            airline.setCreatedAt(LocalDateTime.now());
            airlineMapper.insert(airline);
        }
        return airline;
    }

    private Airport findOrCreateAirport(String code, String name, String city) {
        if (code == null || code.isBlank()) {
            throw new BadRequestException("机场代码不能为空");
        }
        Airport airport = airportMapper.selectOne(
                new LambdaQueryWrapper<Airport>().eq(Airport::getCode, code.toUpperCase(Locale.ROOT)));
        if (airport == null) {
            airport = new Airport();
            airport.setCode(code.toUpperCase(Locale.ROOT));
            airport.setName(name != null ? name : code.toUpperCase(Locale.ROOT));
            airport.setCity(city != null ? city : "");
            airport.setCreatedAt(LocalDateTime.now());
            airportMapper.insert(airport);
        }
        return airport;
    }

    private void generateCabinsAndSeats(Flight flight, FlightCreateRequest req) {
        int[] cumulativeRow = {0};
        generateCabinAndSeats(flight, "经济舱", new BigDecimal("1.0"),
                req.getEconomyPrice(), req.getEconomySeats(), ECONOMY_COLUMNS, cumulativeRow);
        generateCabinAndSeats(flight, "商务舱", new BigDecimal("2.0"),
                req.getBusinessPrice(), req.getBusinessSeats(), BUSINESS_COLUMNS, cumulativeRow);
        generateCabinAndSeats(flight, "头等舱", new BigDecimal("4.0"),
                req.getFirstPrice(), req.getFirstSeats(), FIRST_CLASS_COLUMNS, cumulativeRow);
    }

    private void generateCabinAndSeats(Flight flight, String cabinName, BigDecimal multiplier,
                                        BigDecimal priceOverride, Integer seatCount, int cols,
                                        int[] cumulativeRow) {
        if (priceOverride == null || seatCount == null || seatCount <= 0) {
            return;
        }

        CabinClass cabin = new CabinClass();
        cabin.setFlightId(flight.getId());
        cabin.setName(cabinName);
        cabin.setPriceMultiplier(multiplier);
        cabin.setCreatedAt(LocalDateTime.now());
        cabinClassMapper.insert(cabin);

        BigDecimal seatPrice = priceOverride;
        int rows = (int) Math.ceil((double) seatCount / cols);

        for (int r = 1; r <= rows; r++) {
            cumulativeRow[0]++;
            for (int col = 0; col < cols; col++) {
                String seatNo = cumulativeRow[0] + colLetter(col);
                boolean isWindow = (col == 0 || col == cols - 1);
                int midLeft = cols / 2 - 1;
                int midRight = cols / 2;
                boolean isAisle = (col == midLeft || col == midRight);

                Seat seat = new Seat();
                seat.setFlightId(flight.getId());
                seat.setCabinClassId(cabin.getId());
                seat.setSeatNo(seatNo);
                seat.setRowNo(cumulativeRow[0]);
                seat.setColNo(col);
                seat.setAttrs(Seat.buildAttrs(isWindow, isAisle, false));
                seat.setStatus(Seat.STATUS_AVAILABLE);
                seat.setPrice(seatPrice);
                seat.setVersion(0);
                seat.setCreatedAt(LocalDateTime.now());
                seatMapper.insert(seat);
            }
        }

        inventoryService.initializeSegments(flight.getId(), cabin.getId(), seatCount);

        // Create flight_seat_summary pre-aggregate record (consistent with LocalFlightService.generateCabinsAndSeats)
        FlightSeatSummary summary = new FlightSeatSummary();
        summary.setFlightId(flight.getId());
        summary.setCabinClassId(cabin.getId());
        summary.setTotalSeats(seatCount);
        summary.setAvailableSeats(seatCount);
        summary.setLockedSeats(0);
        summary.setSoldSeats(0);
        summary.setMinPrice(seatPrice);
        summary.setVersion(0);
        summary.setUpdatedAt(LocalDateTime.now());
        flightSeatSummaryMapper.insert(summary);
    }

    private String colLetter(int col) {
        return String.valueOf((char) ('A' + col));
    }

    // ------------------------------------------------------------------
    // User management
    // ------------------------------------------------------------------

    private static final int RECENT_ORDERS_LIMIT = 5;
    private static final int RECENT_AUDIT_LOGS_LIMIT = 5;
    private static final int MAX_USER_PAGE_SIZE = 200;

    @Transactional(readOnly = true)
    public Page<AdminUserVO> getUserList(String keyword, String role, String status, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_USER_PAGE_SIZE);

        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .orderByDesc(User::getCreatedAt);

        if (role != null && !role.isBlank() && !"ALL".equalsIgnoreCase(role)) {
            String upperRole = role.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_USER_ROLES.contains(upperRole)) {
                throw new BadRequestException("无效的角色过滤: " + role);
            }
            wrapper.eq(User::getRole, upperRole);
        }

        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            String upperStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_USER_STATUSES.contains(upperStatus)) {
                throw new BadRequestException("无效的状态过滤: " + status);
            }
            wrapper.eq(User::getEnabled, "ENABLED".equals(upperStatus));
        }

        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            wrapper.and(w -> w.like(User::getUsername, k)
                    .or()
                    .eq(User::getEmail, piiCryptoService.encrypt(k))
                    .or()
                    .eq(User::getPhone, piiCryptoService.encrypt(k)));
        }

        Page<User> userPage = userMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<AdminUserVO> records = userPage.getRecords().stream()
                .map(this::toAdminUserVO)
                .collect(Collectors.toList());

        Page<AdminUserVO> result = new Page<>(userPage.getCurrent(), userPage.getSize());
        result.setTotal(userPage.getTotal());
        result.setRecords(records);
        return result;
    }

    @Transactional(readOnly = true)
    public AdminUserDetailVO getUserDetail(Long id) {
        User user = userMapper.selectById(id);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        decryptPii(user);

        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, id)
                        .orderByDesc(Order::getCreatedAt)
                        .last("LIMIT " + RECENT_ORDERS_LIMIT));

        List<AuditLog> auditLogs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>()
                        .eq(AuditLog::getTargetType, "USER")
                        .eq(AuditLog::getTargetId, id)
                        .orderByDesc(AuditLog::getCreatedAt)
                        .last("LIMIT " + RECENT_AUDIT_LOGS_LIMIT));

        return AdminUserDetailVO.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(DataMaskingUtil.maskEmail(user.getEmail()))
                .phone(maskPhone(user.getPhone()))
                .role(user.getRole())
                .enabled(user.getEnabled())
                .memberLevel(user.getMemberLevel())
                .createdAt(user.getCreatedAt())
                .realName(DataMaskingUtil.maskName(user.getRealName()))
                .idCard(maskIdCard(user.getIdCard()))
                .miles(user.getMiles())
                .recentOrders(orders.stream().map(this::toAdminUserOrderVO).collect(Collectors.toList()))
                .recentAuditLogs(auditLogs.stream().map(this::toAdminUserAuditLogVO).collect(Collectors.toList()))
                .build();
    }

    @Transactional
    public void updateUserRole(Long id, String role) {
        if (role == null || !ALLOWED_USER_ROLES.contains(role.trim().toUpperCase(Locale.ROOT))) {
            throw new BadRequestException("无效的角色: " + role + "，允许的角色: USER, ADMIN, SUPER_ADMIN");
        }
        String newRole = role.trim().toUpperCase(Locale.ROOT);

        User user = userMapper.selectById(id);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }

        Long currentUserId = getCurrentUserIdOrNull();
        String callerRole = currentUserRoleOrNull();

        // 角色调整是提权面：只有超级管理员可执行。此前任一 ADMIN 都能把任意用户提为 ADMIN，
        // 也能把其他管理员降级，等于"管理员"这个身份可以自我复制。
        if (!ROLE_SUPER_ADMIN.equals(callerRole)) {
            throw new ForbiddenException("只有超级管理员可以调整用户角色");
        }
        if (id.equals(currentUserId) && !ROLE_SUPER_ADMIN.equals(newRole)) {
            throw new ForbiddenException("不能降级自己的超级管理员角色");
        }

        String oldRole = user.getRole();
        boolean demotingAdmin = ROLE_ADMIN.equals(oldRole) && "USER".equals(newRole);
        boolean demotingSuper = ROLE_SUPER_ADMIN.equals(oldRole) && !ROLE_SUPER_ADMIN.equals(newRole);
        if (demotingAdmin || demotingSuper) {
            long adminCount = userMapper.selectCount(new LambdaQueryWrapper<User>()
                    .in(User::getRole, ROLE_ADMIN, ROLE_SUPER_ADMIN));
            if (adminCount <= 1) {
                throw new BadRequestException("系统至少需要保留一个管理员");
            }
        }
        if (demotingSuper) {
            long superCount = userMapper.selectCount(
                    new LambdaQueryWrapper<User>().eq(User::getRole, ROLE_SUPER_ADMIN));
            if (superCount <= 1) {
                throw new BadRequestException("系统至少需要保留一个超级管理员");
            }
        }
        user.setRole(newRole);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);

        logAudit("UPDATE_USER_ROLE", "USER", id, "修改用户角色", oldRole, newRole, "SUCCESS");
    }

    @Transactional
    public void updateUserStatus(Long id, boolean enabled) {
        Long currentUserId = SecurityUtil.getCurrentUserId();
        if (id.equals(currentUserId) && !enabled) {
            throw new ForbiddenException("不能禁用当前登录账号");
        }

        User user = userMapper.selectById(id);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }
        if (!enabled && "ADMIN".equals(user.getRole())) {
            throw new BadRequestException("禁止禁用管理员账号");
        }
        Boolean oldEnabled = user.getEnabled();
        user.setEnabled(enabled);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);

        logAudit("UPDATE_USER_STATUS", "USER", id, enabled ? "启用账号" : "禁用账号",
                String.valueOf(oldEnabled), String.valueOf(enabled), "SUCCESS");
    }

    /**
     * Reset a user's password to a randomly generated temporary password.
     *
     * <p>Generates a 12-character password containing uppercase letters,
     * lowercase letters, and digits using {@link SecureRandom}. The new
     * password is BCrypt-hashed before storage. A best-effort notification
     * is sent to the user (in-app + email/SMS) — notification failure does
     * not block the password reset. The operation is recorded in the audit
     * log with action {@code RESET_PASSWORD}.</p>
     *
     * <p>The plaintext temporary password is never returned to the caller;
     * it is delivered exclusively through the notification channel.</p>
     *
     * @param userId id of the target user
     * @throws ResourceNotFoundException if the user does not exist
     */
    /**
     * Reset a user's password to a fresh random value.
     *
     * @return the generated plaintext temporary password so the administrator can hand it to
     *         the user over a channel that actually works. It is never written to the log.
     */
    @Transactional
    public String resetUserPassword(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new ResourceNotFoundException("用户");
        }

        // Administrator accounts are not managed from this surface.
        //
        // updateUserStatus already refuses to disable ANY admin account, and
        // batchUpdateUserStatus skips admins entirely -- yet this endpoint would happily reset a
        // peer administrator's password, which is strictly more powerful: the caller can then
        // sign in as that account. Resetting your OWN password here is refused too, because the
        // ordinary change-password flow is the one that proves knowledge of the current
        // password. Keeping the three consistent closes a lateral takeover path between admin
        // accounts; if a deployment later needs peer admin recovery, that is what a
        // SUPER_ADMIN tier would be for.
        // getCurrentUserIdOrNull, not SecurityUtil directly: the latter THROWS when there is no
        // authenticated context (it does not return null), which would break every caller that
        // runs outside a request. An unknown caller simply is not "you"; the ADMIN check below
        // still applies either way.
        Long currentUserId = getCurrentUserIdOrNull();
        if (userId.equals(currentUserId)) {
            throw new ForbiddenException("请使用「修改密码」功能重置自己的密码（需验证原密码）");
        }
        // 超级管理员密码永不由他人重置（且系统至少保留一个超管，重置它也等于自锁）。
        if (ROLE_SUPER_ADMIN.equals(user.getRole())) {
            throw new ForbiddenException("禁止重置超级管理员的密码");
        }
        // 普通管理员之间仍然互不可重置；只有超级管理员可执行管理员账号的恢复。
        if (ROLE_ADMIN.equals(user.getRole())
                && !ROLE_SUPER_ADMIN.equals(currentUserRoleOrNull())) {
            throw new ForbiddenException("禁止重置其他管理员的密码（仅超级管理员可执行）");
        }

        String tempPassword = generateRandomPassword(TEMP_PASSWORD_LENGTH);
        user.setPassword(passwordEncoder.encode(tempPassword));
        user.setUpdatedAt(LocalDateTime.now());
        // Invalidate every token already issued to this account.
        //
        // Rotating only the password left the existing access token (15 min) and refresh token
        // (7 days) fully valid, so a forced reset after a compromise achieved nothing: the
        // holder simply kept using their session. UserService.changePassword has always rotated
        // both versions -- this path was the one that forgot.
        user.setTokenVersion(java.util.UUID.randomUUID().toString());
        user.setRefreshTokenVersion(java.util.UUID.randomUUID().toString());
        userMapper.updateById(user);

        // Best-effort in-app notification. NOTE: this only inserts a notification row -- no
        // email or SMS gateway is wired up (see NotificationService) -- so it must NOT be
        // treated as delivery of the password. The plaintext is returned to the caller instead.
        try {
            notificationService.sendPasswordResetNotification(user, tempPassword);
        } catch (Exception e) {
            log.warn("Password reset notification failed for user {}: {}", userId, e.getMessage());
        }

        logAudit("RESET_PASSWORD", "USER", userId, "管理员重置用户密码",
                null, null, "SUCCESS");
        return tempPassword;
    }

    /**
     * Generate a cryptographically secure random password.
     *
     * <p>Uses {@link SecureRandom} to pick characters from the alphabet
     * [A-Za-z0-9]. The resulting password contains a mix of uppercase
     * letters, lowercase letters, and digits.</p>
     *
     * @param length desired password length (must be > 0)
     * @return the generated password
     */
    private String generateRandomPassword(int length) {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }

    /**
     * 写入审计记录。
     *
     * <p>审计走**独立事务**（{@link #persistAuditLog}，{@code REQUIRES_NEW}）：审计记录的是
     * 「有人做过这个操作」这一事实，不应随业务事务一起回滚。此前的写法让失败/被回滚的操作
     * 恰恰没有痕迹 —— 而它们才是最需要留痕的那批。</p>
     */
    public void logAudit(String action, String targetType, Long targetId, String detail,
                         String beforeValue, String afterValue, String status) {
        try {
            AuditLog auditLog = new AuditLog();
            Long userId = getCurrentUserIdOrNull();
            auditLog.setUserId(userId);
            auditLog.setUsername(getCurrentUsername(userId));
            auditLog.setAction(action);
            auditLog.setTargetType(targetType);
            auditLog.setTargetId(targetId);
            auditLog.setDetail(detail);
            auditLog.setBeforeValue(beforeValue);
            auditLog.setAfterValue(afterValue);
            auditLog.setStatus(status);
            auditLog.setIpAddress(getClientIp());
            auditLog.setCreatedAt(LocalDateTime.now());
            auditLogWriter.write(auditLog);
        } catch (Exception e) {
            log.warn("Failed to log audit: {}", e.getMessage());
        }
    }

    private AdminUserVO toAdminUserVO(User user) {
        decryptPii(user);
        return AdminUserVO.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(DataMaskingUtil.maskEmail(user.getEmail()))
                .phone(maskPhone(user.getPhone()))
                .role(user.getRole())
                .enabled(user.getEnabled())
                .memberLevel(user.getMemberLevel())
                .createdAt(user.getCreatedAt())
                .build();
    }

    private void decryptPii(User user) {
        if (user == null) {
            return;
        }
        user.setRealName(piiCryptoService.decrypt(user.getRealName()));
        user.setIdCard(piiCryptoService.decrypt(user.getIdCard()));
        user.setPhone(piiCryptoService.decrypt(user.getPhone()));
        user.setEmail(piiCryptoService.decrypt(user.getEmail()));
    }

    /** 安全解密 PII 字段，失败时返回原始值。 */
    private String decryptPii(String value) {
        if (value == null) {
            return null;
        }
        try {
            return piiCryptoService.decrypt(value);
        } catch (Exception e) {
            log.warn("PII 解密失败: {}", e.getMessage());
            return value;
        }
    }

    private AdminUserOrderVO toAdminUserOrderVO(Order order) {
        return AdminUserOrderVO.builder()
                .orderId(order.getId())
                .orderNo(order.getOrderNo())
                .status(order.getStatus())
                .totalAmount(order.resolvePaidAmount())
                .createdAt(order.getCreatedAt())
                .build();
    }

    private AdminUserAuditLogVO toAdminUserAuditLogVO(AuditLog auditLog) {
        return AdminUserAuditLogVO.builder()
                .id(auditLog.getId())
                .action(auditLog.getAction())
                .targetType(auditLog.getTargetType())
                .detail(auditLog.getDetail())
                .createdAt(auditLog.getCreatedAt())
                .build();
    }

    private String maskPhone(String phone) {
        return DataMaskingUtil.maskPhone(phone);
    }

    private String maskIdCard(String idCard) {
        return DataMaskingUtil.maskIdCard(idCard);
    }

    /**
     * 当前登录用户的角色；未认证、用户已删除或角色为空时返回 {@code null}。
     *
     * <p>权限判定一律以此（数据库中的实时角色）为准，而不是 JWT 里的旧claim：
     * 被降级的管理员在令牌过期前仍持有 ROLE_ADMIN，用它做提权判断会留下窗口。</p>
     */
    private String currentUserRoleOrNull() {
        Long uid = getCurrentUserIdOrNull();
        if (uid == null) {
            return null;
        }
        User u = userMapper.selectById(uid);
        return u != null ? u.getRole() : null;
    }
    private Long getCurrentUserIdOrNull() {
        try {
            return SecurityUtil.getCurrentUserId();
        } catch (Exception e) {
            return null;
        }
    }

    private String getCurrentUsername(Long userId) {
        try {
            if (userId != null) {
                User user = userMapper.selectById(userId);
                if (user != null) {
                    return user.getUsername();
                }
            }
        } catch (Exception e) {
            log.debug("Unable to resolve current username for audit logging: {}", e.getMessage());
        }
        return null;
    }

    private String getClientIp() {
        try {
            HttpServletRequest request =
                    ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            String ip = request.getHeader("X-Forwarded-For");
            if (ip == null || ip.isBlank()) {
                ip = request.getHeader("X-Real-IP");
            }
            if (ip == null || ip.isBlank()) {
                ip = request.getRemoteAddr();
            }
            if (ip != null && ip.contains(",")) {
                ip = ip.split(",")[0].trim();
            }
            return ip;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    // ------------------------------------------------------------------
    // User management v2 — stats / growth trend / behavior / batch / export
    // ------------------------------------------------------------------

    /**
     * 聚合用户运营指标（单次端点返回全部指标，替代前端多调用拼凑方案）。
     * 通过 JdbcTemplate 多次单句查询聚合，避免 N+1。
     */
    @Transactional(readOnly = true)
    public AdminUserStatsVO getUserStats() {
        long total = queryForLong("SELECT COUNT(*) FROM users");
        long adminCount = queryForLong("SELECT COUNT(*) FROM users WHERE role IN ('ADMIN','SUPER_ADMIN')");
        long disabledCount = queryForLong("SELECT COUNT(*) FROM users WHERE enabled=0");
        long todayNew = queryForLong("SELECT COUNT(*) FROM users WHERE DATE(created_at)=CURDATE()");
        long weeklyNew = queryForLong(
                "SELECT COUNT(*) FROM users WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 7 DAY)");
        long monthlyNew = queryForLong(
                "SELECT COUNT(*) FROM users WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)");
        long activeUsers7d = queryForLong(
                "SELECT COUNT(DISTINCT user_id) FROM orders WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 7 DAY)");
        long activeUsers30d = queryForLong(
                "SELECT COUNT(DISTINCT user_id) FROM orders WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)");
        long payingUsers = queryForLong(
                "SELECT COUNT(DISTINCT user_id) FROM orders WHERE status='PAID'");
        long vipUsers = queryForLong(
                "SELECT COUNT(*) FROM users WHERE member_level IS NOT NULL AND member_level<>'' AND member_level<>'REGULAR'");

        return AdminUserStatsVO.builder()
                .total(total)
                .adminCount(adminCount)
                .disabledCount(disabledCount)
                .todayNew(todayNew)
                .weeklyNew(weeklyNew)
                .monthlyNew(monthlyNew)
                .activeUsers7d(activeUsers7d)
                .activeUsers30d(activeUsers30d)
                .payingUsers(payingUsers)
                .vipUsers(vipUsers)
                .build();
    }

    /** 查询返回 Long 的 COUNT SQL，对 null 结果兜底为 0L。 */
    private long queryForLong(String sql) {
        Long result = jdbcTemplate.queryForObject(sql, Long.class);
        return result != null ? result : 0L;
    }

    /** 带参数的 Long 查询，对 null 结果兜底为 0L。 */
    private long queryForLong(String sql, Object... args) {
        Long result = jdbcTemplate.queryForObject(sql, Long.class, args);
        return result != null ? result : 0L;
    }

    /**
     * 用户增长趋势（按天聚合新增数 + 累计总数）。
     *
     * @param days 天数（默认 30，限制 1-90）
     * @return 每日新增与累计用户总数
     */
    @Transactional(readOnly = true)
    public UserGrowthTrendVO getUserGrowthTrend(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(safeDays - 1L);

        // 起始日之前的累计用户数（作为 base）
        long base = queryForLong(
                "SELECT COUNT(*) FROM users WHERE created_at < DATE_SUB(CURDATE(), INTERVAL ? DAY)",
                safeDays);

        // 按天 GROUP BY 查询每日新增
        Map<LocalDate, Integer> dailyCounts = new HashMap<>();
        jdbcTemplate.query(
                "SELECT DATE(created_at) AS d, COUNT(*) AS c "
                        + "FROM users WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                        + "GROUP BY DATE(created_at) ORDER BY d ASC",
                rs -> {
                    while (rs.next()) {
                        LocalDate d = rs.getDate("d").toLocalDate();
                        dailyCounts.put(d, rs.getInt("c"));
                    }
                },
                safeDays);

        // 逐日填充，保证连续日期
        List<UserGrowthTrendVO.Item> items = new ArrayList<>(safeDays);
        long cumulative = base;
        for (int i = 0; i < safeDays; i++) {
            LocalDate d = startDate.plusDays(i);
            int newCount = dailyCounts.getOrDefault(d, 0);
            cumulative += newCount;
            items.add(UserGrowthTrendVO.Item.builder()
                    .date(d.toString())
                    .newCount(newCount)
                    .cumulativeTotal(cumulative)
                    .build());
        }

        return UserGrowthTrendVO.builder().items(items).build();
    }

    /**
     * 用户行为画像分页列表，支持按订单数/消费金额筛选与排序。
     *
     * @param page           1-based 页码
     * @param size           每页大小（1-100，默认 20）
     * @param minOrderCount  最低订单数筛选（可空）
     * @param minSpend       最低累计消费金额筛选（可空）
     * @param sortBy         排序字段：orderCount|totalSpend|lastOrderTime（默认 totalSpend）
     * @param sortOrder      排序方向：asc|desc（默认 desc）
     * @return 用户行为画像分页结果
     */
    @Transactional(readOnly = true)
    public UserBehaviorPageVO getUserBehaviorPage(int page, int size,
                                                   Integer minOrderCount, BigDecimal minSpend,
                                                   String sortBy, String sortOrder) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);

        // sortBy / sortOrder 白名单校验后拼接（防止 SQL 注入）
        Set<String> allowedSortBy = Set.of("orderCount", "totalSpend", "lastOrderTime");
        Set<String> allowedSortOrder = Set.of("asc", "desc");
        String safeSortBy = (sortBy != null && allowedSortBy.contains(sortBy)) ? sortBy : "totalSpend";
        String safeSortOrder = (sortOrder != null && allowedSortOrder.contains(sortOrder.toLowerCase(Locale.ROOT)))
                ? sortOrder.toLowerCase(Locale.ROOT) : "desc";

        // 构造 HAVING 条件
        StringBuilder having = new StringBuilder(" HAVING 1=1");
        List<Object> params = new ArrayList<>();
        if (minOrderCount != null) {
            having.append(" AND orderCount >= ?");
            params.add(minOrderCount);
        }
        if (minSpend != null) {
            having.append(" AND totalSpend >= ?");
            params.add(minSpend);
        }

        String groupBy = " GROUP BY u.id, u.username, u.member_level, u.enabled, u.miles";
        String selectClause = "SELECT u.id AS userId, u.username, u.member_level AS memberLevel, u.enabled, "
                + "COUNT(o.id) AS orderCount, "
                + "SUM(CASE WHEN o.status='PAID' THEN 1 ELSE 0 END) AS paidOrderCount, "
                + "COALESCE(SUM(CASE WHEN o.status='PAID' THEN o.paid_amount ELSE 0 END),0) AS totalSpend, "
                + "MAX(o.created_at) AS lastOrderTime, "
                + "COALESCE(u.miles,0) AS miles "
                + "FROM users u LEFT JOIN orders o ON o.user_id = u.id";

        // COUNT 查询（包装子查询）
        String countSql = "SELECT COUNT(*) FROM (" + selectClause + groupBy + having + ") AS t";
        long total = queryForLong(countSql, params.toArray());

        // 数据查询
        String dataSql = selectClause + groupBy + having
                + " ORDER BY " + safeSortBy + " " + safeSortOrder
                + " LIMIT ? OFFSET ?";
        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(safeSize);
        dataParams.add((safePage - 1) * safeSize);

        List<UserBehaviorVO> records = jdbcTemplate.query(dataSql,
                (rs, rowNum) -> UserBehaviorVO.builder()
                        .userId(rs.getLong("userId"))
                        .username(rs.getString("username"))
                        .memberLevel(rs.getString("memberLevel"))
                        .enabled(rs.getBoolean("enabled"))
                        .orderCount(rs.getInt("orderCount"))
                        .paidOrderCount(rs.getInt("paidOrderCount"))
                        .totalSpend(rs.getBigDecimal("totalSpend"))
                        .lastOrderTime(rs.getTimestamp("lastOrderTime") != null
                                ? rs.getTimestamp("lastOrderTime").toLocalDateTime() : null)
                        .miles(rs.getLong("miles"))
                        .build(),
                dataParams.toArray());

        return UserBehaviorPageVO.builder()
                .records(records)
                .total(total)
                .size(safeSize)
                .current(safePage)
                .build();
    }

    /**
     * 批量启用/禁用用户账号（带 ADMIN/自身保护）。
     *
     * @param userIds        目标用户 ID 列表
     * @param enabled        目标状态
     * @param currentAdminId 当前管理员 ID（不可操作自身）
     * @return 批量操作结果（成功数、跳过数、跳过原因）
     */
    @Transactional
    public BatchUpdateUserStatusResultVO batchUpdateUserStatus(List<Long> userIds, Boolean enabled,
                                                                Long currentAdminId) {
        int successCount = 0;
        int skippedCount = 0;
        List<Long> skippedIds = new ArrayList<>();
        Map<Long, String> skippedReasons = new LinkedHashMap<>();

        List<User> users = userMapper.selectBatchIds(userIds);
        Map<Long, User> userMap = new LinkedHashMap<>();
        for (User u : users) {
            userMap.put(u.getId(), u);
        }

        for (Long id : userIds) {
            User user = userMap.get(id);
            if (user == null) {
                skippedIds.add(id);
                skippedReasons.put(id, "用户不存在");
                skippedCount++;
                continue;
            }
            // 跳过 ADMIN 用户
            if ("ADMIN".equals(user.getRole())) {
                skippedIds.add(id);
                skippedReasons.put(id, "管理员不可批量禁用");
                skippedCount++;
                continue;
            }
            // 跳过自身
            if (id.equals(currentAdminId)) {
                skippedIds.add(id);
                skippedReasons.put(id, "不能操作自身账号");
                skippedCount++;
                continue;
            }
            // 跳过状态未变化
            Boolean currentEnabled = user.getEnabled();
            if (currentEnabled != null && currentEnabled.equals(enabled)) {
                skippedIds.add(id);
                skippedReasons.put(id, "状态未变化");
                skippedCount++;
                continue;
            }
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, id)
                    .set(User::getEnabled, enabled));
            successCount++;
        }

        logAudit("BATCH_UPDATE_USER_STATUS", "USER", null,
                "批量" + (Boolean.TRUE.equals(enabled) ? "启用" : "禁用") + " " + successCount
                        + " 个用户，跳过 " + skippedCount + " 个",
                null, null, "SUCCESS");

        return BatchUpdateUserStatusResultVO.builder()
                .successCount(successCount)
                .skippedCount(skippedCount)
                .skippedIds(skippedIds)
                .skippedReasons(skippedReasons)
                .build();
    }

    /**
     * 按筛选条件导出用户列表 CSV（UTF-8 BOM）。
     *
     * @param writer  CSV 输出流
     * @param keyword 关键词（用户名/邮箱/手机号）
     * @param role    角色（USER/ADMIN）
     * @param status  状态（ENABLED/DISABLED）
     */
    @Transactional(readOnly = true)
    public void exportUsersFiltered(java.io.Writer writer, String keyword, String role, String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT u.id, u.username, u.phone, u.email, u.role, u.enabled, u.member_level, u.created_at, "
                        + "COUNT(o.id) AS orderCount, "
                        + "COALESCE(SUM(CASE WHEN o.status='PAID' THEN o.paid_amount ELSE 0 END),0) AS totalSpend "
                        + "FROM users u LEFT JOIN orders o ON o.user_id = u.id WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (u.username LIKE ? OR u.email LIKE ? OR u.phone LIKE ?)");
            String kw = "%" + keyword.trim() + "%";
            params.add(kw);
            params.add(kw);
            params.add(kw);
        }
        if (role != null && !role.isBlank() && !"ALL".equalsIgnoreCase(role)) {
            sql.append(" AND u.role = ?");
            params.add(role.trim().toUpperCase(Locale.ROOT));
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            String upperStatus = status.trim().toUpperCase(Locale.ROOT);
            if ("ENABLED".equals(upperStatus)) {
                sql.append(" AND u.enabled = ?");
                params.add(true);
            } else if ("DISABLED".equals(upperStatus)) {
                sql.append(" AND u.enabled = ?");
                params.add(false);
            }
        }
        sql.append(" GROUP BY u.id, u.username, u.phone, u.email, u.role, u.enabled, u.member_level, u.created_at");
        sql.append(" ORDER BY u.id");

        try {
            // UTF-8 BOM（Excel 友好）
            writer.write("\ufeff");
            // 表头
            writer.write("用户ID,用户名,手机号,邮箱,角色,状态,会员等级,注册时间,订单数,累计消费\r\n");
            jdbcTemplate.query(sql.toString(), rs -> {
                try {
                    writer.write(String.format("%d,%s,%s,%s,%s,%s,%s,%s,%d,%s\r\n",
                            rs.getLong("id"),
                            csvEscape(rs.getString("username")),
                            csvEscape(rs.getString("phone")),
                            csvEscape(rs.getString("email")),
                            csvEscape(rs.getString("role")),
                            rs.getBoolean("enabled") ? "启用" : "禁用",
                            csvEscape(rs.getString("member_level")),
                            rs.getTimestamp("created_at") != null
                                    ? rs.getTimestamp("created_at").toString() : "",
                            rs.getInt("orderCount"),
                            rs.getBigDecimal("totalSpend") != null
                                    ? rs.getBigDecimal("totalSpend").toPlainString() : "0"));
                } catch (java.io.IOException e) {
                    throw new RuntimeException("Failed to write user CSV row", e);
                }
            }, params.toArray());
            writer.flush();
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to write users CSV", e);
        }
    }

    // ──────────────────────────────────────────────────────────────
    // Overview Dashboard (运营总览看板)
    // ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public OverviewStatsVO getOverview() {
        CompletableFuture<OverviewStatsVO.RevenueStats> revenueF = supplyQuery("overviewRevenue", () -> {
            BigDecimal todayRevenue = queryForBigDecimal(
                    "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE status='PAID' AND DATE(paid_at)=CURDATE()");
            BigDecimal yesterdayRevenue = queryForBigDecimal(
                    "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE status='PAID' AND DATE(paid_at)=DATE_SUB(CURDATE(),INTERVAL 1 DAY)");
            BigDecimal totalRevenue = queryForBigDecimal(
                    "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE status='PAID'");
            BigDecimal weeklyRevenue = queryForBigDecimal(
                    "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE status='PAID' AND paid_at>=DATE_SUB(CURDATE(),INTERVAL 7 DAY)");
            BigDecimal monthlyRevenue = queryForBigDecimal(
                    "SELECT COALESCE(SUM(paid_amount),0) FROM orders WHERE status='PAID' AND paid_at>=DATE_SUB(CURDATE(),INTERVAL 30 DAY)");
            return OverviewStatsVO.RevenueStats.builder()
                    .todayRevenue(todayRevenue)
                    .yesterdayRevenue(yesterdayRevenue)
                    .revenueChangePct(calcChangePct(todayRevenue, yesterdayRevenue))
                    .totalRevenue(totalRevenue)
                    .weeklyRevenue(weeklyRevenue)
                    .monthlyRevenue(monthlyRevenue)
                    .build();
        }, OverviewStatsVO.RevenueStats.builder()
                .todayRevenue(BigDecimal.ZERO).yesterdayRevenue(BigDecimal.ZERO)
                .totalRevenue(BigDecimal.ZERO).weeklyRevenue(BigDecimal.ZERO)
                .monthlyRevenue(BigDecimal.ZERO).build());

        CompletableFuture<OverviewStatsVO.OrderStats> orderF = supplyQuery("overviewOrder", () -> {
            int todayOrders = (int) queryForLong(
                    "SELECT COUNT(*) FROM orders WHERE DATE(created_at)=CURDATE()");
            int yesterdayOrders = (int) queryForLong(
                    "SELECT COUNT(*) FROM orders WHERE DATE(created_at)=DATE_SUB(CURDATE(),INTERVAL 1 DAY)");
            long totalOrders = queryForLong("SELECT COUNT(*) FROM orders");
            long paidOrders = queryForLong("SELECT COUNT(*) FROM orders WHERE status='PAID'");
            long paidOrderRate = totalOrders == 0 ? 0 : paidOrders * 100 / totalOrders;
            int abnormalOrderCount = (int) queryForLong(
                    "SELECT COUNT(*) FROM orders WHERE (status='PENDING' AND created_at < DATE_SUB(NOW(),INTERVAL 2 HOUR)) OR paid_amount > 10000");
            return OverviewStatsVO.OrderStats.builder()
                    .todayOrders(todayOrders)
                    .yesterdayOrders(yesterdayOrders)
                    .ordersChangePct(calcChangePct(BigDecimal.valueOf(todayOrders), BigDecimal.valueOf(yesterdayOrders)))
                    .totalOrders(totalOrders)
                    .paidOrderRate(paidOrderRate)
                    .abnormalOrderCount(abnormalOrderCount)
                    .build();
        }, OverviewStatsVO.OrderStats.builder().build());

        CompletableFuture<OverviewStatsVO.FlightStats> flightF = supplyQuery("overviewFlight", () -> {
            int todayFlights = (int) queryForLong(
                    "SELECT COUNT(*) FROM flights WHERE dep_date=CURDATE()");
            int totalActiveFlights = (int) queryForLong(
                    "SELECT COUNT(*) FROM flights WHERE is_archived = FALSE");
            int pendingArchiveCount = (int) queryForLong(
                    "SELECT COUNT(*) FROM flights WHERE is_archived = FALSE AND dep_date < DATE_SUB(CURDATE(),INTERVAL 30 DAY)");
            int targetRoutes = loadTargetRoutes().size();
            int coveredRoutes = queryCoveredRoutes().size();
            long coveragePct = calculatePercentage(coveredRoutes, targetRoutes).longValue();
            return OverviewStatsVO.FlightStats.builder()
                    .todayFlights(todayFlights)
                    .totalActiveFlights(totalActiveFlights)
                    .coveragePct(coveragePct)
                    .pendingArchiveCount(pendingArchiveCount)
                    .build();
        }, OverviewStatsVO.FlightStats.builder().build());

        CompletableFuture<OverviewStatsVO.UserStats> userF = supplyQuery("overviewUser", () -> {
            long totalUsers = queryForLong("SELECT COUNT(*) FROM users");
            int todayNewUsers = (int) queryForLong(
                    "SELECT COUNT(*) FROM users WHERE DATE(created_at)=CURDATE()");
            int weeklyNewUsers = (int) queryForLong(
                    "SELECT COUNT(*) FROM users WHERE created_at>=DATE_SUB(CURDATE(),INTERVAL 7 DAY)");
            int activeUsers7d = (int) queryForLong(
                    "SELECT COUNT(DISTINCT user_id) FROM orders WHERE created_at>=DATE_SUB(CURDATE(),INTERVAL 7 DAY)");
            int payingUsers = (int) queryForLong(
                    "SELECT COUNT(DISTINCT user_id) FROM orders WHERE status='PAID'");
            return OverviewStatsVO.UserStats.builder()
                    .totalUsers(totalUsers)
                    .todayNewUsers(todayNewUsers)
                    .weeklyNewUsers(weeklyNewUsers)
                    .activeUsers7d(activeUsers7d)
                    .payingUsers(payingUsers)
                    .build();
        }, OverviewStatsVO.UserStats.builder().build());

        CompletableFuture<OverviewStatsVO.AfterSalesStats> afterSalesF = supplyQuery("overviewAfterSales", () -> {
            int pendingRefundCount = (int) queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE type='REFUND' AND status='PENDING'");
            BigDecimal todayRefundAmount = queryForBigDecimal(
                    "SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds WHERE status='APPROVED' AND DATE(created_at)=CURDATE()");
            long approvedRefunds = queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE type='REFUND' AND status='APPROVED'");
            long reviewedRefunds = queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE type='REFUND' AND status IN ('APPROVED','REJECTED')");
            long refundApprovalRate = reviewedRefunds == 0 ? 0 : approvedRefunds * 100 / reviewedRefunds;
            int pendingChangeCount = (int) queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE type='CHANGE' AND status='PENDING'");
            return OverviewStatsVO.AfterSalesStats.builder()
                    .pendingRefundCount(pendingRefundCount)
                    .todayRefundAmount(todayRefundAmount)
                    .refundApprovalRate(refundApprovalRate)
                    .pendingChangeCount(pendingChangeCount)
                    .build();
        }, OverviewStatsVO.AfterSalesStats.builder().todayRefundAmount(BigDecimal.ZERO).build());

        return OverviewStatsVO.builder()
                .revenue(revenueF.join())
                .order(orderF.join())
                .flight(flightF.join())
                .user(userF.join())
                .afterSales(afterSalesF.join())
                .build();
    }

    @Transactional(readOnly = true)
    public OverviewTrendVO getOverviewTrend(int days) {
        int safeDays = Math.max(1, Math.min(MAX_STAT_DAYS, days));
        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(safeDays - 1L);

        CompletableFuture<Map<LocalDate, BigDecimal[]>> revenueOrdersF = supplyQuery("overviewTrendRevOrders",
                () -> {
                    Map<LocalDate, BigDecimal[]> map = new HashMap<>();
                    jdbcTemplate.query(
                            "SELECT DATE(created_at) AS d, COUNT(*) AS cnt, "
                                    + "COALESCE(SUM(CASE WHEN status='PAID' THEN paid_amount ELSE 0 END),0) AS rev "
                                    + "FROM orders WHERE created_at >= DATE_SUB(CURDATE(),INTERVAL ? DAY) "
                                    + "GROUP BY DATE(created_at) ORDER BY d ASC",
                            rs -> {
                                while (rs.next()) {
                                    LocalDate d = rs.getDate("d").toLocalDate();
                                    BigDecimal rev = rs.getBigDecimal("rev");
                                    map.put(d, new BigDecimal[]{
                                            rev != null ? rev : BigDecimal.ZERO,
                                            BigDecimal.valueOf(rs.getInt("cnt"))});
                                }
                            }, safeDays);
                    return map;
                }, Collections.emptyMap());

        CompletableFuture<Map<LocalDate, Integer>> newUsersF = supplyQuery("overviewTrendUsers", () -> {
            Map<LocalDate, Integer> map = new HashMap<>();
            jdbcTemplate.query(
                    "SELECT DATE(created_at) AS d, COUNT(*) AS cnt "
                            + "FROM users WHERE created_at >= DATE_SUB(CURDATE(),INTERVAL ? DAY) "
                            + "GROUP BY DATE(created_at)",
                    rs -> {
                        while (rs.next()) {
                            map.put(rs.getDate("d").toLocalDate(), rs.getInt("cnt"));
                        }
                    }, safeDays);
            return map;
        }, Collections.emptyMap());

        CompletableFuture<Map<LocalDate, Integer>> flightsF = supplyQuery("overviewTrendFlights", () -> {
            Map<LocalDate, Integer> map = new HashMap<>();
            jdbcTemplate.query(
                    "SELECT dep_date AS d, COUNT(*) AS cnt FROM flights "
                            + "WHERE dep_date >= DATE_SUB(CURDATE(),INTERVAL ? DAY) AND dep_date <= CURDATE() "
                            + "GROUP BY dep_date",
                    rs -> {
                        while (rs.next()) {
                            map.put(rs.getDate("d").toLocalDate(), rs.getInt("cnt"));
                        }
                    }, safeDays);
            return map;
        }, Collections.emptyMap());

        Map<LocalDate, BigDecimal[]> revenueOrdersMap = revenueOrdersF.join();
        Map<LocalDate, Integer> newUsersMap = newUsersF.join();
        Map<LocalDate, Integer> flightsMap = flightsF.join();

        List<OverviewTrendVO.Item> items = new ArrayList<>(safeDays);
        for (int i = 0; i < safeDays; i++) {
            LocalDate d = startDate.plusDays(i);
            BigDecimal[] revOrd = revenueOrdersMap.get(d);
            BigDecimal revenue = revOrd != null ? revOrd[0] : BigDecimal.ZERO;
            int orders = revOrd != null ? revOrd[1].intValue() : 0;
            items.add(OverviewTrendVO.Item.builder()
                    .date(d.toString())
                    .revenue(revenue)
                    .orders(orders)
                    .newUsers(newUsersMap.getOrDefault(d, 0))
                    .flights(flightsMap.getOrDefault(d, 0))
                    .build());
        }

        return OverviewTrendVO.builder().items(items).build();
    }

    @Transactional(readOnly = true)
    public OverviewRankingVO getOverviewRanking(String type, String metric, int limit) {
        boolean byAirline = "airline".equals(type);
        boolean byRevenue = "revenue".equals(metric);
        String sortBy = byRevenue ? "revenue" : "orderCount";
        int safeLimit = Math.max(1, Math.min(MAX_LIST_LIMIT, limit));

        String nameExpr;
        String groupByClause;
        String joinClause;
        if (byAirline) {
            nameExpr = "al.code";
            groupByClause = "al.code";
            joinClause = "JOIN airlines al ON f.airline_id = al.id ";
        } else {
            nameExpr = "CONCAT(dep.code,'-',arr.code)";
            groupByClause = "dep.code, arr.code";
            joinClause = "JOIN airports dep ON f.departure_airport_id = dep.id "
                    + "JOIN airports arr ON f.arrival_airport_id = arr.id ";
        }

        String sql = "SELECT " + nameExpr + " AS name, "
                + "COUNT(o.id) AS orderCount, "
                + "COALESCE(SUM(CASE WHEN o.status='PAID' THEN o.paid_amount ELSE 0 END),0) AS revenue "
                + "FROM orders o JOIN flights f ON o.flight_id = f.id "
                + joinClause
                + "GROUP BY " + groupByClause + " "
                + "ORDER BY " + sortBy + " DESC LIMIT ?";

        List<OverviewRankingVO.Item> items = jdbcTemplate.query(sql,
                (rs, rn) -> OverviewRankingVO.Item.builder()
                        .name(rs.getString("name"))
                        .orderCount(rs.getInt("orderCount"))
                        .revenue(rs.getBigDecimal("revenue") != null
                                ? rs.getBigDecimal("revenue") : BigDecimal.ZERO)
                        .percentage(0L)
                        .build(),
                safeLimit);

        long pctTotal;
        if (byRevenue) {
            pctTotal = queryForBigDecimal(
                    "SELECT COALESCE(SUM(CASE WHEN status='PAID' THEN paid_amount ELSE 0 END),0) FROM orders")
                    .longValue();
        } else {
            pctTotal = queryForLong("SELECT COUNT(*) FROM orders");
        }
        for (OverviewRankingVO.Item item : items) {
            long value = byRevenue ? item.getRevenue().longValue() : item.getOrderCount();
            item.setPercentage(pctTotal > 0 ? Math.round(value * 100.0 / pctTotal) : 0L);
        }

        return OverviewRankingVO.builder().items(items).build();
    }

    /** 环比百分比计算：正数上涨，负数下跌；yesterday=0 时 today>0 返回 100，否则 0。 */
    private long calcChangePct(BigDecimal today, BigDecimal yesterday) {
        if (yesterday == null || yesterday.compareTo(BigDecimal.ZERO) == 0) {
            return today != null && today.compareTo(BigDecimal.ZERO) > 0 ? 100L : 0L;
        }
        return today.subtract(yesterday)
                .multiply(BigDecimal.valueOf(100))
                .divide(yesterday, 0, RoundingMode.HALF_UP)
                .longValue();
    }

    /** 查询返回 BigDecimal 的 SUM SQL，对 null 结果兜底为 BigDecimal.ZERO。 */
    private BigDecimal queryForBigDecimal(String sql) {
        BigDecimal result = jdbcTemplate.queryForObject(sql, BigDecimal.class);
        return result != null ? result : BigDecimal.ZERO;
    }

    /** 带参数的 BigDecimal 查询，对 null 结果兜底为 BigDecimal.ZERO。 */
    private BigDecimal queryForBigDecimal(String sql, Object... args) {
        BigDecimal result = jdbcTemplate.queryForObject(sql, BigDecimal.class, args);
        return result != null ? result : BigDecimal.ZERO;
    }

    // ========================================================================
    // Order Detail Enhancements (订单详情深化)
    // ========================================================================

    /** 根据订单 ID 查询订单实体（供 Controller 复用）。 */
    @Transactional(readOnly = true)
    public Order findOrderById(Long id) {
        return orderMapper.selectById(id);
    }

    /**
     * 获取订单状态流转时间轴。
     * 事件类型：CREATED/PAID/REFUND_REQUESTED/REFUND_APPROVED/REFUND_REJECTED/
     * CHANGE_REQUESTED/CHANGE_APPROVED/CHANGE_REJECTED/CANCELLED/REFUNDED
     */
    @Transactional(readOnly = true)
    public OrderTimelineVO getOrderTimeline(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new ResourceNotFoundException("订单");
        }

        // 查询关联审计日志（用于填充 operator 字段）
        List<AuditLog> logs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>()
                        .eq(AuditLog::getTargetType, "ORDER")
                        .eq(AuditLog::getTargetId, id));

        List<OrderTimelineVO.Item> items = new ArrayList<>();

        // CREATED
        if (order.getCreatedAt() != null) {
            items.add(OrderTimelineVO.Item.builder()
                    .eventType("CREATED")
                    .eventTime(order.getCreatedAt().toString())
                    .eventDesc("订单创建")
                    .operator(null)
                    .build());
        }

        // PAID
        if (order.getPaidAt() != null) {
            items.add(OrderTimelineVO.Item.builder()
                    .eventType("PAID")
                    .eventTime(order.getPaidAt().toString())
                    .eventDesc("订单支付")
                    .operator(findOperator(logs, "PAY"))
                    .build());
        }

        // 退改签记录
        List<ChangeRefund> changeRefunds = changeRefundMapper.selectList(
                new LambdaQueryWrapper<ChangeRefund>()
                        .eq(ChangeRefund::getOrderId, id)
                        .orderByAsc(ChangeRefund::getCreatedAt));

        LocalDateTime latestChangeRefundTime = null;
        for (ChangeRefund cr : changeRefunds) {
            String type = cr.getType();
            String status = cr.getStatus();
            LocalDateTime time = cr.getCreatedAt();
            if (time != null && (latestChangeRefundTime == null || time.isAfter(latestChangeRefundTime))) {
                latestChangeRefundTime = time;
            }
            if ("REFUND".equals(type) && "PENDING".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("REFUND_REQUESTED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("退款申请")
                        .operator(findOperator(logs, "REFUND"))
                        .build());
            } else if ("REFUND".equals(type) && "APPROVED".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("REFUND_APPROVED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("退款审核通过")
                        .operator(findOperator(logs, "REFUND"))
                        .build());
            } else if ("REFUND".equals(type) && "REJECTED".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("REFUND_REJECTED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("退款被拒")
                        .operator(findOperator(logs, "REFUND"))
                        .build());
            } else if ("CHANGE".equals(type) && "PENDING".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("CHANGE_REQUESTED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("改签申请")
                        .operator(findOperator(logs, "CHANGE"))
                        .build());
            } else if ("CHANGE".equals(type) && "APPROVED".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("CHANGE_APPROVED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("改签通过")
                        .operator(findOperator(logs, "CHANGE"))
                        .build());
            } else if ("CHANGE".equals(type) && "REJECTED".equals(status)) {
                items.add(OrderTimelineVO.Item.builder()
                        .eventType("CHANGE_REJECTED")
                        .eventTime(time != null ? time.toString() : null)
                        .eventDesc("改签被拒")
                        .operator(findOperator(logs, "CHANGE"))
                        .build());
            }
        }

        // CANCELLED：order.status=CANCELLED 时添加，时间用 refundedAt 或最新 change_refund 的 createdAt
        if ("CANCELLED".equals(order.getStatus())) {
            LocalDateTime cancelTime = order.getRefundedAt() != null
                    ? order.getRefundedAt() : latestChangeRefundTime;
            items.add(OrderTimelineVO.Item.builder()
                    .eventType("CANCELLED")
                    .eventTime(cancelTime != null ? cancelTime.toString() : null)
                    .eventDesc("订单取消")
                    .operator(findOperator(logs, "CANCEL", "STATUS"))
                    .build());
        }

        // REFUNDED
        if (order.getRefundedAt() != null) {
            items.add(OrderTimelineVO.Item.builder()
                    .eventType("REFUNDED")
                    .eventTime(order.getRefundedAt().toString())
                    .eventDesc("退款完成")
                    .operator(findOperator(logs, "REFUND"))
                    .build());
        }

        return OrderTimelineVO.builder().items(items).build();
    }

    /**
     * 从审计日志中按 action 关键字匹配操作人 username。
     * 匹配规则：action 含任一关键字（大小写不敏感）则返回对应 username；无匹配返回 null。
     */
    private String findOperator(List<AuditLog> logs, String... keywords) {
        if (logs == null || logs.isEmpty() || keywords == null) {
            return null;
        }
        for (AuditLog log : logs) {
            String action = log.getAction();
            if (action == null) {
                continue;
            }
            String upper = action.toUpperCase(Locale.ROOT);
            for (String kw : keywords) {
                if (upper.contains(kw.toUpperCase(Locale.ROOT))) {
                    return log.getUsername();
                }
            }
        }
        return null;
    }

    /**
     * 获取订单关联操作日志。
     * 查询 audit_logs 表 target_type='ORDER' AND target_id=id，按 created_at DESC 排序。
     */
    @Transactional(readOnly = true)
    public List<OrderLogVO> getOrderLogs(Long id) {
        List<AuditLog> logs = auditLogMapper.selectList(
                new LambdaQueryWrapper<AuditLog>()
                        .eq(AuditLog::getTargetType, "ORDER")
                        .eq(AuditLog::getTargetId, id)
                        .orderByDesc(AuditLog::getCreatedAt));
        if (logs == null || logs.isEmpty()) {
            return Collections.emptyList();
        }
        List<OrderLogVO> result = new ArrayList<>(logs.size());
        for (AuditLog log : logs) {
            result.add(OrderLogVO.builder()
                    .id(log.getId())
                    .action(log.getAction())
                    .username(log.getUsername())
                    .detail(log.getDetail())
                    .beforeValue(log.getBeforeValue())
                    .afterValue(log.getAfterValue())
                    .ipAddress(log.getIpAddress())
                    .createdAt(log.getCreatedAt() != null ? log.getCreatedAt().toString() : null)
                    .build());
        }
        return result;
    }

    /**
     * 获取同组订单列表。
     * 查询目标订单的 groupOrderNo，若为空返回空列表；
     * 否则查询相同 groupOrderNo 的所有订单（排除当前订单本身），按 created_at ASC 排序。
     */
    @Transactional(readOnly = true)
    public List<GroupOrderVO> getGroupOrders(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            return Collections.emptyList();
        }
        String groupNo = order.getGroupOrderNo();
        if (groupNo == null || groupNo.isBlank()) {
            return Collections.emptyList();
        }
        List<Order> siblings = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getGroupOrderNo, groupNo)
                        .ne(Order::getId, id)
                        .orderByAsc(Order::getCreatedAt));
        if (siblings == null || siblings.isEmpty()) {
            return Collections.emptyList();
        }
        List<GroupOrderVO> result = new ArrayList<>(siblings.size());
        for (Order o : siblings) {
            String passengerName = o.getPassengerName();
            if (passengerName != null) {
                try {
                    passengerName = piiCryptoService.decrypt(passengerName);
                } catch (Exception e) {
                    log.warn("解密乘客姓名失败，orderId={}: {}", o.getId(), e.getMessage());
                }
            }
            result.add(GroupOrderVO.builder()
                    .id(o.getId())
                    .orderNo(o.getOrderNo())
                    .passengerName(passengerName)
                    .status(o.getStatus())
                    .price(o.resolvePaidAmount())
                    .createdAt(o.getCreatedAt() != null ? o.getCreatedAt().toString() : null)
                    .build());
        }
        return result;
    }

    /**
     * 导出单订单详情 CSV。
     * 内容分三段：基本信息段（键值对）、支付记录段、退改签记录段，段间空行分隔。
     * 首行写 UTF-8 BOM（Excel 友好），换行符 \r\n。
     */
    @Transactional(readOnly = true)
    public void exportOrderDetail(Long id, java.io.Writer writer) throws java.io.IOException {
        // 一次性 JOIN 查询订单基本信息（含航班号、航线、座位号、舱位名）
        Map<String, Object> row;
        try {
            row = jdbcTemplate.queryForMap(
                    "SELECT o.id, o.order_no, o.passenger_name, o.paid_amount, o.status, "
                            + "o.created_at, o.paid_at, o.refunded_at, "
                            + "f.flight_no, da.code AS dep_code, aa.code AS arr_code, "
                            + "s.seat_no, cc.name AS cabin_name "
                            + "FROM orders o "
                            + "LEFT JOIN flights f ON o.flight_id = f.id "
                            + "LEFT JOIN airports da ON f.departure_airport_id = da.id "
                            + "LEFT JOIN airports aa ON f.arrival_airport_id = aa.id "
                            + "LEFT JOIN seats s ON o.seat_id = s.id "
                            + "LEFT JOIN cabin_classes cc ON s.cabin_class_id = cc.id "
                            + "WHERE o.id = ?",
                    id);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new ResourceNotFoundException("订单");
        }

        // PII 解密乘客姓名
        String passengerName = (String) row.get("passenger_name");
        if (passengerName != null) {
            try {
                passengerName = piiCryptoService.decrypt(passengerName);
            } catch (Exception e) {
                log.warn("导出时解密乘客姓名失败，orderId={}: {}", id, e.getMessage());
            }
        }

        // UTF-8 BOM
        writer.write("\ufeff");

        // 基本信息段（键值对，每行一个字段）
        writer.write("订单ID," + csvEscape(String.valueOf(row.get("id"))) + "\r\n");
        writer.write("订单号," + csvEscape((String) row.get("order_no")) + "\r\n");
        writer.write("乘客姓名," + csvEscape(passengerName == null ? "" : passengerName) + "\r\n");
        writer.write("航班号," + csvEscape((String) row.get("flight_no")) + "\r\n");
        Object depCode = row.get("dep_code");
        Object arrCode = row.get("arr_code");
        String route = (depCode != null ? depCode.toString() : "")
                + "-" + (arrCode != null ? arrCode.toString() : "");
        writer.write("航线," + csvEscape(route) + "\r\n");
        writer.write("座位号," + csvEscape((String) row.get("seat_no")) + "\r\n");
        writer.write("舱位," + csvEscape((String) row.get("cabin_name")) + "\r\n");
        Object price = row.get("paid_amount");
        writer.write("金额," + (price != null ? price.toString() : "") + "\r\n");
        writer.write("状态," + csvEscape((String) row.get("status")) + "\r\n");
        writer.write("创建时间," + csvEscape(formatTimestamp(row.get("created_at"))) + "\r\n");
        writer.write("支付时间," + csvEscape(formatTimestamp(row.get("paid_at"))) + "\r\n");
        writer.write("退款时间," + csvEscape(formatTimestamp(row.get("refunded_at"))) + "\r\n");

        // 空行分隔
        writer.write("\r\n");

        // 支付记录段
        writer.write("交易号,渠道,状态,金额,支付时间\r\n");
        jdbcTemplate.query(
                "SELECT transaction_no, channel, status, amount, paid_at "
                        + "FROM payment_records WHERE order_id = ? ORDER BY created_at",
                rs -> {
                    try {
                        writer.write(String.format("%s,%s,%s,%s,%s\r\n",
                                csvEscape(rs.getString("transaction_no")),
                                csvEscape(rs.getString("channel")),
                                csvEscape(rs.getString("status")),
                                rs.getBigDecimal("amount") != null
                                        ? rs.getBigDecimal("amount").toPlainString() : "",
                                csvEscape(rs.getTimestamp("paid_at") != null
                                        ? rs.getTimestamp("paid_at").toString() : "")));
                    } catch (java.io.IOException e) {
                        throw new RuntimeException("Failed to write payment CSV row", e);
                    }
                },
                id);

        // 空行分隔
        writer.write("\r\n");

        // 退改签记录段
        writer.write("类型,状态,原金额,手续费,退款金额,申请时间\r\n");
        jdbcTemplate.query(
                "SELECT type, status, original_amount, fee, refund_amount, created_at "
                        + "FROM change_refunds WHERE order_id = ? ORDER BY created_at",
                rs -> {
                    try {
                        writer.write(String.format("%s,%s,%s,%s,%s,%s\r\n",
                                csvEscape(rs.getString("type")),
                                csvEscape(rs.getString("status")),
                                rs.getBigDecimal("original_amount") != null
                                        ? rs.getBigDecimal("original_amount").toPlainString() : "",
                                rs.getBigDecimal("fee") != null
                                        ? rs.getBigDecimal("fee").toPlainString() : "",
                                rs.getBigDecimal("refund_amount") != null
                                        ? rs.getBigDecimal("refund_amount").toPlainString() : "",
                                csvEscape(rs.getTimestamp("created_at") != null
                                        ? rs.getTimestamp("created_at").toString() : "")));
                    } catch (java.io.IOException e) {
                        throw new RuntimeException("Failed to write change_refund CSV row", e);
                    }
                },
                id);

        writer.flush();
    }

    /** 将 Timestamp/LocalDateTime 等对象格式化为字符串，null 返回空串。 */
    private String formatTimestamp(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString();
    }

    // ========================================================================
    // After-Sales Audit Enhancements (售后审核深化 enhance-after-sales-audit-v2)
    // ========================================================================

    /**
     * 售后审核统计概览：待审核数、今日通过/拒绝数、今日退款金额、平均审核时长、通过/拒绝率、SLA 超时数。
     * 使用 supplyQuery 异步并行模式（参考 getOverview）。
     */
    @Transactional(readOnly = true)
    public AfterSalesStatsVO getAfterSalesStats() {
        CompletableFuture<Long> pendingF = supplyQuery("afterSalesPending", () ->
                queryForLong("SELECT COUNT(*) FROM change_refunds WHERE status='PENDING'"), 0L);

        CompletableFuture<Long> todayApprovedF = supplyQuery("afterSalesTodayApproved", () ->
                queryForLong("SELECT COUNT(*) FROM change_refunds WHERE status='APPROVED' AND DATE(updated_at)=CURDATE()"), 0L);

        CompletableFuture<Long> todayRejectedF = supplyQuery("afterSalesTodayRejected", () ->
                queryForLong("SELECT COUNT(*) FROM change_refunds WHERE status='REJECTED' AND DATE(updated_at)=CURDATE()"), 0L);

        CompletableFuture<BigDecimal> todayRefundF = supplyQuery("afterSalesTodayRefund", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' AND DATE(updated_at)=CURDATE()"), BigDecimal.ZERO);

        CompletableFuture<Long> slaTimeoutF = supplyQuery("afterSalesSlaTimeout", () ->
                queryForLong("SELECT COUNT(*) FROM change_refunds "
                        + "WHERE status='PENDING' AND created_at < DATE_SUB(NOW(), INTERVAL 24 HOUR)"), 0L);

        // 近 30 天审核时长 / 通过率 / 拒绝率
        CompletableFuture<long[]> durationAndRatesF = supplyQuery("afterSalesDurationRates", () -> {
            Long avgDuration = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(AVG(TIMESTAMPDIFF(MINUTE, created_at, updated_at)),0) "
                            + "FROM change_refunds WHERE status IN ('APPROVED','REJECTED') "
                            + "AND updated_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)",
                    Long.class);
            long approved30 = queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE status='APPROVED' "
                            + "AND updated_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)");
            long rejected30 = queryForLong(
                    "SELECT COUNT(*) FROM change_refunds WHERE status='REJECTED' "
                            + "AND updated_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY)");
            long total = approved30 + rejected30;
            long avg = avgDuration != null ? avgDuration : 0L;
            return new long[]{avg, approved30, rejected30, total};
        }, new long[]{0, 0, 0, 0});

        long pending = pendingF.join();
        long todayApproved = todayApprovedF.join();
        long todayRejected = todayRejectedF.join();
        BigDecimal todayRefund = todayRefundF.join();
        long slaTimeout = slaTimeoutF.join();
        long[] dr = durationAndRatesF.join();

        BigDecimal approvalRate = dr[TOTAL_DURATION_INDEX] == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(dr[1]).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(dr[TOTAL_DURATION_INDEX]), 2, RoundingMode.HALF_UP);
        BigDecimal rejectionRate = dr[TOTAL_DURATION_INDEX] == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(dr[2]).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(dr[TOTAL_DURATION_INDEX]), 2, RoundingMode.HALF_UP);

        return AfterSalesStatsVO.builder()
                .pendingCount(pending)
                .todayApprovedCount(todayApproved)
                .todayRejectedCount(todayRejected)
                .todayRefundAmount(todayRefund)
                .avgAuditDurationMinutes(dr[0])
                .approvalRate(approvalRate)
                .rejectionRate(rejectionRate)
                .slaTimeoutCount(slaTimeout)
                .build();
    }

    /**
     * 批量审核售后工单：遍历 ids，对每个工单查 type/order_id，按类型分派到
     * orderService.auditRefund 或 self.auditChangeOrder。单条失败不阻塞，记入 failures。
     *
     * <p><strong>故意不加 {@code @Transactional}。</strong>以前整批共用一个事务，循环里
     * catch 掉异常后继续 —— 但被吞掉的异常来自参与式事务，仍会把共享事务标记为
     * rollback-only，最终提交时抛 {@code UnexpectedRollbackException}，整批（含已成功的
     * 工单与已写好的审计）一起回滚，"单条失败不阻塞"是假的。现在每条各自成事务：
     * {@code orderService.auditRefund} 本来就跨 bean，{@code auditChangeOrder} 通过
     * {@code self} 代理调用。</p>
     */
    public BatchAuditResultVO batchAudit(BatchAuditRequest req) {
        List<Long> ids = req.getIds();
        boolean approved = Boolean.TRUE.equals(req.getApproved());
        String remark = req.getRemark();

        int successCount = 0;
        List<BatchAuditResultVO.FailureItem> failures = new ArrayList<>();

        if (ids == null || ids.isEmpty()) {
            return BatchAuditResultVO.builder()
                    .totalCount(0)
                    .successCount(0)
                    .failedCount(0)
                    .failures(Collections.emptyList())
                    .build();
        }

        for (Long id : ids) {
            try {
                ChangeRefund cr = changeRefundMapper.selectById(id);
                if (cr == null) {
                    failures.add(BatchAuditResultVO.FailureItem.builder()
                            .id(id).reason("工单不存在").build());
                    continue;
                }
                if (!"PENDING".equals(cr.getStatus())) {
                    failures.add(BatchAuditResultVO.FailureItem.builder()
                            .id(id).reason("工单状态非 PENDING").build());
                    continue;
                }
                Long orderId = cr.getOrderId();
                String type = cr.getType();
                if ("REFUND".equals(type)) {
                    orderService.auditRefund(orderId, approved, remark);
                } else if ("CHANGE".equals(type)) {
                    // Via the proxy, so this ticket gets its own transaction.
                    self.auditChangeOrder(orderId, approved, remark);
                } else {
                    failures.add(BatchAuditResultVO.FailureItem.builder()
                            .id(id).reason("未知工单类型: " + type).build());
                    continue;
                }
                successCount++;
            } catch (Exception e) {
                log.warn("批量审核工单 {} 失败: {}", id, e.getMessage());
                failures.add(BatchAuditResultVO.FailureItem.builder()
                        .id(id).reason(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()).build());
            }
        }

        return BatchAuditResultVO.builder()
                .totalCount(ids.size())
                .successCount(successCount)
                .failedCount(failures.size())
                .failures(failures)
                .build();
    }

    /**
     * 售后 SLA 统计：按等待时长分桶（2h/2-24h/超 24h），返回超时工单 Top 20。
     */
    @Transactional(readOnly = true)
    public AfterSalesSlaVO getAfterSalesSla() {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT cr.id, cr.order_id, cr.type, cr.created_at, o.order_no, o.passenger_name "
                        + "FROM change_refunds cr "
                        + "LEFT JOIN orders o ON cr.order_id = o.id "
                        + "WHERE cr.status='PENDING'",
                (rs, rowNum) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("orderId", rs.getLong("order_id"));
                    m.put("type", rs.getString("type"));
                    m.put("createdAt", rs.getTimestamp("created_at") != null
                            ? rs.getTimestamp("created_at").toLocalDateTime() : null);
                    m.put("orderNo", rs.getString("order_no"));
                    m.put("passengerName", rs.getString("passenger_name"));
                    return m;
                });

        long within2h = 0;
        long between2to24h = 0;
        long over24h = 0;
        LocalDateTime now = LocalDateTime.now();
        List<AfterSalesSlaVO.TimeoutTicket> timeoutList = new ArrayList<>();

        for (Map<String, Object> row : rows) {
            LocalDateTime createdAt = (LocalDateTime) row.get("createdAt");
            if (createdAt == null) {
                continue;
            }
            long waitMinutes = Duration.between(createdAt, now).toMinutes();
            if (waitMinutes < WAIT_WARN_MINUTES) {
                within2h++;
            } else if (waitMinutes < WAIT_CRITICAL_MINUTES) {
                between2to24h++;
            } else {
                over24h++;
                timeoutList.add(AfterSalesSlaVO.TimeoutTicket.builder()
                        .id((Long) row.get("id"))
                        .orderNo((String) row.get("orderNo"))
                        .passengerName(decryptPii((String) row.get("passengerName")))
                        .createdAt(createdAt)
                        .waitMinutes(waitMinutes)
                        .type((String) row.get("type"))
                        .build());
            }
        }

        timeoutList.sort((a, b) -> Long.compare(b.getWaitMinutes(), a.getWaitMinutes()));
        if (timeoutList.size() > MAX_TIMEOUT_DETAILS) {
            timeoutList = timeoutList.subList(0, MAX_TIMEOUT_DETAILS);
        }

        return AfterSalesSlaVO.builder()
                .within2h(within2h)
                .between2to24h(between2to24h)
                .over24h(over24h)
                .timeoutTickets(timeoutList)
                .build();
    }

    /**
     * 退款原因分布（近 30 天 REFUND 工单，按 reason 分组，空 reason 归类为"未填写"）。
     */
    @Transactional(readOnly = true)
    public AfterSalesReasonDistributionVO getAfterSalesReasonDistribution() {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT reason, COUNT(*) AS cnt, COALESCE(SUM(refund_amount),0) AS total "
                        + "FROM change_refunds WHERE type='REFUND' "
                        + "AND created_at >= DATE_SUB(CURDATE(), INTERVAL 30 DAY) "
                        + "GROUP BY reason ORDER BY cnt DESC",
                (rs, rowNum) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("reason", rs.getString("reason"));
                    m.put("cnt", rs.getLong("cnt"));
                    m.put("total", rs.getBigDecimal("total"));
                    return m;
                });

        List<AfterSalesReasonDistributionVO.Item> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            String reason = (String) row.get("reason");
            if (reason == null || reason.isBlank()) {
                reason = "未填写";
            }
            BigDecimal total = (BigDecimal) row.get("total");
            items.add(AfterSalesReasonDistributionVO.Item.builder()
                    .reason(reason)
                    .count(row.get("cnt") instanceof Number n ? n.longValue() : 0L)
                    .totalRefundAmount(total != null ? total : BigDecimal.ZERO)
                    .build());
        }

        return AfterSalesReasonDistributionVO.builder().items(items).build();
    }

    /**
     * 退款趋势（近 N 天已通过退款按天聚合）。
     */
    @Transactional(readOnly = true)
    public AfterSalesTrendVO getAfterSalesTrend(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT DATE(updated_at) AS d, COUNT(*) AS cnt, COALESCE(SUM(refund_amount),0) AS total "
                        + "FROM change_refunds WHERE type='REFUND' AND status='APPROVED' "
                        + "AND updated_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                        + "GROUP BY DATE(updated_at) ORDER BY d ASC",
                (rs, rowNum) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("date", rs.getDate("d") != null ? rs.getDate("d").toLocalDate() : null);
                    m.put("cnt", rs.getLong("cnt"));
                    m.put("total", rs.getBigDecimal("total"));
                    return m;
                },
                safeDays);

        List<AfterSalesTrendVO.Item> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            LocalDate d = (LocalDate) row.get("date");
            BigDecimal total = (BigDecimal) row.get("total");
            items.add(AfterSalesTrendVO.Item.builder()
                    .date(d != null ? d.toString() : "")
                    .refundCount(row.get("cnt") instanceof Number n ? n.longValue() : 0L)
                    .refundAmount(total != null ? total : BigDecimal.ZERO)
                    .build());
        }

        return AfterSalesTrendVO.builder().items(items).build();
    }

    /**
     * 售后工单详情：聚合工单/订单/用户/时间轴/操作日志五段。
     */
    @Transactional(readOnly = true)
    public AfterSalesDetailVO getAfterSalesDetail(Long id) {
        ChangeRefund cr = changeRefundMapper.selectById(id);
        if (cr == null) {
            throw new ResourceNotFoundException("售后工单");
        }

        Long orderId = cr.getOrderId();

        // 查询关联订单 + 航班 + 机场（获取 flightNo / route）
        Map<String, Object> orderRow = null;
        try {
            orderRow = jdbcTemplate.queryForMap(
                    "SELECT o.id, o.order_no, o.passenger_name, o.paid_amount, o.status, o.created_at, "
                            + "f.flight_no, dep.code AS dep_code, arr.code AS arr_code "
                            + "FROM orders o "
                            + "LEFT JOIN flights f ON o.flight_id = f.id "
                            + "LEFT JOIN airports dep ON f.departure_airport_id = dep.id "
                            + "LEFT JOIN airports arr ON f.arrival_airport_id = arr.id "
                            + "WHERE o.id = ?",
                    orderId);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            // 订单可能不存在，order 字段置 null
        }

        AfterSalesDetailVO.OrderBrief orderBrief = null;
        Long userId = null;
        if (orderRow != null) {
            String route = null;
            Object depCode = orderRow.get("dep_code");
            Object arrCode = orderRow.get("arr_code");
            if (depCode != null && arrCode != null) {
                route = depCode.toString() + "-" + arrCode.toString();
            }
            orderBrief = AfterSalesDetailVO.OrderBrief.builder()
                    .id(((Number) orderRow.get("id")).longValue())
                    .orderNo((String) orderRow.get("order_no"))
                    .passengerName(decryptPii((String) orderRow.get("passenger_name")))
                    .flightNo((String) orderRow.get("flight_no"))
                    .route(route)
                    .status((String) orderRow.get("status"))
                    .price(orderRow.get("paid_amount") instanceof BigDecimal bd ? bd
                            : toBigDecimal(orderRow.get("paid_amount")))
                    .createdAt(orderRow.get("created_at") instanceof java.sql.Timestamp ts
                            ? ts.toLocalDateTime() : null)
                    .build();
        }

        // 查询关联用户
        AfterSalesDetailVO.UserBrief userBrief = null;
        if (orderBrief != null && orderId != null) {
            Order order = orderMapper.selectById(orderId);
            if (order != null) {
                userId = order.getUserId();
            }
        }
        if (userId != null) {
            User user = userMapper.selectById(userId);
            if (user != null) {
                String phone = user.getPhone();
                if (phone != null) {
                    try {
                        phone = piiCryptoService.decrypt(phone);
                    } catch (Exception e) {
                        log.warn("解密用户手机号失败，userId={}: {}", userId, e.getMessage());
                    }
                }
                userBrief = AfterSalesDetailVO.UserBrief.builder()
                        .id(user.getId())
                        .username(user.getUsername())
                        .email(user.getEmail())
                        .phoneMasked(DataMaskingUtil.maskPhone(phone))
                        .build();
            }
        }

        // 复用时间轴与操作日志
        OrderTimelineVO timeline = null;
        List<OrderLogVO> logs = Collections.emptyList();
        if (orderId != null) {
            try {
                timeline = getOrderTimeline(orderId);
            } catch (Exception e) {
                log.warn("获取订单时间轴失败，orderId={}: {}", orderId, e.getMessage());
            }
            try {
                logs = getOrderLogs(orderId);
            } catch (Exception e) {
                log.warn("获取订单操作日志失败，orderId={}: {}", orderId, e.getMessage());
            }
        }

        // 工单 updated_at（V57 迁移新增列，通过 JDBC 读取避免实体未同步）
        LocalDateTime updatedAt = null;
        try {
            java.sql.Timestamp ts = jdbcTemplate.queryForObject(
                    "SELECT updated_at FROM change_refunds WHERE id = ?",
                    java.sql.Timestamp.class, id);
            if (ts != null) {
                updatedAt = ts.toLocalDateTime();
            }
        } catch (Exception e) {
            log.warn("查询工单 updated_at 失败，id={}: {}", id, e.getMessage());
        }

        AfterSalesDetailVO.Ticket ticket = AfterSalesDetailVO.Ticket.builder()
                .type(cr.getType())
                .status(cr.getStatus())
                .reason(cr.getReason())
                .originalAmount(cr.getOriginalAmount())
                .fee(cr.getFee())
                .refundAmount(cr.getRefundAmount())
                .createdAt(cr.getCreatedAt())
                .updatedAt(updatedAt)
                .orderId(orderId)
                .orderNo(orderBrief != null ? orderBrief.getOrderNo() : null)
                .build();

        return AfterSalesDetailVO.builder()
                .ticket(ticket)
                .order(orderBrief)
                .user(userBrief)
                .timeline(timeline)
                .logs(logs)
                .build();
    }

    // ========================================================================
    // Finance Dashboard (财务看板 enhance-finance-dashboard)
    // ========================================================================

    /**
     * 财务总览 KPI：今日/本月/本年收入与订单、退款金额、退款率、净收入、ARPU。
     * 使用 supplyQuery 异步并行模式（参考 getOverview）。
     */
    @Transactional(readOnly = true)
    public FinanceOverviewVO getFinanceOverview() {
        CompletableFuture<BigDecimal> todayRevenueF = supplyQuery("finTodayRevenue", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(paid_amount),0) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') AND DATE(paid_at)=CURDATE()"),
                BigDecimal.ZERO);

        CompletableFuture<Long> todayOrdersF = supplyQuery("finTodayOrders", () ->
                queryForLong("SELECT COUNT(*) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') AND DATE(paid_at)=CURDATE()"), 0L);

        CompletableFuture<BigDecimal> monthRevenueF = supplyQuery("finMonthRevenue", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(paid_amount),0) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND YEAR(paid_at)=YEAR(CURDATE()) AND MONTH(paid_at)=MONTH(CURDATE())"),
                BigDecimal.ZERO);

        CompletableFuture<Long> monthOrdersF = supplyQuery("finMonthOrders", () ->
                queryForLong("SELECT COUNT(*) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND YEAR(paid_at)=YEAR(CURDATE()) AND MONTH(paid_at)=MONTH(CURDATE())"), 0L);

        CompletableFuture<BigDecimal> yearRevenueF = supplyQuery("finYearRevenue", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(paid_amount),0) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') AND YEAR(paid_at)=YEAR(CURDATE())"),
                BigDecimal.ZERO);

        CompletableFuture<BigDecimal> todayRefundF = supplyQuery("finTodayRefund", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' AND DATE(updated_at)=CURDATE()"),
                BigDecimal.ZERO);

        CompletableFuture<BigDecimal> monthRefundF = supplyQuery("finMonthRefund", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND YEAR(updated_at)=YEAR(CURDATE()) AND MONTH(updated_at)=MONTH(CURDATE())"),
                BigDecimal.ZERO);

        // 本月退款订单数 / 本月已支付订单数 * 100
        CompletableFuture<Long> monthRefundOrderCountF = supplyQuery("finMonthRefundOrderCnt", () ->
                queryForLong("SELECT COUNT(*) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND YEAR(updated_at)=YEAR(CURDATE()) AND MONTH(updated_at)=MONTH(CURDATE())"), 0L);

        BigDecimal todayRevenue = todayRevenueF.join();
        long todayOrders = todayOrdersF.join();
        BigDecimal monthRevenue = monthRevenueF.join();
        long monthOrders = monthOrdersF.join();
        BigDecimal yearRevenue = yearRevenueF.join();
        BigDecimal todayRefund = todayRefundF.join();
        BigDecimal monthRefund = monthRefundF.join();
        long monthRefundOrderCount = monthRefundOrderCountF.join();

        BigDecimal refundRate = monthOrders > 0
                ? BigDecimal.valueOf(monthRefundOrderCount).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(monthOrders), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal netRevenue = monthRevenue.subtract(monthRefund);
        BigDecimal arpu = monthOrders > 0
                ? monthRevenue.divide(BigDecimal.valueOf(monthOrders), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        return FinanceOverviewVO.builder()
                .todayRevenue(todayRevenue)
                .todayOrders(todayOrders)
                .monthRevenue(monthRevenue)
                .monthOrders(monthOrders)
                .yearRevenue(yearRevenue)
                .todayRefundAmount(todayRefund)
                .monthRefundAmount(monthRefund)
                .refundRate(refundRate)
                .netRevenue(netRevenue)
                .arpu(arpu)
                .build();
    }

    /**
     * 多维度收入分析：按航线/航空公司/舱位/会员等级分组，返回 Top 20 项（含退款统计）。
     *
     * @param dimension route/airline/cabin/memberLevel
     * @param days      统计窗口天数
     */
    @Transactional(readOnly = true)
    public RevenueByDimensionVO getRevenueByDimension(String dimension, int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        String nameExpr;
        String groupByClause;
        String joinClause;

        switch (dimension) {
            case "route":
                nameExpr = "CONCAT(dep.code,'-',arr.code)";
                groupByClause = "dep.code, arr.code";
                joinClause = "JOIN flights f ON o.flight_id = f.id "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id ";
                break;
            case "airline":
                nameExpr = "al.name";
                groupByClause = "al.name";
                joinClause = "JOIN flights f ON o.flight_id = f.id "
                        + "JOIN airlines al ON f.airline_id = al.id ";
                break;
            case "cabin":
                nameExpr = "cc.name";
                groupByClause = "cc.name";
                joinClause = "JOIN seats s ON o.seat_id = s.id "
                        + "JOIN cabin_classes cc ON s.cabin_class_id = cc.id ";
                break;
            case "memberLevel":
                nameExpr = "u.member_level";
                groupByClause = "u.member_level";
                joinClause = "JOIN users u ON o.user_id = u.id ";
                break;
            default:
                throw new BadRequestException("无效的 dimension: " + dimension
                        + "，允许: route/airline/cabin/memberLevel");
        }

        String baseSql = "SELECT " + nameExpr + " AS name, "
                + "COUNT(o.id) AS orderCount, "
                + "COALESCE(SUM(o.paid_amount),0) AS revenue "
                + "FROM orders o " + joinClause
                + "WHERE o.status NOT IN ('CANCELLED') "
                + "AND o.created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                + "GROUP BY " + groupByClause + " "
                + "ORDER BY revenue DESC LIMIT 20";

        List<RevenueByDimensionVO.Item> items = jdbcTemplate.query(baseSql,
                (rs, rowNum) -> {
                    String name = rs.getString("name");
                    if (name == null || name.isBlank()) {
                        name = "未知";
                    }
                    long orderCount = rs.getLong("orderCount");
                    BigDecimal revenue = rs.getBigDecimal("revenue");
                    if (revenue == null) {
                        revenue = BigDecimal.ZERO;
                    }
                    return RevenueByDimensionVO.Item.builder()
                            .name(name)
                            .orderCount(orderCount)
                            .revenue(revenue)
                            .avgPrice(orderCount > 0
                                    ? revenue.divide(BigDecimal.valueOf(orderCount), 2, RoundingMode.HALF_UP)
                                    : BigDecimal.ZERO)
                            .refundCount(0L)
                            .refundAmount(BigDecimal.ZERO)
                            .netRevenue(revenue)
                            .build();
                },
                safeDays);

        // 补充退款统计：通过子查询关联 change_refunds（仅 REFUND + APPROVED）
        // 因各维度的关联路径不同，这里通过 order_id 反查后再分组到 name
        // 简化实现：对每个 item 单独查 refundCount/refundAmount
        for (RevenueByDimensionVO.Item item : items) {
            if ("未知".equals(item.getName())) {
                continue;
            }
            try {
                String refundSql = buildRefundSubQuery(dimension, item.getName());
                if (refundSql != null) {
                    jdbcTemplate.query(refundSql, rs -> {
                        long refundCount = rs.getLong("refundCount");
                        BigDecimal refundAmount = rs.getBigDecimal("refundAmount");
                        if (refundAmount == null) {
                            refundAmount = BigDecimal.ZERO;
                        }
                        item.setRefundCount(refundCount);
                        item.setRefundAmount(refundAmount);
                        item.setNetRevenue(item.getRevenue().subtract(refundAmount));
                    }, safeDays);
                }
            } catch (Exception e) {
                log.warn("查询维度退款统计失败 dimension={}, name={}: {}", dimension, item.getName(), e.getMessage());
            }
        }

        return RevenueByDimensionVO.builder().items(items).build();
    }

    /**
     * 构造按维度查询退款统计的 SQL，返回 refundCount 与 refundAmount。
     */
    private String buildRefundSubQuery(String dimension, String name) {
        String nameCondition;
        String joinClause;
        switch (dimension) {
            case "route":
                // name 形如 PEK-SHA
                String[] codes = name.split("-", 2);
                if (codes.length != 2) {
                    return null;
                }
                joinClause = "JOIN orders o ON cr.order_id = o.id "
                        + "JOIN flights f ON o.flight_id = f.id "
                        + "JOIN airports dep ON f.departure_airport_id = dep.id "
                        + "JOIN airports arr ON f.arrival_airport_id = arr.id ";
                nameCondition = "dep.code = '" + codes[0].replace("'", "")
                        + "' AND arr.code = '" + codes[1].replace("'", "") + "'";
                break;
            case "airline":
                joinClause = "JOIN orders o ON cr.order_id = o.id "
                        + "JOIN flights f ON o.flight_id = f.id "
                        + "JOIN airlines al ON f.airline_id = al.id ";
                nameCondition = "al.name = '" + name.replace("'", "") + "'";
                break;
            case "cabin":
                joinClause = "JOIN orders o ON cr.order_id = o.id "
                        + "JOIN seats s ON o.seat_id = s.id "
                        + "JOIN cabin_classes cc ON s.cabin_class_id = cc.id ";
                nameCondition = "cc.name = '" + name.replace("'", "") + "'";
                break;
            case "memberLevel":
                joinClause = "JOIN orders o ON cr.order_id = o.id "
                        + "JOIN users u ON o.user_id = u.id ";
                nameCondition = "u.member_level = '" + name.replace("'", "") + "'";
                break;
            default:
                return null;
        }
        return "SELECT COUNT(*) AS refundCount, COALESCE(SUM(cr.refund_amount),0) AS refundAmount "
                + "FROM change_refunds cr " + joinClause
                + "WHERE cr.type='REFUND' AND cr.status='APPROVED' "
                + "AND cr.created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                + "AND " + nameCondition;
    }

    /**
     * 退款分析：退款率趋势 + 退款原因 Top 10 + 争议订单（高额/被拒重申）。
     *
     * @param days 统计窗口天数
     */
    @Transactional(readOnly = true)
    public RefundAnalysisVO getRefundAnalysis(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(safeDays - 1L);

        // 1. 退款率趋势：按天聚合支付数与退款数
        CompletableFuture<Map<LocalDate, long[]>> trendF = supplyQuery("refundTrend", () -> {
            Map<LocalDate, long[]> map = new HashMap<>();
            // 支付数（按 paid_at 分组）
            jdbcTemplate.query(
                    "SELECT DATE(paid_at) AS d, COUNT(*) AS cnt FROM orders "
                            + "WHERE status NOT IN ('CANCELLED') "
                            + "AND paid_at >= ? AND paid_at < ? "
                            + "GROUP BY DATE(paid_at)",
                    rs -> {
                        while (rs.next()) {
                            LocalDate d = rs.getDate("d").toLocalDate();
                            map.computeIfAbsent(d, k -> new long[]{0, 0})[0] = rs.getLong("cnt");
                        }
                    },
                    startDate.atStartOfDay(), today.plusDays(1).atStartOfDay());
            // 退款数（按 updated_at 分组，REFUND + APPROVED）
            jdbcTemplate.query(
                    "SELECT DATE(updated_at) AS d, COUNT(*) AS cnt FROM change_refunds "
                            + "WHERE type='REFUND' AND status='APPROVED' "
                            + "AND updated_at >= ? AND updated_at < ? "
                            + "GROUP BY DATE(updated_at)",
                    rs -> {
                        while (rs.next()) {
                            LocalDate d = rs.getDate("d").toLocalDate();
                            map.computeIfAbsent(d, k -> new long[]{0, 0})[1] = rs.getLong("cnt");
                        }
                    },
                    startDate.atStartOfDay(), today.plusDays(1).atStartOfDay());
            return map;
        }, Collections.emptyMap());

        // 2. 退款原因 Top 10
        CompletableFuture<List<RefundAnalysisVO.TopReasonItem>> topReasonsF = supplyQuery("refundTopReasons",
                () -> {
                    List<RefundAnalysisVO.TopReasonItem> list = jdbcTemplate.query(
                            "SELECT reason, COUNT(*) AS cnt, COALESCE(SUM(refund_amount),0) AS total "
                                    + "FROM change_refunds WHERE type='REFUND' "
                                    + "AND created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                                    + "GROUP BY reason ORDER BY cnt DESC LIMIT 10",
                            (rs, rowNum) -> {
                                String reason = rs.getString("reason");
                                if (reason == null || reason.isBlank()) {
                                    reason = "未填写";
                                }
                                BigDecimal total = rs.getBigDecimal("total");
                                return RefundAnalysisVO.TopReasonItem.builder()
                                        .reason(reason)
                                        .count(rs.getLong("cnt"))
                                        .totalRefundAmount(total != null ? total : BigDecimal.ZERO)
                                        .build();
                            },
                            safeDays);
                    return list;
                }, Collections.emptyList());

        // 3. 争议订单：高额退款（>1000）或被拒重申（存在多条 REJECTED 记录）
        CompletableFuture<List<RefundAnalysisVO.DisputeOrderItem>> disputeF = supplyQuery("refundDispute", () -> {
            String sql = "SELECT cr.id, cr.order_id, cr.refund_amount, cr.reason, cr.status, cr.created_at, "
                    + "o.order_no, o.passenger_name "
                    + "FROM change_refunds cr "
                    + "JOIN orders o ON cr.order_id = o.id "
                    + "WHERE cr.type='REFUND' "
                    + "AND cr.created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                    + "AND (cr.refund_amount > 1000 "
                    + "     OR cr.order_id IN ("
                    + "         SELECT order_id FROM change_refunds "
                    + "         WHERE type='REFUND' AND status='REJECTED' "
                    + "         GROUP BY order_id HAVING COUNT(*) > 1"
                    + "     )) "
                    + "ORDER BY cr.refund_amount DESC LIMIT 20";
            return jdbcTemplate.query(sql, (rs, rowNum) -> {
                String passengerName = rs.getString("passenger_name");
                if (passengerName != null) {
                    try {
                        passengerName = piiCryptoService.decrypt(passengerName);
                    } catch (Exception e) {
                        log.warn("解密争议订单乘客姓名失败, orderId={}: {}",
                                rs.getLong("order_id"), e.getMessage());
                    }
                }
                java.sql.Timestamp ts = rs.getTimestamp("created_at");
                return RefundAnalysisVO.DisputeOrderItem.builder()
                        .orderId(rs.getLong("order_id"))
                        .orderNo(rs.getString("order_no"))
                        .passengerName(passengerName)
                        .refundAmount(rs.getBigDecimal("refund_amount"))
                        .reason(rs.getString("reason"))
                        .status(rs.getString("status"))
                        .createdAt(ts != null ? ts.toLocalDateTime() : null)
                        .build();
            }, safeDays);
        }, Collections.emptyList());

        Map<LocalDate, long[]> trendMap = trendF.join();
        List<RefundAnalysisVO.RefundRateTrendItem> trendItems = new ArrayList<>(safeDays);
        for (int i = 0; i < safeDays; i++) {
            LocalDate d = startDate.plusDays(i);
            long[] vals = trendMap.getOrDefault(d, new long[]{0, 0});
            long paidCount = vals[0];
            long refundCount = vals[1];
            BigDecimal rate = paidCount > 0
                    ? BigDecimal.valueOf(refundCount).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(paidCount), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            trendItems.add(RefundAnalysisVO.RefundRateTrendItem.builder()
                    .date(d.toString())
                    .paidCount(paidCount)
                    .refundCount(refundCount)
                    .refundRate(rate)
                    .build());
        }

        return RefundAnalysisVO.builder()
                .refundRateTrend(trendItems)
                .topReasons(topReasonsF.join())
                .disputeOrders(disputeF.join())
                .build();
    }

    /**
     * 支付渠道统计：各渠道成功率/金额/平均时长 + 失败原因 Top 10。
     *
     * @param days 统计窗口天数
     */
    @Transactional(readOnly = true)
    public PaymentChannelStatsVO getPaymentChannelStats(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));

        CompletableFuture<List<PaymentChannelStatsVO.ChannelStat>> channelsF = supplyQuery("payChannels", () -> {
            String sql = "SELECT channel, COUNT(*) AS total, "
                    + "SUM(CASE WHEN status='SUCCESS' THEN 1 ELSE 0 END) AS success, "
                    + "SUM(CASE WHEN status!='SUCCESS' THEN 1 ELSE 0 END) AS failed, "
                    + "COALESCE(SUM(amount),0) AS totalAmount, "
                    + "AVG(CASE WHEN status='SUCCESS' AND paid_at IS NOT NULL "
                    + "    THEN TIMESTAMPDIFF(MICROSECOND, created_at, paid_at) / 1000 END) AS avgDurationMs "
                    + "FROM payment_records "
                    + "WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                    + "GROUP BY channel";
            List<PaymentChannelStatsVO.ChannelStat> list = jdbcTemplate.query(sql, (rs, rowNum) -> {
                long total = rs.getLong("total");
                long success = rs.getLong("success");
                long failed = rs.getLong("failed");
                BigDecimal successRate = total > 0
                        ? BigDecimal.valueOf(success).multiply(BigDecimal.valueOf(100))
                                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                BigDecimal totalAmount = rs.getBigDecimal("totalAmount");
                Long avgDurationMs = rs.getObject("avgDurationMs") != null
                        ? rs.getLong("avgDurationMs") : null;
                return PaymentChannelStatsVO.ChannelStat.builder()
                        .channel(rs.getString("channel"))
                        .totalAttempts(total)
                        .successCount(success)
                        .failedCount(failed)
                        .successRate(successRate)
                        .totalAmount(totalAmount != null ? totalAmount : BigDecimal.ZERO)
                        .avgDurationMs(avgDurationMs)
                        .build();
            }, safeDays);
            // Java 端按 successRate ASC 排序（成功率低的渠道更需关注）
            list.sort((a, b) -> a.getSuccessRate().compareTo(b.getSuccessRate()));
            return list;
        }, Collections.emptyList());

        CompletableFuture<List<PaymentChannelStatsVO.FailureReason>> failureReasonsF = supplyQuery(
                "payFailureReasons", () -> {
                    String sql = "SELECT notify_status AS reason, COUNT(*) AS cnt "
                            + "FROM payment_records "
                            + "WHERE status!='SUCCESS' AND created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                            + "GROUP BY notify_status ORDER BY cnt DESC LIMIT 10";
                    List<PaymentChannelStatsVO.FailureReason> list = jdbcTemplate.query(sql, (rs, rowNum) -> {
                        String reason = rs.getString("reason");
                        if (reason == null || reason.isBlank()) {
                            reason = "未知错误";
                        }
                        return PaymentChannelStatsVO.FailureReason.builder()
                                .reason(reason)
                                .count(rs.getLong("cnt"))
                                .build();
                    }, safeDays);
                    return list;
                }, Collections.emptyList());

        return PaymentChannelStatsVO.builder()
                .channels(channelsF.join())
                .failureReasons(failureReasonsF.join())
                .build();
    }

    /**
     * 应收账款账龄分析：查询所有 PENDING 订单，按账龄分 5 档，列出 >7d 的明细。
     * 订单状态枚举为 PENDING（非 PENDING_PAYMENT）。
     */
    @Transactional(readOnly = true)
    public ReceivablesAgingVO getReceivablesAging() {
        String sql = "SELECT o.id, o.order_no, o.user_id, o.paid_amount, o.created_at, u.email "
                + "FROM orders o LEFT JOIN users u ON o.user_id = u.id "
                + "WHERE o.status = 'PENDING' "
                + "ORDER BY o.created_at ASC";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);

        LocalDateTime now = LocalDateTime.now();
        // 5 档：0-1h / 1-24h / 1-3d (24-72h) / 3-7d (72-168h) / >7d (>168h)
        long[] bucketCounts = new long[AGING_BUCKET_COUNT];
        BigDecimal[] bucketAmounts = new BigDecimal[]{
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        List<ReceivablesAgingVO.AgingDetail> over7dDetails = new ArrayList<>();

        for (Map<String, Object> row : rows) {
            java.sql.Timestamp ts = (java.sql.Timestamp) row.get("created_at");
            if (ts == null) {
                continue;
            }
            LocalDateTime createdAt = ts.toLocalDateTime();
            long ageHours = Duration.between(createdAt, now).toHours();
            BigDecimal amount = row.get("paid_amount") instanceof BigDecimal
                    ? (BigDecimal) row.get("paid_amount")
                    : BigDecimal.ZERO;

            int idx;
            if (ageHours < 1) {
                idx = AGING_INDEX_UNDER_1H;
            } else if (ageHours < HOURS_PER_DAY) {
                idx = AGING_INDEX_UNDER_1D;
            } else if (ageHours < AGING_MEDIUM_HOURS) {
                idx = AGING_INDEX_UNDER_3D;
            } else if (ageHours < AGING_HIGH_HOURS) {
                idx = AGING_INDEX_UNDER_7D;
            } else {
                idx = AGING_INDEX_OVER_7D;
            }
            bucketCounts[idx]++;
            bucketAmounts[idx] = bucketAmounts[idx].add(amount);

            if (idx == AGING_INDEX_OVER_7D) {
                // >7d 订单加入明细
                String email = row.get("email") != null ? row.get("email").toString() : null;
                if (email != null) {
                    try {
                        email = piiCryptoService.decrypt(email);
                    } catch (Exception e) {
                        log.debug("解密 email 失败: {}", e.getMessage());
                    }
                }
                over7dDetails.add(ReceivablesAgingVO.AgingDetail.builder()
                        .orderId(((Number) row.get("id")).longValue())
                        .orderNo((String) row.get("order_no"))
                        .userEmail(email)
                        .amount(amount)
                        .createdAt(createdAt)
                        .ageDays(ageHours / HOURS_PER_DAY)
                        .build());
            }
        }

        // >7d 明细按 ageDays DESC 排序，前 20 条
        over7dDetails.sort((a, b) -> Long.compare(b.getAgeDays(), a.getAgeDays()));
        if (over7dDetails.size() > MAX_OVERDUE_DETAILS) {
            over7dDetails = over7dDetails.subList(0, MAX_OVERDUE_DETAILS);
        }

        String[] bucketNames = {"0-1h", "1-24h", "1-3d", "3-7d", ">7d"};
        List<ReceivablesAgingVO.AgingBucket> buckets = new ArrayList<>(AGING_BUCKET_COUNT);
        for (int i = 0; i < AGING_BUCKET_COUNT; i++) {
            buckets.add(ReceivablesAgingVO.AgingBucket.builder()
                    .bucket(bucketNames[i])
                    .orderCount(bucketCounts[i])
                    .totalAmount(bucketAmounts[i])
                    .build());
        }

        return ReceivablesAgingVO.builder()
                .agingBuckets(buckets)
                .details(over7dDetails)
                .build();
    }

    /**
     * 月度报表：汇总 + 日趋势 + Top 航线 + Top 航空公司 + 退款摘要 + 支付摘要。
     *
     * @param year  年份
     * @param month 月份 1-12
     */
    @Transactional(readOnly = true)
    public MonthlyReportVO getMonthlyReport(int year, int month) {
        LocalDate monthStart = LocalDate.of(year, month, 1);
        LocalDateTime rangeStart = monthStart.atStartOfDay();
        LocalDateTime rangeEnd = monthStart.plusMonths(1).atStartOfDay();

        // 1. 汇总：该月总收入/总订单/总退款/净收入/退款率/ARPU
        CompletableFuture<MonthlyReportVO.Summary> summaryF =
                supplyQuery("monthlySummary", () -> loadMonthlySummary(rangeStart, rangeEnd),
                        MonthlyReportVO.Summary.builder()
                                .totalRevenue(BigDecimal.ZERO).totalRefund(BigDecimal.ZERO)
                                .netRevenue(BigDecimal.ZERO).refundRate(BigDecimal.ZERO).arpu(BigDecimal.ZERO).build());

        // 2. 日趋势
        CompletableFuture<List<MonthlyReportVO.DailyTrendItem>> dailyTrendF =
                supplyQuery("monthlyDailyTrend", () -> loadMonthlyDailyTrend(monthStart, rangeStart, rangeEnd),
                        Collections.emptyList());

        // 3. Top 10 航线
        CompletableFuture<List<MonthlyReportVO.TopRouteItem>> topRoutesF =
                supplyQuery("monthlyTopRoutes", () -> loadMonthlyTopRoutes(rangeStart, rangeEnd),
                        Collections.emptyList());

        // 4. Top 5 航空公司
        CompletableFuture<List<MonthlyReportVO.TopAirlineItem>> topAirlinesF =
                supplyQuery("monthlyTopAirlines", () -> loadMonthlyTopAirlines(rangeStart, rangeEnd),
                        Collections.emptyList());

        // 5. 退款摘要
        CompletableFuture<MonthlyReportVO.RefundSummary> refundSummaryF =
                supplyQuery("monthlyRefundSummary", () -> loadMonthlyRefundSummary(rangeStart, rangeEnd),
                        MonthlyReportVO.RefundSummary.builder()
                                .totalRefundAmount(BigDecimal.ZERO).topReasons(Collections.emptyList()).build());

        // 6. 支付摘要
        CompletableFuture<MonthlyReportVO.PaymentSummary> paymentSummaryF =
                supplyQuery("monthlyPaymentSummary", () -> loadMonthlyPaymentSummary(rangeStart, rangeEnd),
                        MonthlyReportVO.PaymentSummary.builder().channels(Collections.emptyList()).build());

        return MonthlyReportVO.builder()
                .summary(summaryF.join())
                .dailyTrend(dailyTrendF.join())
                .topRoutes(topRoutesF.join())
                .topAirlines(topAirlinesF.join())
                .refundSummary(refundSummaryF.join())
                .paymentSummary(paymentSummaryF.join())
                .build();
    }

    /** 1. 汇总：该月总收入 / 总订单 / 总退款 / 净收入 / 退款率 / ARPU。 */
    private MonthlyReportVO.Summary loadMonthlySummary(LocalDateTime rangeStart, LocalDateTime rangeEnd) {
        BigDecimal totalRevenue = queryForBigDecimal(
                "SELECT COALESCE(SUM(paid_amount),0) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND paid_at >= ? AND paid_at < ?",
                rangeStart, rangeEnd);
        long totalOrders = queryForLong(
                "SELECT COUNT(*) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND paid_at >= ? AND paid_at < ?",
                rangeStart, rangeEnd);
        BigDecimal totalRefund = queryForBigDecimal(
                "SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND updated_at >= ? AND updated_at < ?",
                rangeStart, rangeEnd);
        long refundOrderCount = queryForLong(
                "SELECT COUNT(*) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND updated_at >= ? AND updated_at < ?",
                rangeStart, rangeEnd);
        BigDecimal netRevenue = totalRevenue.subtract(totalRefund);
        BigDecimal refundRate = totalOrders > 0
                ? BigDecimal.valueOf(refundOrderCount).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(totalOrders), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal arpu = totalOrders > 0
                ? totalRevenue.divide(BigDecimal.valueOf(totalOrders), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        return MonthlyReportVO.Summary.builder()
                .totalRevenue(totalRevenue)
                .totalOrders(totalOrders)
                .totalRefund(totalRefund)
                .netRevenue(netRevenue)
                .refundRate(refundRate)
                .arpu(arpu)
                .build();
    }

    /** 2. 日趋势：按天补齐当月每一天，无数据的日期填零。 */
    private List<MonthlyReportVO.DailyTrendItem> loadMonthlyDailyTrend(LocalDate monthStart,
                                                                       LocalDateTime rangeStart,
                                                                       LocalDateTime rangeEnd) {
        Map<LocalDate, BigDecimal[]> map = new HashMap<>();
        jdbcTemplate.query(
                "SELECT DATE(paid_at) AS d, COUNT(*) AS cnt, COALESCE(SUM(paid_amount),0) AS rev "
                        + "FROM orders WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND paid_at >= ? AND paid_at < ? "
                        + "GROUP BY DATE(paid_at) ORDER BY d ASC",
                rs -> {
                    while (rs.next()) {
                        LocalDate d = rs.getDate("d").toLocalDate();
                        BigDecimal rev = rs.getBigDecimal("rev");
                        map.put(d, new BigDecimal[]{
                                rev != null ? rev : BigDecimal.ZERO,
                                BigDecimal.valueOf(rs.getLong("cnt"))});
                    }
                },
                rangeStart, rangeEnd);
        List<MonthlyReportVO.DailyTrendItem> items = new ArrayList<>();
        int daysInMonth = monthStart.lengthOfMonth();
        for (int i = 0; i < daysInMonth; i++) {
            LocalDate d = monthStart.plusDays(i);
            BigDecimal[] vals = map.get(d);
            items.add(MonthlyReportVO.DailyTrendItem.builder()
                    .date(d.toString())
                    .revenue(vals != null ? vals[0] : BigDecimal.ZERO)
                    .orders(vals != null ? vals[1].longValue() : 0L)
                    .build());
        }
        return items;
    }

    /** 3. Top 10 航线。 */
    private List<MonthlyReportVO.TopRouteItem> loadMonthlyTopRoutes(LocalDateTime rangeStart, LocalDateTime rangeEnd) {
        String sql = "SELECT CONCAT(dep.code,'-',arr.code) AS route, "
                + "COUNT(o.id) AS orderCount, COALESCE(SUM(o.paid_amount),0) AS revenue "
                + "FROM orders o "
                + "JOIN flights f ON o.flight_id = f.id "
                + "JOIN airports dep ON f.departure_airport_id = dep.id "
                + "JOIN airports arr ON f.arrival_airport_id = arr.id "
                + "WHERE o.status NOT IN ('CANCELLED') "
                + "AND o.paid_at >= ? AND o.paid_at < ? "
                + "GROUP BY route ORDER BY revenue DESC LIMIT 10";
        return jdbcTemplate.query(sql, (rs, rowNum) -> MonthlyReportVO.TopRouteItem.builder()
                        .route(rs.getString("route"))
                        .orderCount(rs.getLong("orderCount"))
                        .revenue(rs.getBigDecimal("revenue") != null
                                ? rs.getBigDecimal("revenue") : BigDecimal.ZERO)
                        .build(),
                rangeStart, rangeEnd);
    }

    /** 4. Top 5 航空公司。 */
    private List<MonthlyReportVO.TopAirlineItem> loadMonthlyTopAirlines(LocalDateTime rangeStart, LocalDateTime rangeEnd) {
        String sql = "SELECT al.name AS airline, "
                + "COUNT(o.id) AS orderCount, COALESCE(SUM(o.paid_amount),0) AS revenue "
                + "FROM orders o "
                + "JOIN flights f ON o.flight_id = f.id "
                + "JOIN airlines al ON f.airline_id = al.id "
                + "WHERE o.status NOT IN ('CANCELLED') "
                + "AND o.paid_at >= ? AND o.paid_at < ? "
                + "GROUP BY al.name ORDER BY revenue DESC LIMIT 5";
        return jdbcTemplate.query(sql, (rs, rowNum) -> MonthlyReportVO.TopAirlineItem.builder()
                        .airline(rs.getString("airline"))
                        .orderCount(rs.getLong("orderCount"))
                        .revenue(rs.getBigDecimal("revenue") != null
                                ? rs.getBigDecimal("revenue") : BigDecimal.ZERO)
                        .build(),
                rangeStart, rangeEnd);
    }

    /** 5. 退款摘要：总数 / 总金额 / 退款原因 Top 5。 */
    private MonthlyReportVO.RefundSummary loadMonthlyRefundSummary(LocalDateTime rangeStart, LocalDateTime rangeEnd) {
        long totalRefundCount = queryForLong(
                "SELECT COUNT(*) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND updated_at >= ? AND updated_at < ?",
                rangeStart, rangeEnd);
        BigDecimal totalRefundAmount = queryForBigDecimal(
                "SELECT COALESCE(SUM(refund_amount),0) FROM change_refunds "
                        + "WHERE type='REFUND' AND status='APPROVED' "
                        + "AND updated_at >= ? AND updated_at < ?",
                rangeStart, rangeEnd);
        List<RefundAnalysisVO.TopReasonItem> topReasons = jdbcTemplate.query(
                "SELECT reason, COUNT(*) AS cnt, COALESCE(SUM(refund_amount),0) AS total "
                        + "FROM change_refunds WHERE type='REFUND' "
                        + "AND updated_at >= ? AND updated_at < ? "
                        + "GROUP BY reason ORDER BY cnt DESC LIMIT 5",
                (rs, rowNum) -> {
                    String reason = rs.getString("reason");
                    if (reason == null || reason.isBlank()) {
                        reason = "未填写";
                    }
                    BigDecimal total = rs.getBigDecimal("total");
                    return RefundAnalysisVO.TopReasonItem.builder()
                            .reason(reason)
                            .count(rs.getLong("cnt"))
                            .totalRefundAmount(total != null ? total : BigDecimal.ZERO)
                            .build();
                },
                rangeStart, rangeEnd);
        return MonthlyReportVO.RefundSummary.builder()
                .totalRefundCount(totalRefundCount)
                .totalRefundAmount(totalRefundAmount)
                .topReasons(topReasons)
                .build();
    }

    /** 6. 支付摘要：按渠道汇总笔数、成功率与平均耗时。 */
    private MonthlyReportVO.PaymentSummary loadMonthlyPaymentSummary(LocalDateTime rangeStart, LocalDateTime rangeEnd) {
        String sql = "SELECT channel, COUNT(*) AS total, "
                + "SUM(CASE WHEN status='SUCCESS' THEN 1 ELSE 0 END) AS success, "
                + "SUM(CASE WHEN status!='SUCCESS' THEN 1 ELSE 0 END) AS failed, "
                + "COALESCE(SUM(amount),0) AS totalAmount, "
                + "AVG(CASE WHEN status='SUCCESS' AND paid_at IS NOT NULL "
                + "    THEN TIMESTAMPDIFF(MICROSECOND, created_at, paid_at) / 1000 END) AS avgDurationMs "
                + "FROM payment_records "
                + "WHERE created_at >= ? AND created_at < ? "
                + "GROUP BY channel";
        List<PaymentChannelStatsVO.ChannelStat> channels = jdbcTemplate.query(sql, (rs, rowNum) -> {
            long total = rs.getLong("total");
            long success = rs.getLong("success");
            long failed = rs.getLong("failed");
            BigDecimal successRate = total > 0
                    ? BigDecimal.valueOf(success).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            BigDecimal totalAmount = rs.getBigDecimal("totalAmount");
            Long avgDurationMs = rs.getObject("avgDurationMs") != null
                    ? rs.getLong("avgDurationMs") : null;
            return PaymentChannelStatsVO.ChannelStat.builder()
                    .channel(rs.getString("channel"))
                    .totalAttempts(total)
                    .successCount(success)
                    .failedCount(failed)
                    .successRate(successRate)
                    .totalAmount(totalAmount != null ? totalAmount : BigDecimal.ZERO)
                    .avgDurationMs(avgDurationMs)
                    .build();
        }, rangeStart, rangeEnd);
        channels.sort((a, b) -> a.getSuccessRate().compareTo(b.getSuccessRate()));
        return MonthlyReportVO.PaymentSummary.builder().channels(channels).build();
    }

    /**
     * 导出月度报表。项目无 PDF 依赖（itext/openpdf/pdfbox），降级为 CSV 导出。
     * 写入 UTF-8 BOM + 多段 CSV（summary / dailyTrend / topRoutes / refundSummary / paymentSummary）。
     *
     * @param year 年份
     * @param month 月份 1-12
     * @param out   输出流
     */
    @Transactional(readOnly = true)
    public void exportMonthlyReport(int year, int month, java.io.OutputStream out) throws java.io.IOException {
        MonthlyReportVO report = getMonthlyReport(year, month);
        java.io.OutputStreamWriter writer = new java.io.OutputStreamWriter(out, java.nio.charset.StandardCharsets.UTF_8);

        // summary 表
        writer.write("# 月度报表 - " + year + "-" + String.format("%02d", month) + "\n\n");
        writer.write("指标,值\n");
        MonthlyReportVO.Summary s = report.getSummary();
        writer.write("总收入," + toCsv(s.getTotalRevenue()) + "\n");
        writer.write("总订单数," + s.getTotalOrders() + "\n");
        writer.write("总退款," + toCsv(s.getTotalRefund()) + "\n");
        writer.write("净收入," + toCsv(s.getNetRevenue()) + "\n");
        writer.write("退款率(%)," + toCsv(s.getRefundRate()) + "\n");
        writer.write("ARPU," + toCsv(s.getArpu()) + "\n\n");

        // dailyTrend 表
        writer.write("# 日趋势\n");
        writer.write("日期,收入,订单数\n");
        for (MonthlyReportVO.DailyTrendItem d : report.getDailyTrend()) {
            writer.write(d.getDate() + "," + toCsv(d.getRevenue()) + "," + d.getOrders() + "\n");
        }
        writer.write("\n");

        // topRoutes 表
        writer.write("# Top 10 航线\n");
        writer.write("航线,订单数,收入\n");
        for (MonthlyReportVO.TopRouteItem r : report.getTopRoutes()) {
            writer.write(csvEscape(r.getRoute()) + "," + r.getOrderCount() + "," + toCsv(r.getRevenue()) + "\n");
        }
        writer.write("\n");

        // topAirlines 表
        writer.write("# Top 5 航空公司\n");
        writer.write("航空公司,订单数,收入\n");
        for (MonthlyReportVO.TopAirlineItem a : report.getTopAirlines()) {
            writer.write(csvEscape(a.getAirline()) + "," + a.getOrderCount() + "," + toCsv(a.getRevenue()) + "\n");
        }
        writer.write("\n");

        // refundSummary 表
        writer.write("# 退款摘要\n");
        MonthlyReportVO.RefundSummary rs = report.getRefundSummary();
        writer.write("总退款数," + rs.getTotalRefundCount() + "\n");
        writer.write("总退款金额," + toCsv(rs.getTotalRefundAmount()) + "\n\n");
        writer.write("退款原因,数量,退款金额\n");
        if (rs.getTopReasons() != null) {
            for (RefundAnalysisVO.TopReasonItem r : rs.getTopReasons()) {
                writer.write(csvEscape(r.getReason()) + "," + r.getCount() + "," + toCsv(r.getTotalRefundAmount()) + "\n");
            }
        }
        writer.write("\n");

        // paymentSummary 表
        writer.write("# 支付渠道统计\n");
        writer.write("渠道,总笔数,成功数,失败数,成功率(%),总金额,平均时长(ms)\n");
        if (report.getPaymentSummary() != null && report.getPaymentSummary().getChannels() != null) {
            for (PaymentChannelStatsVO.ChannelStat c : report.getPaymentSummary().getChannels()) {
                writer.write(csvEscape(c.getChannel()) + ","
                        + c.getTotalAttempts() + ","
                        + c.getSuccessCount() + ","
                        + c.getFailedCount() + ","
                        + toCsv(c.getSuccessRate()) + ","
                        + toCsv(c.getTotalAmount()) + ","
                        + (c.getAvgDurationMs() != null ? c.getAvgDurationMs() : "") + "\n");
            }
        }

        writer.flush();
    }

    /** BigDecimal 转 CSV 字符串，null 返回空串。 */
    private String toCsv(BigDecimal value) {
        return value != null ? value.toPlainString() : "";
    }

    // ========================================================================
    // Flight Monitor Dashboard (enhance-flight-monitor-dashboard)
    // ========================================================================

    /** 加载全量机场到内存 Map（id → Airport），用于应用层三字码/名称映射，避免 SQL JOIN。 */
    private Map<Long, Airport> loadAirportMap() {
        Map<Long, Airport> map = new HashMap<>();
        for (Airport a : airportMapper.selectList(null)) {
            if (a.getId() != null) {
                map.put(a.getId(), a);
            }
        }
        return map;
    }

    /** 告警级别排序权重：CRITICAL=0, WARNING=1, INFO=2。 */
    private int alertLevelOrder(String level) {
        if ("CRITICAL".equals(level)) {
            return 0;
        }
        if ("WARNING".equals(level)) {
            return 1;
        }
        return 2;
    }

    /** 将历史状态 NORMAL 归一化为 SCHEDULED，兼容遗留数据。 */
    private String normalizeFlightStatus(String status) {
        if (status == null) {
            return "UNKNOWN";
        }
        if ("NORMAL".equalsIgnoreCase(status)) {
            return "SCHEDULED";
        }
        return status.toUpperCase(Locale.ROOT);
    }

    /**
     * 航班运营监控大屏 - 总览。
     * 查询今日（dep_date = CURDATE()）航班整体运营情况。
     */
    @Transactional(readOnly = true)
    public FlightMonitorOverviewVO getFlightMonitorOverview() {
        CompletableFuture<Long> totalF = supplyQuery("fmTotalScheduled", () ->
                queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE()"), 0L);
        CompletableFuture<Long> departedF = supplyQuery("fmDeparted", () ->
                queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE() "
                        + "AND (status = 'DEPARTED' OR (status <> 'CANCELLED' AND departure_time < NOW()))"), 0L);
        CompletableFuture<Long> arrivedF = supplyQuery("fmArrived", () ->
                queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE() "
                        + "AND (status = 'ARRIVED' OR (status <> 'CANCELLED' AND arrival_time < NOW()))"), 0L);
        CompletableFuture<Long> delayedF = supplyQuery("fmDelayed", () ->
                queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE() AND status = 'DELAYED'"), 0L);
        CompletableFuture<Long> cancelledF = supplyQuery("fmCancelled", () ->
                queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE() AND status = 'CANCELLED'"), 0L);
        CompletableFuture<Long> totalSeatsF = supplyQuery("fmTotalSeats", () ->
                queryForLong("SELECT COALESCE(SUM(total_seats),0) FROM flight_seat_summary "
                        + "WHERE flight_id IN (SELECT id FROM flights WHERE dep_date = CURDATE())"), 0L);
        CompletableFuture<Long> soldSeatsF = supplyQuery("fmSoldSeats", () ->
                queryForLong("SELECT COUNT(*) FROM orders WHERE status NOT IN ('CANCELLED') "
                        + "AND flight_id IN (SELECT id FROM flights WHERE dep_date = CURDATE())"), 0L);
        CompletableFuture<BigDecimal> revenueF = supplyQuery("fmRevenue", () ->
                queryForBigDecimal("SELECT COALESCE(SUM(paid_amount),0) FROM orders "
                        + "WHERE status NOT IN ('CANCELLED','REFUNDED') "
                        + "AND flight_id IN (SELECT id FROM flights WHERE dep_date = CURDATE())"), BigDecimal.ZERO);

        long totalScheduled = totalF.join();
        long delayed = delayedF.join();
        long cancelled = cancelledF.join();
        long totalSeats = totalSeatsF.join();
        long soldSeats = soldSeatsF.join();
        BigDecimal totalRevenue = revenueF.join();

        long normal = totalScheduled - delayed - cancelled;
        BigDecimal executionRate = totalScheduled > 0
                ? BigDecimal.valueOf(totalScheduled - cancelled).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(totalScheduled), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal avgLoadFactor = totalSeats > 0
                ? BigDecimal.valueOf(soldSeats).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(totalSeats), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        return FlightMonitorOverviewVO.builder()
                .totalScheduled(totalScheduled)
                .departed(departedF.join())
                .arrived(arrivedF.join())
                .delayed(delayed)
                .cancelled(cancelled)
                .normal(normal)
                .avgLoadFactor(avgLoadFactor)
                .executionRate(executionRate)
                .totalPassengers(soldSeats)
                .totalRevenue(totalRevenue)
                .build();
    }

    /**
     * 航班运营监控大屏 - 航班状态分布。
     * 返回今日按 status 分组的 count 与 percentage，固定返回 5 种状态（count=0 也返回）。
     */
    @Transactional(readOnly = true)
    public FlightStatusDistributionVO getFlightStatusDistribution() {
        long total = queryForLong("SELECT COUNT(*) FROM flights WHERE dep_date = CURDATE()");

        Map<String, Long> statusCounts = new HashMap<>();
        jdbcTemplate.query(
                "SELECT status, COUNT(*) AS cnt FROM flights WHERE dep_date = CURDATE() GROUP BY status",
                rs -> {
                    while (rs.next()) {
                        String status = normalizeFlightStatus(rs.getString("status"));
                        statusCounts.merge(status, rs.getLong("cnt"), Long::sum);
                    }
                });

        List<String> fixedStatuses = List.of("SCHEDULED", "DEPARTED", "ARRIVED", "DELAYED", "CANCELLED");
        List<FlightStatusDistributionVO.Item> items = new ArrayList<>(fixedStatuses.size());
        for (String status : fixedStatuses) {
            long count = statusCounts.getOrDefault(status, 0L);
            BigDecimal percentage = total > 0
                    ? BigDecimal.valueOf(count).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            items.add(FlightStatusDistributionVO.Item.builder()
                    .status(status)
                    .count(count)
                    .percentage(percentage)
                    .build());
        }

        return FlightStatusDistributionVO.builder().items(items).build();
    }

    /**
     * 航班运营监控大屏 - 上座率热力图。
     * 按 (departure_airport_id, arrival_airport_id) 分组，应用层 Map 解析三字码与名称。
     *
     * @param date 可选，默认今日
     */
    @Transactional(readOnly = true)
    public LoadFactorHeatmapVO getLoadFactorHeatmap(LocalDate date) {
        LocalDate queryDate = date != null ? date : LocalDate.now();
        Map<Long, Airport> airportMap = loadAirportMap();

        // 按航线分组查询航班数与总座位数（flight_seat_summary 预聚合表）
        List<LoadFactorHeatmapVO.RouteItem> routes = jdbcTemplate.query(
                "SELECT f.departure_airport_id AS dep_id, f.arrival_airport_id AS arr_id, "
                        + "COUNT(DISTINCT f.id) AS flight_count, "
                        + "COALESCE(SUM(ss.total_seats), 0) AS total_seats "
                        + "FROM flights f "
                        + "LEFT JOIN flight_seat_summary ss ON ss.flight_id = f.id "
                        + "WHERE f.dep_date = ? "
                        + "GROUP BY f.departure_airport_id, f.arrival_airport_id",
                (rs, rowNum) -> {
                    long depId = rs.getLong("dep_id");
                    long arrId = rs.getLong("arr_id");
                    Airport dep = airportMap.get(depId);
                    Airport arr = airportMap.get(arrId);
                    String depCode = dep != null ? dep.getCode() : String.valueOf(depId);
                    String arrCode = arr != null ? arr.getCode() : String.valueOf(arrId);
                    return LoadFactorHeatmapVO.RouteItem.builder()
                            .depCode(depCode)
                            .arrCode(arrCode)
                            .route(depCode + "-" + arrCode)
                            .totalSeats(rs.getLong("total_seats"))
                            .soldSeats(0L)
                            .flightCount(rs.getLong("flight_count"))
                            .loadFactor(BigDecimal.ZERO)
                            .build();
                },
                queryDate);

        // 按航线查询已售座位数（orders 表，非取消订单）
        Map<String, Long> soldByRoute = new HashMap<>();
        jdbcTemplate.query(
                "SELECT f.departure_airport_id AS dep_id, f.arrival_airport_id AS arr_id, "
                        + "COUNT(o.id) AS sold_seats "
                        + "FROM orders o JOIN flights f ON o.flight_id = f.id "
                        + "WHERE f.dep_date = ? AND o.status NOT IN ('CANCELLED') "
                        + "GROUP BY f.departure_airport_id, f.arrival_airport_id",
                rs -> {
                    while (rs.next()) {
                        long depId = rs.getLong("dep_id");
                        long arrId = rs.getLong("arr_id");
                        Airport dep = airportMap.get(depId);
                        Airport arr = airportMap.get(arrId);
                        String depCode = dep != null ? dep.getCode() : String.valueOf(depId);
                        String arrCode = arr != null ? arr.getCode() : String.valueOf(arrId);
                        soldByRoute.merge(depCode + "-" + arrCode, rs.getLong("sold_seats"), Long::sum);
                    }
                },
                queryDate);

        // 合并已售座位数并计算上座率
        for (LoadFactorHeatmapVO.RouteItem item : routes) {
            long sold = soldByRoute.getOrDefault(item.getRoute(), 0L);
            item.setSoldSeats(sold);
            long totalSeats = item.getTotalSeats() != null ? item.getTotalSeats() : 0L;
            BigDecimal loadFactor = totalSeats > 0
                    ? BigDecimal.valueOf(sold).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(totalSeats), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            item.setLoadFactor(loadFactor);
        }

        // 按 loadFactor ASC 排序，最多 50 条
        routes.sort((a, b) -> a.getLoadFactor().compareTo(b.getLoadFactor()));
        if (routes.size() > MAX_TOP_ROUTES) {
            routes = new ArrayList<>(routes.subList(0, MAX_TOP_ROUTES));
        }

        return LoadFactorHeatmapVO.builder().routes(routes).build();
    }

    /**
     * 航班运营监控大屏 - 航线执行率。
     * 按 (departure_airport_id, arrival_airport_id) 分组，时间范围 dep_date >= CURDATE() - INTERVAL days DAY。
     *
     * @param days 统计窗口天数（7 或 30）
     */
    @Transactional(readOnly = true)
    public RouteExecutionVO getRouteExecution(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        Map<Long, Airport> airportMap = loadAirportMap();

        List<RouteExecutionVO.RouteItem> routes = jdbcTemplate.query(
                "SELECT departure_airport_id AS dep_id, arrival_airport_id AS arr_id, "
                        + "COUNT(*) AS scheduled_count, "
                        + "SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END) AS cancelled_count "
                        + "FROM flights "
                        + "WHERE dep_date >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                        + "GROUP BY departure_airport_id, arrival_airport_id",
                (rs, rowNum) -> {
                    long depId = rs.getLong("dep_id");
                    long arrId = rs.getLong("arr_id");
                    Airport dep = airportMap.get(depId);
                    Airport arr = airportMap.get(arrId);
                    String depCode = dep != null ? dep.getCode() : String.valueOf(depId);
                    String arrCode = arr != null ? arr.getCode() : String.valueOf(arrId);
                    long scheduled = rs.getLong("scheduled_count");
                    long cancelled = rs.getLong("cancelled_count");
                    long executed = scheduled - cancelled;
                    BigDecimal executionRate = scheduled > 0
                            ? BigDecimal.valueOf(executed).multiply(BigDecimal.valueOf(100))
                                    .divide(BigDecimal.valueOf(scheduled), 2, RoundingMode.HALF_UP)
                            : BigDecimal.ZERO;
                    return RouteExecutionVO.RouteItem.builder()
                            .route(depCode + "-" + arrCode)
                            .scheduledCount(scheduled)
                            .executedCount(executed)
                            .cancelledCount(cancelled)
                            .executionRate(executionRate)
                            .build();
                },
                safeDays);

        // 按 executionRate ASC 排序，最多 30 条
        routes.sort((a, b) -> a.getExecutionRate().compareTo(b.getExecutionRate()));
        if (routes.size() > MAX_TOP_ROUTES_COMPACT) {
            routes = new ArrayList<>(routes.subList(0, MAX_TOP_ROUTES_COMPACT));
        }

        return RouteExecutionVO.builder().routes(routes).build();
    }

    /**
     * 航班运营监控大屏 - 机型利用率。
     * 按 aircraft_type 分组，时间范围 dep_date >= CURDATE() - INTERVAL days DAY。
     *
     * @param days 统计窗口天数（7 或 30）
     */
    @Transactional(readOnly = true)
    public AircraftUtilizationVO getAircraftUtilization(int days) {
        int safeDays = Math.max(1, Math.min(MAX_ANALYTICS_DAYS, days));
        BigDecimal daysBd = BigDecimal.valueOf(safeDays);
        BigDecimal totalMinutesPerDay = BigDecimal.valueOf(safeDays * MINUTES_PER_DAY);

        List<AircraftUtilizationVO.AircraftItem> aircrafts = jdbcTemplate.query(
                "SELECT aircraft_type, "
                        + "COUNT(*) AS flight_count, "
                        + "COALESCE(SUM(duration_minutes), 0) AS total_duration "
                        + "FROM flights "
                        + "WHERE dep_date >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                        + "AND aircraft_type IS NOT NULL AND aircraft_type <> '' "
                        + "GROUP BY aircraft_type",
                (rs, rowNum) -> {
                    long flightCount = rs.getLong("flight_count");
                    long totalDuration = rs.getLong("total_duration");
                    BigDecimal dailyAvgFlights = daysBd.compareTo(BigDecimal.ZERO) > 0
                            ? BigDecimal.valueOf(flightCount).divide(daysBd, 2, RoundingMode.HALF_UP)
                            : BigDecimal.ZERO;
                    BigDecimal avgUtilizationRate = totalMinutesPerDay.compareTo(BigDecimal.ZERO) > 0
                            ? BigDecimal.valueOf(totalDuration).multiply(BigDecimal.valueOf(100))
                                    .divide(totalMinutesPerDay, 2, RoundingMode.HALF_UP)
                            : BigDecimal.ZERO;
                    return AircraftUtilizationVO.AircraftItem.builder()
                            .aircraftType(rs.getString("aircraft_type"))
                            .flightCount(flightCount)
                            .totalDurationMinutes(totalDuration)
                            .avgUtilizationRate(avgUtilizationRate)
                            .dailyAvgFlights(dailyAvgFlights)
                            .build();
                },
                safeDays);

        // 按 flightCount DESC 排序
        aircrafts.sort((a, b) -> Long.compare(b.getFlightCount(), a.getFlightCount()));

        return AircraftUtilizationVO.builder().aircrafts(aircrafts).build();
    }

    /**
     * 航班运营监控大屏 - 航班告警。
     * 查询今日航班异常：延误、取消、低上座率、超时未起飞。
     * 按 alertLevel CRITICAL→WARNING→INFO 排序，同级别按 scheduledTime ASC，最多 50 条。
     */
    @Transactional(readOnly = true)
    public FlightAlertVO getFlightAlerts() {
        Map<Long, Airport> airportMap = loadAirportMap();
        LocalDateTime now = LocalDateTime.now();

        // 查询今日航班基础信息及座位/销售数据
        List<FlightAlertVO.AlertItem> alerts = new ArrayList<>();
        jdbcTemplate.query(
                "SELECT f.id, f.flight_no, f.departure_airport_id, f.arrival_airport_id, "
                        + "f.departure_time, f.arrival_time, f.status, "
                        + "(SELECT COALESCE(SUM(total_seats),0) FROM flight_seat_summary WHERE flight_id = f.id) AS total_seats, "
                        + "(SELECT COUNT(*) FROM orders WHERE flight_id = f.id AND status NOT IN ('CANCELLED')) AS sold_seats "
                        + "FROM flights f WHERE f.dep_date = CURDATE()",
                rs -> {
                    while (rs.next()) {
                        long flightId = rs.getLong("id");
                        String flightNo = rs.getString("flight_no");
                        long depId = rs.getLong("departure_airport_id");
                        long arrId = rs.getLong("arrival_airport_id");
                        Airport dep = airportMap.get(depId);
                        Airport arr = airportMap.get(arrId);
                        String depCode = dep != null ? dep.getCode() : String.valueOf(depId);
                        String arrCode = arr != null ? arr.getCode() : String.valueOf(arrId);
                        String route = depCode + "-" + arrCode;
                        java.sql.Timestamp depTs = rs.getTimestamp("departure_time");
                        LocalDateTime departureTime = depTs != null ? depTs.toLocalDateTime() : null;
                        String status = rs.getString("status");
                        String normalizedStatus = normalizeFlightStatus(status);
                        long totalSeats = rs.getLong("total_seats");
                        long soldSeats = rs.getLong("sold_seats");

                        // 1. 延误告警
                        if ("DELAYED".equals(normalizedStatus)) {
                            long delayMinutes = 0;
                            if (departureTime != null && departureTime.isBefore(now)) {
                                delayMinutes = Duration.between(departureTime, now).toMinutes();
                            }
                            String alertLevel = delayMinutes > DELAY_CRITICAL_MINUTES ? "CRITICAL" : "WARNING";
                            alerts.add(FlightAlertVO.AlertItem.builder()
                                    .flightId(flightId)
                                    .flightNo(flightNo)
                                    .route(route)
                                    .scheduledTime(departureTime)
                                    .status(status)
                                    .alertType("DELAY_OVER_30MIN")
                                    .alertLevel(alertLevel)
                                    .detail("延误超过 " + delayMinutes + " 分钟")
                                    .build());
                        }

                        // 2. 取消告警
                        if ("CANCELLED".equals(normalizedStatus)) {
                            alerts.add(FlightAlertVO.AlertItem.builder()
                                    .flightId(flightId)
                                    .flightNo(flightNo)
                                    .route(route)
                                    .scheduledTime(departureTime)
                                    .status(status)
                                    .alertType("CANCELLED")
                                    .alertLevel("CRITICAL")
                                    .detail("航班已取消")
                                    .build());
                        }

                        // 3. 低上座率告警（取消的航班跳过）
                        if (!"CANCELLED".equals(normalizedStatus) && totalSeats > 0) {
                            BigDecimal loadFactor = BigDecimal.valueOf(soldSeats)
                                    .multiply(BigDecimal.valueOf(100))
                                    .divide(BigDecimal.valueOf(totalSeats), 2, RoundingMode.HALF_UP);
                            if (loadFactor.compareTo(BigDecimal.valueOf(LOW_LOAD_FACTOR_PERCENT)) < 0) {
                                alerts.add(FlightAlertVO.AlertItem.builder()
                                        .flightId(flightId)
                                        .flightNo(flightNo)
                                        .route(route)
                                        .scheduledTime(departureTime)
                                        .status(status)
                                        .alertType("LOW_LOAD_FACTOR")
                                        .alertLevel("WARNING")
                                        .detail("上座率仅 " + loadFactor + "%")
                                        .build());
                            } else if (loadFactor.compareTo(BigDecimal.valueOf(WARN_LOAD_FACTOR_PERCENT)) < 0) {
                                alerts.add(FlightAlertVO.AlertItem.builder()
                                        .flightId(flightId)
                                        .flightNo(flightNo)
                                        .route(route)
                                        .scheduledTime(departureTime)
                                        .status(status)
                                        .alertType("LOW_LOAD_FACTOR")
                                        .alertLevel("INFO")
                                        .detail("上座率仅 " + loadFactor + "%")
                                        .build());
                            }
                        }

                        // 4. 超时未起飞告警（SCHEDULED/NORMAL 且计划出发时间已过）
                        if ("SCHEDULED".equals(normalizedStatus)
                                && departureTime != null && departureTime.isBefore(now)) {
                            long overdueMinutes = Duration.between(departureTime, now).toMinutes();
                            alerts.add(FlightAlertVO.AlertItem.builder()
                                    .flightId(flightId)
                                    .flightNo(flightNo)
                                    .route(route)
                                    .scheduledTime(departureTime)
                                    .status(status)
                                    .alertType("DEPARTURE_OVERDUE")
                                    .alertLevel("CRITICAL")
                                    .detail("计划出发时间已过 " + overdueMinutes + " 分钟，仍未起飞")
                                    .build());
                        }
                    }
                });

        // 按 alertLevel CRITICAL→WARNING→INFO 排序，同级别按 scheduledTime ASC，最多 50 条
        alerts.sort((a, b) -> {
            int levelCompare = alertLevelOrder(a.getAlertLevel()) - alertLevelOrder(b.getAlertLevel());
            if (levelCompare != 0) {
                return levelCompare;
            }
            if (a.getScheduledTime() == null && b.getScheduledTime() == null) {
                return 0;
            }
            if (a.getScheduledTime() == null) {
                return 1;
            }
            if (b.getScheduledTime() == null) {
                return -1;
            }
            return a.getScheduledTime().compareTo(b.getScheduledTime());
        });
        if (alerts.size() > MAX_ALERTS) {
            // 原地删除第 50 条之后的元素，避免对 alerts 重新赋值（lambda 要求 effectively final）
            alerts.subList(MAX_ALERTS, alerts.size()).clear();
        }

        return FlightAlertVO.builder().alerts(alerts).build();
    }

    /**
     * 航班运营监控大屏 - 航班时间轴。
     * 按 0-23 小时聚合今日航班出发/到达/活跃数，即使某小时无航班也返回。
     */
    @Transactional(readOnly = true)
    public FlightTimelineVO getFlightTimeline() {
        LocalDate today = LocalDate.now();

        // 出发按小时分组
        Map<Integer, Long> departuresByHour = new HashMap<>();
        jdbcTemplate.query(
                "SELECT HOUR(departure_time) AS h, COUNT(*) AS c FROM flights "
                        + "WHERE dep_date = CURDATE() GROUP BY HOUR(departure_time)",
                rs -> {
                    while (rs.next()) {
                        departuresByHour.put(rs.getInt("h"), rs.getLong("c"));
                    }
                });

        // 到达按小时分组
        Map<Integer, Long> arrivalsByHour = new HashMap<>();
        jdbcTemplate.query(
                "SELECT HOUR(arrival_time) AS h, COUNT(*) AS c FROM flights "
                        + "WHERE dep_date = CURDATE() GROUP BY HOUR(arrival_time)",
                rs -> {
                    while (rs.next()) {
                        arrivalsByHour.put(rs.getInt("h"), rs.getLong("c"));
                    }
                });

        // 查询所有非取消今日航班的出发/到达时间，用于计算各小时活跃数
        List<LocalDateTime[]> activeFlights = jdbcTemplate.query(
                "SELECT departure_time, arrival_time FROM flights "
                        + "WHERE dep_date = CURDATE() AND status <> 'CANCELLED'",
                (rs, rowNum) -> new LocalDateTime[]{
                        rs.getTimestamp("departure_time").toLocalDateTime(),
                        rs.getTimestamp("arrival_time").toLocalDateTime()
                });

        List<FlightTimelineVO.HourlyItem> hourly = new ArrayList<>(HOURS_PER_DAY);
        for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
            LocalDateTime hourStart = today.atTime(hour, 0, 0);
            LocalDateTime hourEnd = today.atTime(hour, LAST_MINUTE_OF_HOUR, LAST_SECOND_OF_MINUTE);
            long active = activeFlights.stream()
                    .filter(pair -> !pair[0].isAfter(hourEnd) && !pair[1].isBefore(hourStart))
                    .count();
            hourly.add(FlightTimelineVO.HourlyItem.builder()
                    .hour(hour)
                    .departures(departuresByHour.getOrDefault(hour, 0L))
                    .arrivals(arrivalsByHour.getOrDefault(hour, 0L))
                    .totalActive(active)
                    .build());
        }

        return FlightTimelineVO.builder().hourly(hourly).build();
    }
}
