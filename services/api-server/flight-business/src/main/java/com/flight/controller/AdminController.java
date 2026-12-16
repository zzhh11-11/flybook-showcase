package com.flight.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.dto.request.AircraftRequest;
import com.flight.dto.request.AirportRequest;
import com.flight.dto.request.BatchAuditRequest;
import com.flight.dto.request.BatchOrderOperationRequest;
import com.flight.dto.request.BatchUpdateUserStatusRequest;
import com.flight.dto.request.FlightCreateRequest;
import com.flight.dto.request.FlightSearchCondition;
import com.flight.dto.request.OrderRemarkRequest;
import com.flight.dto.request.OrderSearchCondition;
import com.flight.dto.request.PricingRuleRequest;
import com.flight.dto.request.RefundAuditRequest;
import com.flight.dto.request.RouteOccupancyApplyRequest;
import com.flight.dto.request.RouteRequest;
import com.flight.dto.request.UpdateUserRoleRequest;
import com.flight.dto.request.UpdateUserStatusRequest;
import com.flight.dto.response.AbnormalOrderVO;
import com.flight.dto.response.AdminOrderStatsVO;
import com.flight.dto.response.AdminUserDetailVO;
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
import com.flight.dto.response.DashboardStatsVO;
import com.flight.dto.response.FinanceOverviewVO;
import com.flight.dto.response.FlightAlertVO;
import com.flight.dto.response.FlightCoverageFillTaskVO;
import com.flight.dto.response.FlightGenerationTaskVO;
import com.flight.dto.response.FlightMonitorOverviewVO;
import com.flight.dto.response.FlightStatusDistributionVO;
import com.flight.dto.response.FlightTimelineVO;
import com.flight.dto.response.FlightVO;
import com.flight.dto.response.GroupOrderVO;
import com.flight.dto.response.LoadFactorHeatmapVO;
import com.flight.dto.response.MissingRouteVO;
import com.flight.dto.response.MonthlyReportVO;
import com.flight.dto.response.OpsDashboardVO;
import com.flight.dto.response.OrderDetailVO;
import com.flight.dto.response.OrderLogVO;
import com.flight.dto.response.OrderTimelineVO;
import com.flight.dto.response.OrderTrendVO;
import com.flight.dto.response.OrderVO;
import com.flight.dto.response.OverviewRankingVO;
import com.flight.dto.response.OverviewStatsVO;
import com.flight.dto.response.OverviewTrendVO;
import com.flight.dto.response.PaymentChannelStatsVO;
import com.flight.dto.response.PricePreviewVO;
import com.flight.dto.response.ReceivablesAgingVO;
import com.flight.dto.response.RefundAnalysisVO;
import com.flight.dto.response.Result;
import com.flight.dto.response.RevenueByDimensionVO;
import com.flight.dto.response.RevenueTrendVO;
import com.flight.dto.response.RouteExecutionVO;
import com.flight.dto.response.RouteMasterDataQualityVO;
import com.flight.dto.response.RouteOccupancyDashboardVO;
import com.flight.dto.response.RouteOccupancySuggestionVO;
import com.flight.dto.response.UserBehaviorPageVO;
import com.flight.dto.response.UserGrowthTrendVO;
import com.flight.entity.Aircraft;
import com.flight.entity.Airport;
import com.flight.entity.AuditLog;
import com.flight.entity.Flight;
import com.flight.entity.Order;
import com.flight.entity.PricingRule;
import com.flight.entity.Route;
import com.flight.entity.Seat;
import com.flight.event.FlightStatusChangedEvent;
import com.flight.exception.BadRequestException;
import com.flight.exception.ResourceNotFoundException;
import com.flight.mapper.AuditLogMapper;
import com.flight.mapper.FlightMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.SeatMapper;
import com.flight.service.AdminService;
import com.flight.service.AircraftService;
import com.flight.service.AirportService;
import com.flight.service.CacheService;
import com.flight.service.ExportService;
import com.flight.service.FlightCoverageFillTask;
import com.flight.service.FlightGenerationTaskService;
import com.flight.service.FlightSearchSyncService;
import com.flight.service.FlightService;
import com.flight.service.NotificationService;
import com.flight.service.OrderService;
import com.flight.service.PaymentService;
import com.flight.service.PricingRuleService;
import com.flight.service.PricingService;
import com.flight.service.RouteOccupancyService;
import com.flight.service.RouteService;
import com.flight.service.SeatService;
import com.flight.service.WaitingService;
import com.flight.util.CsvUtils;
import com.flight.util.PageParamValidator;
import com.flight.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "管理", description = "管理员后台：仪表盘、航班CRUD、订单管理、审计日志")
@org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    /**
     * Runtime gate for the development-only S3 export endpoints below. Field injection
     * because the {@code @RequiredArgsConstructor} signature is built explicitly in tests.
     */
    @Autowired
    private com.flight.config.DevOnlyGuard devOnlyGuard;

    private static final int HTTP_INTERNAL_SERVER_ERROR = 500;
    private static final double DEFAULT_RANDOMIZE_RATIO = 0.3;
    private static final int DEFAULT_PAGE_NUMBER = 1;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_QUERY_LIMIT = 200;
    private static final int MAX_BATCH_SEAT_IDS = 500;
    private static final int SEAT_NO_PREVIEW_LIMIT = 20;
    private static final int ORDER_NO_PREVIEW_LIMIT = 10;
    private static final int MONTHS_PER_YEAR = 12;
    private static final int DEFAULT_TREND_DAYS = 7;
    private static final int MONTHLY_TREND_DAYS = 30;
    private static final int MAX_TREND_DAYS = 90;
    private static final Set<Integer> ALLOWED_TREND_DAYS =
            Set.of(DEFAULT_TREND_DAYS, MONTHLY_TREND_DAYS, MAX_TREND_DAYS);
    private static final Set<Integer> ALLOWED_FINANCE_DAYS = Set.of(DEFAULT_TREND_DAYS, MONTHLY_TREND_DAYS);
    private static final Set<Integer> ALLOWED_FLIGHT_MONITOR_DAYS = Set.of(DEFAULT_TREND_DAYS, MONTHLY_TREND_DAYS);
    private static final Set<String> ALLOWED_REVENUE_DIMENSIONS = Set.of("route", "airline", "cabin", "memberLevel");

    private final AdminService adminService;
    private final FlightService flightService;
    private final OrderService orderService;
    private final PaymentService paymentService;
    private final NotificationService notificationService;
    private final FlightMapper flightMapper;
    private final ExportService exportService;
    private final AuditLogMapper auditLogMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final SeatService seatService;
    private final SeatMapper seatMapper;
    private final OrderMapper orderMapper;
    private final FlightGenerationTaskService flightGenerationTaskService;
    private final FlightCoverageFillTask flightCoverageFillTask;
    private final AirportService airportService;
    private final AircraftService aircraftService;
    private final CacheService cacheService;
    private final WaitingService waitingService;
    private final RouteService routeService;
    private final PricingRuleService pricingRuleService;
    private final PricingService pricingService;
    private final RouteOccupancyService routeOccupancyService;
    @Autowired(required = false)
    private FlightSearchSyncService flightSearchSyncService;

    @Operation(summary = "获取仪表盘统计数据")
    @GetMapping("/dashboard")
    public Result<DashboardStatsVO> dashboard() {
        return Result.ok(adminService.getDashboardStats());
    }

    @Operation(summary = "获取每日收入趋势")
    @GetMapping("/dashboard/revenue-trend")
    public Result<RevenueTrendVO> revenueTrend(
            @RequestParam(defaultValue = "7") int days) {
        if (!ALLOWED_TREND_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7、30 或 90");
        }
        return Result.ok(adminService.getRevenueTrend(days));
    }

    @Operation(summary = "获取最近活动事件（真实数据）")
    @GetMapping("/recent-activity")
    public Result<List<Map<String, Object>>> recentActivity(
            @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(adminService.getRecentActivity(limit));
    }

    @Operation(summary = "获取运营仪表盘数据")
    @GetMapping("/operations/dashboard")
    public Result<OpsDashboardVO> operationsDashboard() {
        return Result.ok(adminService.getOperationsDashboard());
    }

    @Operation(summary = "获取运营总览KPI（收入/订单/航班/用户/售后五大维度）")
    @GetMapping("/overview")
    public Result<OverviewStatsVO> overview() {
        return Result.ok(adminService.getOverview());
    }

    @Operation(summary = "获取运营总览多维趋势（收入/订单/用户/航班按天）")
    @GetMapping("/overview/trend")
    public Result<OverviewTrendVO> overviewTrend(@RequestParam(defaultValue = "7") int days) {
        return Result.ok(adminService.getOverviewTrend(days));
    }

    @Operation(summary = "获取运营总览排行榜（热门航线/航空公司）")
    @GetMapping("/overview/ranking")
    public Result<OverviewRankingVO> overviewRanking(
            @RequestParam(defaultValue = "route") String type,
            @RequestParam(defaultValue = "orderCount") String metric,
            @RequestParam(defaultValue = "10") int limit) {
        return Result.ok(adminService.getOverviewRanking(type, metric, limit));
    }

    @Operation(summary = "获取航线覆盖统计")
    @GetMapping("/flight-ops/coverage")
    public Result<CoverageVO> flightOpsCoverage() {
        return Result.ok(adminService.calculateCoverage());
    }

    @Operation(summary = "获取航线覆盖趋势（默认7天，可自定义7-90天）")
    @GetMapping("/flight-ops/coverage-trend")
    public Result<CoverageTrendVO> flightOpsCoverageTrend(
            @RequestParam(required = false, defaultValue = "7") Integer days) {
        int safeDays = Math.min(Math.max(days == null ? DEFAULT_TREND_DAYS : days, DEFAULT_TREND_DAYS), MAX_TREND_DAYS);
        return Result.ok(adminService.calculateCoverageTrend(safeDays));
    }

    @Operation(summary = "获取待归档航班统计")
    @GetMapping("/flight-ops/archive-stats")
    public Result<Map<String, Object>> flightOpsArchiveStats(
            @RequestParam(required = false, defaultValue = "7") Integer retentionDays) {
        return Result.ok(adminService.getArchiveStats(retentionDays));
    }

    @Operation(summary = "手动触发航班归档")
    @PostMapping("/flight-ops/archive")
    public Result<Map<String, Object>> flightOpsArchive(@RequestBody(required = false) Map<String, Object> body) {
        Integer retentionDays = null;
        if (body != null) {
            Object val = body.get("retentionDays");
            if (val instanceof Number n) {
                retentionDays = n.intValue();
            }
        }
        return Result.ok(adminService.archiveFlights(retentionDays));
    }

    @Operation(summary = "获取训练数据质量统计")
    @GetMapping("/flight-ops/data-quality")
    public Result<RouteMasterDataQualityVO> flightOpsDataQuality() {
        return Result.ok(adminService.getRouteMasterDataQuality());
    }

    @Operation(summary = "获取指定日期缺失航班的航线列表")
    @GetMapping("/flight-ops/missing-routes")
    public Result<Page<MissingRouteVO>> missingRoutes(
            @RequestParam(required = false) LocalDate date,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) String keyword) {
        if (date == null) {
            return Result.fail("date 不能为空");
        }
        int safeSize = Math.min(Math.max(limit, 1), MAX_QUERY_LIMIT);
        int safePage = Math.max(page, 1);
        return Result.ok(adminService.findMissingRoutes(date, safePage, safeSize, keyword));
    }

    @Operation(summary = "导出指定日期缺失航线为 CSV")
    @GetMapping("/flight-ops/missing-routes/export")
    public void exportMissingRoutes(
            HttpServletResponse response,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) String keyword) throws IOException {
        if (date == null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "date 不能为空");
            return;
        }
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "missing-routes-" + date + ".csv";
        response.setHeader("Content-Disposition",
                "attachment; filename=\"" + filename + "\"");
        // BOM for Excel UTF-8 detection
        java.io.OutputStream os = response.getOutputStream();
        os.write(CsvUtils.utf8Bom());
        java.io.OutputStreamWriter osw = new java.io.OutputStreamWriter(os, java.nio.charset.StandardCharsets.UTF_8);
        adminService.exportMissingRoutes(osw, date, keyword);
    }

    @Operation(summary = "批量生成航班")
    @PostMapping("/flight-ops/generate")
    @SuppressWarnings("unchecked")
    public Result<Map<String, String>> generateFlights(@RequestBody Map<String, Object> body) {
        List<String> routes = (List<String>) body.get("routes");
        String date = (String) body.get("date");
        FlightGenerationTaskVO task = flightGenerationTaskService.submitTask(routes, date);
        return Result.ok(Map.of("taskId", task.getTaskId(), "status", task.getStatus()));
    }

    @Operation(summary = "查询批量生成任务进度")
    @GetMapping("/flight-ops/generate-tasks/{taskId}")
    public Result<FlightGenerationTaskVO> getGenerateTask(@PathVariable String taskId) {
        return Result.ok(flightGenerationTaskService.getTask(taskId));
    }

    @Operation(summary = "取消批量生成任务")
    @PostMapping("/flight-ops/generate-tasks/{taskId}/cancel")
    public Result<FlightGenerationTaskVO> cancelGenerateTask(@PathVariable String taskId) {
        return Result.ok(flightGenerationTaskService.cancelGenerateTask(taskId));
    }

    @Operation(summary = "提交缺失航线补齐任务")
    @PostMapping("/flight-ops/fill-coverage")
    public Result<FlightCoverageFillTaskVO> fillCoverage(@RequestBody Map<String, Object> body) {
        String startDateStr = (String) body.get("startDate");
        Object daysObj = body.get("days");
        Object maxFlightsObj = body.get("maxFlights");
        if (startDateStr == null || startDateStr.isBlank()) {
            return Result.fail("startDate 不能为空");
        }
        if (daysObj == null) {
            return Result.fail("days 不能为空");
        }
        if (maxFlightsObj == null) {
            return Result.fail("maxFlights 不能为空");
        }
        LocalDate startDate;
        try {
            startDate = LocalDate.parse(startDateStr);
        } catch (DateTimeParseException e) {
            return Result.fail("startDate 格式不正确，应为 yyyy-MM-dd");
        }
        int days = ((Number) daysObj).intValue();
        int maxFlights = ((Number) maxFlightsObj).intValue();
        String taskId = flightCoverageFillTask.submitManualFill(startDate, days, maxFlights);
        return Result.ok(flightCoverageFillTask.getTask(taskId));
    }

    @Operation(summary = "查询缺失航线补齐任务进度")
    @GetMapping("/flight-ops/fill-coverage/tasks/{taskId}")
    public Result<FlightCoverageFillTaskVO> getFillCoverageTask(@PathVariable String taskId) {
        return Result.ok(flightCoverageFillTask.getTask(taskId));
    }

    @Operation(summary = "取消缺失航线补齐任务")
    @PostMapping("/flight-ops/fill-coverage/tasks/{taskId}/cancel")
    public Result<Void> cancelFillCoverageTask(@PathVariable String taskId) {
        adminService.cancelFillCoverageTask(taskId);
        return Result.ok(null);
    }

    @GetMapping("/flights")
    public Result<Page<FlightVO>> getAllFlights(
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size,
            @ModelAttribute FlightSearchCondition condition) {
        PageParamValidator.validate(page, size);
        Page<Flight> flightPage = adminService.getAllFlights(page, size, condition);
        // Batch-convert to avoid N+1 queries (airline/airport/seat lookups)
        List<FlightVO> vos = flightService.toFlightVOList(flightPage.getRecords());
        Page<FlightVO> voPage = new Page<>(flightPage.getCurrent(), flightPage.getSize());
        voPage.setTotal(flightPage.getTotal());
        voPage.setRecords(vos);
        return Result.ok(voPage);
    }

    @Operation(summary = "创建航班")
    @PostMapping("/flights")
    public Result<Flight> createFlight(@Valid @RequestBody FlightCreateRequest request) {
        Flight flight = adminService.createFlight(request);
        return Result.ok(flight);
    }

    @Operation(summary = "更新航班信息")
    @PutMapping("/flights/{id}")
    public Result<Flight> updateFlight(@PathVariable Long id, @Valid @RequestBody FlightCreateRequest request) {
        Flight existing = flightService.getFlightEntityById(id);
        String oldStatus = existing != null ? existing.getStatus() : null;
        Flight flight = adminService.updateFlight(id, request);
        // Trigger notification if status changed
        if (oldStatus != null && request.getStatus() != null && !oldStatus.equals(request.getStatus())) {
            eventPublisher.publishEvent(new FlightStatusChangedEvent(
                    SecurityUtil.getCurrentUserId(), id, flight.getFlightNo(), oldStatus, request.getStatus()));
        }
        return Result.ok(flight);
    }

    @PutMapping("/flights/{id}/status")
    public Result<Void> updateFlightStatus(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String newStatus = body.get("status");
        if (newStatus == null || (!"NORMAL".equals(newStatus) && !"DELAYED".equals(newStatus) && !"CANCELLED".equals(newStatus))) {
            throw new BadRequestException("无效的状态值（NORMAL/DELAYED/CANCELLED）");
        }
        // Service handles flight lookup, status update, event publishing, and audit logging
        adminService.updateFlightStatus(id, newStatus);
        return Result.ok(null);
    }

    @Operation(summary = "删除航班")
    @DeleteMapping("/flights/{id}")
    public Result<Void> deleteFlight(@PathVariable Long id) {
        Flight flight = flightService.getFlightEntityById(id);
        if (flight == null) {
            throw new ResourceNotFoundException("航班");
        }
        flightService.deleteFlight(id);
        adminService.logAudit("DELETE_FLIGHT", "FLIGHT", id,
                "删除航班: " + flight.getFlightNo(), null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "恢复归档航班（取消软删除）")
    @PostMapping("/flights/{id}/restore")
    public Result<Void> restoreArchivedFlight(@PathVariable Long id) {
        int restored = flightMapper.unarchiveFlight(id);
        if (restored == 0) {
            throw new ResourceNotFoundException("航班不存在或未被归档");
        }
        adminService.logAudit("RESTORE_FLIGHT", "FLIGHT", id,
                "恢复归档航班", null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "查询订单列表（支持筛选）")
    @GetMapping("/orders")
    public Result<Page<OrderVO>> getAllOrders(
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size,
            @ModelAttribute OrderSearchCondition condition) {
        PageParamValidator.validate(page, size);
        Page<OrderVO> orders = orderService.getAllOrders(page, size, condition);
        return Result.ok(orders);
    }

    @Operation(summary = "获取订单完整详情")
    @GetMapping("/orders/{id}")
    public Result<OrderDetailVO> getOrderDetail(@PathVariable Long id) {
        OrderDetailVO detail = orderService.getOrderDetail(id);
        return Result.ok(detail);
    }

    @Operation(summary = "获取订单状态流转时间轴")
    @GetMapping("/orders/{id}/timeline")
    public Result<OrderTimelineVO> getOrderTimeline(@PathVariable Long id) {
        return Result.ok(adminService.getOrderTimeline(id));
    }

    @Operation(summary = "获取订单关联操作日志")
    @GetMapping("/orders/{id}/logs")
    public Result<List<OrderLogVO>> getOrderLogs(@PathVariable Long id) {
        return Result.ok(adminService.getOrderLogs(id));
    }

    @Operation(summary = "获取同组订单列表")
    @GetMapping("/orders/{id}/group")
    public Result<List<GroupOrderVO>> getGroupOrders(@PathVariable Long id) {
        return Result.ok(adminService.getGroupOrders(id));
    }

    @Operation(summary = "导出单订单详情 CSV")
    @GetMapping("/orders/{id}/export")
    public void exportOrderDetail(@PathVariable Long id, HttpServletResponse response) throws IOException {
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        // 先查订单获取 orderNo 用于文件名
        Order order = adminService.findOrderById(id);
        String filename = "order-detail-" + (order != null ? order.getOrderNo() : id) + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        java.io.Writer writer = new java.io.OutputStreamWriter(response.getOutputStream(),
                java.nio.charset.StandardCharsets.UTF_8);
        adminService.exportOrderDetail(id, writer);
        writer.flush();
    }

    @Operation(summary = "查询售后工单列表（退款/改签）")
    @GetMapping("/after-sales")
    public Result<Page<AfterSalesTicketVO>> getAfterSalesTickets(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "ALL") String type,
            @RequestParam(defaultValue = "ALL") String status) {
        PageParamValidator.validate(page, size);
        return Result.ok(adminService.getAfterSalesTickets(page, size, type, status));
    }

    @Operation(summary = "获取售后审核统计概览")
    @GetMapping("/after-sales/stats")
    public Result<AfterSalesStatsVO> getAfterSalesStats() {
        return Result.ok(adminService.getAfterSalesStats());
    }

    @Operation(summary = "批量审核售后工单")
    @PostMapping("/after-sales/batch-audit")
    public Result<BatchAuditResultVO> batchAudit(@Valid @RequestBody BatchAuditRequest request) {
        if (request.getIds() == null || request.getIds().isEmpty()) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "ids 不能为空");
        }
        return Result.ok(adminService.batchAudit(request));
    }

    @Operation(summary = "获取售后 SLA 统计（等待时长分桶+超时工单）")
    @GetMapping("/after-sales/sla")
    public Result<AfterSalesSlaVO> getAfterSalesSla() {
        return Result.ok(adminService.getAfterSalesSla());
    }

    @Operation(summary = "获取售后退款原因分布（近30天）")
    @GetMapping("/after-sales/reason-distribution")
    public Result<AfterSalesReasonDistributionVO> getAfterSalesReasonDistribution() {
        return Result.ok(adminService.getAfterSalesReasonDistribution());
    }

    @Operation(summary = "获取售后退款趋势（近N天）")
    @GetMapping("/after-sales/trend")
    public Result<AfterSalesTrendVO> getAfterSalesTrend(
            @RequestParam(defaultValue = "7") int days) {
        if (days != DEFAULT_TREND_DAYS && days != MONTHLY_TREND_DAYS) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getAfterSalesTrend(days));
    }

    @Operation(summary = "获取售后工单详情（聚合工单/订单/用户/时间轴/日志）")
    @GetMapping("/after-sales/{id}/detail")
    public Result<AfterSalesDetailVO> getAfterSalesDetail(@PathVariable Long id) {
        return Result.ok(adminService.getAfterSalesDetail(id));
    }

    @Operation(summary = "查询订单聚合统计")
    @GetMapping("/orders/stats")
    public Result<AdminOrderStatsVO> getOrderStats() {
        return Result.<AdminOrderStatsVO>ok(adminService.getOrderStats());
    }

    @Operation(summary = "获取订单趋势（近N天订单量和金额）")
    @GetMapping("/orders/trend")
    public Result<OrderTrendVO> getOrderTrend(@RequestParam(required = false, defaultValue = "7") Integer days) {
        int safeDays = Math.min(Math.max(days == null ? DEFAULT_TREND_DAYS : days, DEFAULT_TREND_DAYS), MONTHLY_TREND_DAYS);
        return Result.ok(adminService.getOrderTrend(safeDays));
    }

    @Operation(summary = "获取异常订单列表")
    @GetMapping("/orders/abnormal")
    public Result<List<AbnormalOrderVO>> getAbnormalOrders() {
        return Result.ok(adminService.getAbnormalOrders());
    }

    @Operation(summary = "按筛选条件导出订单 CSV")
    @GetMapping("/orders/export")
    public void exportOrdersFiltered(
            HttpServletResponse response,
            @ModelAttribute OrderSearchCondition condition) throws IOException {
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "orders-filtered-" + LocalDate.now() + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        java.io.OutputStream os = response.getOutputStream();
        os.write(CsvUtils.utf8Bom());
        java.io.OutputStreamWriter osw = new java.io.OutputStreamWriter(os, java.nio.charset.StandardCharsets.UTF_8);
        adminService.exportOrdersFiltered(osw, condition);
    }

    @Operation(summary = "按筛选条件导出航班 CSV")
    @GetMapping("/flights/export")
    public void exportFlightsFiltered(
            HttpServletResponse response,
            @ModelAttribute FlightSearchCondition condition) throws IOException {
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "flights-filtered-" + LocalDate.now() + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        java.io.OutputStream os = response.getOutputStream();
        os.write(CsvUtils.utf8Bom());
        java.io.OutputStreamWriter osw = new java.io.OutputStreamWriter(os, java.nio.charset.StandardCharsets.UTF_8);
        adminService.exportFlightsFiltered(osw, condition);
    }

    @Operation(summary = "强制取消订单（管理员）")
    @PostMapping("/orders/{id}/force-cancel")
    public Result<OrderVO> forceCancelOrder(@PathVariable Long id,
                                            @RequestBody Map<String, String> body) {
        String reason = body != null ? body.get("reason") : null;
        return Result.ok(adminService.forceCancelOrder(id, reason));
    }

    @Operation(summary = "更新订单管理员备注")
    @PostMapping("/orders/{id}/remark")
    public Result<Void> updateOrderRemark(@PathVariable Long id,
                                          @Valid @RequestBody OrderRemarkRequest req) {
        adminService.updateOrderRemark(id, req.getRemark());
        return Result.ok(null);
    }

    @Operation(summary = "批量强制取消订单")
    @PostMapping("/orders/batch-cancel")
    public Result<BatchOperationResultVO> batchCancelOrders(@Valid @RequestBody BatchOrderOperationRequest req) {
        return Result.ok(adminService.batchCancelOrders(req.getOrderIds(), req.getReason()));
    }

    @Operation(summary = "批量导出指定订单 CSV")
    @PostMapping("/orders/batch-export")
    public void batchExportOrders(@RequestBody Map<String, List<Long>> body,
                                  HttpServletResponse response) throws IOException {
        List<Long> orderIds = body != null ? body.get("orderIds") : null;
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "orders-batch-" + System.currentTimeMillis() + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        java.io.OutputStream os = response.getOutputStream();
        os.write(CsvUtils.utf8Bom());
        java.io.OutputStreamWriter osw = new java.io.OutputStreamWriter(os, java.nio.charset.StandardCharsets.UTF_8);
        adminService.batchExportOrders(orderIds, osw);
    }

    @Operation(summary = "审核订单退款申请")
    @PostMapping("/orders/{id}/refund")
    public Result<OrderVO> auditRefund(@PathVariable Long id,
                                       @Valid @RequestBody RefundAuditRequest request) {
        OrderVO order = orderService.auditRefund(id, request.getApproved(), request.getRemark());
        if (Boolean.TRUE.equals(request.getApproved())) {
            // 发起支付网关退款（本地状态已更新，网关退款失败不影响本地退款结果）
            try {
                paymentService.processRefund(id, order.getUserId());
            } catch (Exception e) {
                log.warn("支付网关退款失败，订单{}本地退款已完成: {}", id, e.getMessage());
            }
        }
        return Result.ok(order);
    }

    @Operation(summary = "审核订单改签申请")
    @PostMapping("/orders/{id}/change-audit")
    public Result<Void> auditChangeOrder(@PathVariable Long id,
                                         @Valid @RequestBody RefundAuditRequest request) {
        adminService.auditChangeOrder(id, request.getApproved(), request.getRemark());
        return Result.ok(null);
    }

    // ========================================================================
    // Legacy export endpoints (stream CSV directly to response)
    // ========================================================================

    /**
     * @deprecated Use {@link #exportOrdersS3()} for production (stores in S3,
     *             returns pre-signed URL, avoids large in-memory buffering).
     */
    @Deprecated
    @GetMapping("/export/orders")
    public void exportOrders(HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=orders.csv");
        exportService.exportOrdersToCsv(response.getWriter());
    }

    /**
     * @deprecated Use {@link #exportFlightsS3()} for production.
     */
    @Deprecated
    @GetMapping("/export/flights")
    public void exportFlights(HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=flights.csv");
        exportService.exportFlightsToCsv(response.getWriter());
    }

    // ========================================================================
    // S3-backed export endpoints (store in S3/MinIO, return pre-signed URL)
    // ========================================================================

    /**
     * 实验性端点，仅供 dev 环境测试，前端未调用。
     * 将订单 CSV 导出到 S3/MinIO 并返回预签名下载 URL。
     */
    @Operation(summary = "导出订单 CSV（S3 存储，返回预签名下载链接）[实验性]")
    @PostMapping("/export/orders/s3")
    public Result<Map<String, String>> exportOrdersS3() {
        // @Profile("dev") does nothing on a mapping method, so this "仅供 dev 环境测试"
        // endpoint was live in production -- writing order CSVs (customer PII) into object
        // storage and handing back a pre-signed URL. Gate it for real.
        devOnlyGuard.requireDevProfile("导出订单 CSV 到对象存储");
        try {
            Map<String, String> result = exportService.exportOrdersToCsvS3();
            return Result.ok(result);
        } catch (IOException e) {
            log.error("Failed to export orders to S3", e);
            return Result.fail(HTTP_INTERNAL_SERVER_ERROR, "导出失败: " + e.getMessage());
        }
    }

    /**
     * 实验性端点，仅供 dev 环境测试，前端未调用。
     * 将航班 CSV 导出到 S3/MinIO 并返回预签名下载 URL。
     */
    @Operation(summary = "导出航班 CSV（S3 存储，返回预签名下载链接）[实验性]")
    @PostMapping("/export/flights/s3")
    public Result<Map<String, String>> exportFlightsS3() {
        devOnlyGuard.requireDevProfile("导出航班 CSV 到对象存储");
        try {
            Map<String, String> result = exportService.exportFlightsToCsvS3();
            return Result.ok(result);
        } catch (IOException e) {
            log.error("Failed to export flights to S3", e);
            return Result.fail(HTTP_INTERNAL_SERVER_ERROR, "导出失败: " + e.getMessage());
        }
    }

    @Operation(summary = "修复数据库中文编码")
    @PostMapping("/fix-encoding")
    public Result<String> fixEncoding() {
        adminService.fixEncoding();
        return Result.ok("编码修复完成，请重新查询");
    }

    @GetMapping("/audit-logs")
    @Operation(summary = "查询审计日志")
    public Result<Page<AuditLog>> getAuditLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        PageParamValidator.validate(page, size);
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<AuditLog>()
                // 模糊匹配：审计 action 是全名（UPDATE_USER_ROLE），精确匹配会让
                // 运维输入「UPDATE」得到「暂无数据」，误判为「从未发生」。
                .like(action != null && !action.isBlank(), AuditLog::getAction, action)
                .eq(userId != null, AuditLog::getUserId, userId)
                .orderByDesc(AuditLog::getCreatedAt);
        if (startDate != null && !startDate.isBlank()) {
            wrapper.ge(AuditLog::getCreatedAt, LocalDate.parse(startDate).atStartOfDay());
        }
        if (endDate != null && !endDate.isBlank()) {
            wrapper.lt(AuditLog::getCreatedAt, LocalDate.parse(endDate).plusDays(1).atStartOfDay());
        }
        Page<AuditLog> result = auditLogMapper.selectPage(new Page<>(page, size), wrapper);
        return Result.ok(result);
    }

    @Operation(summary = "导出审计日志 CSV（支持筛选）")
    @GetMapping("/audit-logs/export")
    public void exportAuditLogs(HttpServletResponse response,
                                @RequestParam(required = false) Long userId,
                                @RequestParam(required = false) String action,
                                @RequestParam(required = false) String startDate,
                                @RequestParam(required = false) String endDate) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=audit-logs.csv");
        exportService.exportAuditLogsToCsv(response.getWriter(), userId, action,
                startDate != null && !startDate.isBlank() ? LocalDate.parse(startDate) : null,
                endDate != null && !endDate.isBlank() ? LocalDate.parse(endDate) : null);
    }

    // ── User Management ──────────────────────────────────────────────────

    @Operation(summary = "查询用户列表（支持关键词、角色、状态筛选）")
    @GetMapping("/users")
    public Result<Page<AdminUserVO>> getUserList(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        return Result.ok(adminService.getUserList(keyword, role, status, page, size));
    }

    @Operation(summary = "用户统计聚合（一次返回全部运营指标）")
    @GetMapping("/users/stats")
    public Result<AdminUserStatsVO> getUserStats() {
        return Result.ok(adminService.getUserStats());
    }

    @Operation(summary = "用户增长趋势（按天聚合新增数+累计总数）")
    @GetMapping("/users/growth-trend")
    public Result<UserGrowthTrendVO> getUserGrowthTrend(
            @RequestParam(defaultValue = "30") int days) {
        return Result.ok(adminService.getUserGrowthTrend(days));
    }

    @Operation(summary = "用户行为画像分页列表")
    @GetMapping("/users/behavior")
    public Result<UserBehaviorPageVO> getUserBehavior(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Integer minOrderCount,
            @RequestParam(required = false) BigDecimal minSpend,
            @RequestParam(defaultValue = "totalSpend") String sortBy,
            @RequestParam(defaultValue = "desc") String sortOrder) {
        return Result.ok(adminService.getUserBehaviorPage(page, size, minOrderCount, minSpend, sortBy, sortOrder));
    }

    @Operation(summary = "获取用户详情")
    @GetMapping("/users/{id}")
    public Result<AdminUserDetailVO> getUserDetail(@PathVariable Long id) {
        return Result.ok(adminService.getUserDetail(id));
    }

    @Operation(summary = "修改用户角色")
    @PutMapping("/users/{id}/role")
    public Result<Void> updateUserRole(@PathVariable Long id,
                                       @Valid @RequestBody UpdateUserRoleRequest request) {
        adminService.updateUserRole(id, request.getRole());
        return Result.ok(null);
    }

    @Operation(summary = "启用/禁用用户账号")
    @PutMapping("/users/{id}/status")
    public Result<Void> updateUserStatus(@PathVariable Long id,
                                         @Valid @RequestBody UpdateUserStatusRequest request) {
        adminService.updateUserStatus(id, Boolean.TRUE.equals(request.getEnabled()));
        return Result.ok(null);
    }

    @Operation(summary = "重置用户密码（生成临时密码并返回给管理员）")
    @PostMapping("/users/{id}/reset-password")
    public Result<?> resetUserPassword(@PathVariable Long id) {
        String tempPassword = adminService.resetUserPassword(id);

        // The plaintext password is returned on purpose.
        //
        // This endpoint used to return only a message, on the assumption that the user had been
        // notified. They had not: NotificationService writes an in-app notification and logs a
        // line -- there is no mail or SMS gateway -- so the account was left with a password
        // that existed only inside this request. The user could not log in with the old password
        // and had no way to learn the new one. Returning it here is what makes the feature
        // usable; the caller is an authenticated ADMIN who could set the password anyway.
        // It is deliberately never logged.
        return Result.ok(Map.of(
                "message", "密码已重置。请通过安全渠道将临时密码告知用户，并提示其登录后立即修改。",
                "tempPassword", tempPassword));
    }

    @Operation(summary = "批量启用/禁用用户账号（带 ADMIN/自身保护）")
    @PostMapping("/users/batch-status")
    public Result<BatchUpdateUserStatusResultVO> batchUpdateUserStatus(
            @Valid @RequestBody BatchUpdateUserStatusRequest request) {
        Long currentAdminId = SecurityUtil.getCurrentUserId();
        return Result.ok(adminService.batchUpdateUserStatus(
                request.getUserIds(), request.getEnabled(), currentAdminId));
    }

    @Operation(summary = "按筛选条件导出用户列表 CSV")
    @GetMapping("/users/export")
    public void exportUsers(
            HttpServletResponse response,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String status) throws IOException {
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "users-filtered-" + LocalDate.now() + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        java.io.Writer writer = new java.io.OutputStreamWriter(
                response.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8);
        adminService.exportUsersFiltered(writer, keyword, role, status);
        writer.flush();
    }

    // ── Seat Management ──────────────────────────────────────────────────

    @Operation(summary = "获取航班的全部座位（含购买者信息）")
    @GetMapping("/seats/{flightId}")
    public Result<List<com.flight.dto.response.SeatVO>> getSeats(@PathVariable Long flightId) {
        List<com.flight.dto.response.SeatVO> seats = seatService.getSeatsByFlightId(flightId);
        return Result.ok(seats);
    }

    @Operation(summary = "获取航班已售座位及购买者明细")
    @GetMapping("/seats/{flightId}/sold")
    public Result<com.flight.dto.response.SoldSeatSummaryVO> getSoldSeats(@PathVariable Long flightId) {
        List<com.flight.dto.response.SeatVO> seats = seatService.getSeatsByFlightId(flightId);
        List<com.flight.dto.response.SoldSeatVO> sold = seats.stream()
                .filter(s -> "SOLD".equals(s.getStatus()))
                .map(s -> com.flight.dto.response.SoldSeatVO.builder()
                        .seatId(s.getId())
                        .seatNo(s.getSeatNo())
                        .cabinClass(s.getCabinClassName())
                        .price(s.getPrice())
                        .buyerName(s.getBuyerName() != null ? s.getBuyerName() : "-")
                        .orderNo(s.getOrderNo() != null ? s.getOrderNo() : "-")
                        .build())
                .collect(Collectors.toList());
        com.flight.dto.response.SoldSeatSummaryVO summary =
                com.flight.dto.response.SoldSeatSummaryVO.builder()
                        .flightId(flightId)
                        .totalSold(sold.size())
                        .totalSeats(seats.size())
                        .seats(sold)
                        .build();
        return Result.ok(summary);
    }

    @Operation(summary = "管理员手动设置座位状态")
    @PutMapping("/seats/{seatId}/status")
    public Result<String> setSeatStatus(@PathVariable Long seatId,
                                         @RequestBody Map<String, String> body) {
        String status = body.get("status");
        if (status == null || !List.of("AVAILABLE", "SOLD", "LOCKED").contains(status.toUpperCase(Locale.ROOT))) {
            return Result.fail("状态必须是 AVAILABLE、SOLD 或 LOCKED");
        }
        Seat seat = seatMapper.selectById(seatId);
        if (seat == null) {
            return Result.fail("座位不存在");
        }
        String oldStatus = Seat.statusToString(seat.getStatus());
        String newStatus = status.toUpperCase(Locale.ROOT);
        // 复用 SeatService 的 Redis 分布式锁，防止并发预订冲突
        int affected = seatService.lockSeat(seatId, newStatus);
        if (affected == 0) {
            return Result.fail("座位状态已被其他操作修改，请刷新后重试");
        }
        adminService.logAudit("SET_SEAT_STATUS", "SEAT", seatId,
                "设置座位 " + seat.getSeatNo() + " 状态为 " + newStatus,
                oldStatus, newStatus, "SUCCESS");
        // 若该座位被候补用户预留（LOCKED），管理端改走其它状态会让候补记录仍误以为已预留；
        // 先解除对应预留再变更，保持候补与座位状态一致。
        if (!"LOCKED".equals(newStatus)) {
            waitingService.expireReservationsForSeats(List.of(seatId));
        }
        // 仅当 SOLD→AVAILABLE 时才通知候补队列（AVAILABLE→SOLD 等反向操作不应通知）
        if ("SOLD".equals(oldStatus) && "AVAILABLE".equals(newStatus)) {
            waitingService.notifyNext(seat.getFlightId());
        }
        return Result.ok("座位 " + seat.getSeatNo() + " 已更新为 " + newStatus);
    }

    @Operation(summary = "释放座位（将 SOLD 改为 AVAILABLE，不退款）")
    @PutMapping("/seats/{seatId}/release")
    public Result<String> releaseSeat(@PathVariable Long seatId) {
        Seat seat = seatMapper.selectById(seatId);
        if (seat == null) {
            return Result.fail("座位不存在");
        }
        if (seat.getStatus() == null || seat.getStatus() != Seat.STATUS_SOLD) {
            return Result.fail("座位当前状态为 " + Seat.statusToString(seat.getStatus()) + "，无法释放");
        }
        // 处理关联订单：存在关联订单时阻止裸释放，需先处理订单
        Order relatedOrder = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getSeatId, seatId).last("LIMIT 1"));
        if (relatedOrder != null) {
            return Result.fail("该座位关联订单 " + relatedOrder.getOrderNo() + "，请先处理订单");
        }
        // 复用 SeatService 的 Redis 分布式锁
        seatService.releaseSeat(seatId);
        // 释放座位后通知候补队列下一位用户（与 OrderService.cancelOrder 行为一致）
        waitingService.notifyNext(seat.getFlightId());
        adminService.logAudit("RELEASE_SEAT", "SEAT", seatId,
                "释放座位 " + seat.getSeatNo() + " 为 AVAILABLE",
                "SOLD", "AVAILABLE", "SUCCESS");
        return Result.ok("座位 " + seat.getSeatNo() + " 已释放为 AVAILABLE");
    }

    @Operation(summary = "批量设置座位状态")
    @PutMapping("/seats/batch/status")
    @Transactional
    public Result<Map<String, Object>> batchSetSeatStatus(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Integer> seatIdInts = (List<Integer>) body.get("seatIds");
        String status = (String) body.get("status");

        if (seatIdInts == null || seatIdInts.isEmpty()) {
            return Result.fail("座位ID列表不能为空");
        }
        if (seatIdInts.size() > MAX_BATCH_SEAT_IDS) {
            return Result.fail("单次批量操作不能超过500个座位");
        }
        if (status == null) {
            return Result.fail("状态不能为空");
        }
        String upperStatus = status.toUpperCase(Locale.ROOT);
        if (!List.of("AVAILABLE", "SOLD", "LOCKED").contains(upperStatus)) {
            return Result.fail("状态必须是 AVAILABLE、SOLD 或 LOCKED");
        }

        List<Long> seatIds = seatIdInts.stream().map(Integer::longValue).collect(Collectors.toList());
        int statusCode = Seat.statusFromString(upperStatus);

        // 查询现有座位以计算 skipped
        List<Seat> existingSeats = seatMapper.selectBatchIds(seatIds);
        List<Long> existingIds = existingSeats.stream().map(Seat::getId).collect(Collectors.toList());
        int skipped = seatIds.size() - existingIds.size();

        if (existingIds.isEmpty()) {
            return Result.fail("指定的座位均不存在");
        }

        // Releasing seats (-> AVAILABLE) must not touch a seat that an order points at: that
        // puts an already-sold seat back on sale and lets it be booked a second time.
        // batch/release already refuses such requests outright (see its "校验所有座位无关联订单"
        // block); this generic setter accepted AVAILABLE with no check at all and was
        // therefore a second route to the same oversell. Occupied seats are skipped and
        // reported instead of failing the whole request, which matches this endpoint's
        // existing affected/skipped contract. SOLD / LOCKED do not free a seat, so they are
        // left untouched.
        final List<Seat> seatsToUpdate;
        final List<Long> idsToUpdate;
        if ("AVAILABLE".equals(upperStatus)) {
            Set<Long> occupiedSeatIds = orderMapper.selectList(
                            new LambdaQueryWrapper<Order>()
                                    .select(Order::getSeatId)
                                    .in(Order::getSeatId, existingIds))
                    .stream()
                    .map(Order::getSeatId)
                    .filter(java.util.Objects::nonNull)
                    .collect(Collectors.toSet());
            if (occupiedSeatIds.isEmpty()) {
                seatsToUpdate = existingSeats;
                idsToUpdate = existingIds;
            } else {
                seatsToUpdate = existingSeats.stream()
                        .filter(s -> !occupiedSeatIds.contains(s.getId()))
                        .collect(Collectors.toList());
                idsToUpdate = existingIds.stream()
                        .filter(id -> !occupiedSeatIds.contains(id))
                        .collect(Collectors.toList());
                skipped += occupiedSeatIds.size();
                log.warn("batchSetSeatStatus: skipping {} seat(s) that belong to orders, flight seat ids={}",
                        occupiedSeatIds.size(), occupiedSeatIds);
            }
            if (idsToUpdate.isEmpty()) {
                return Result.fail("所选座位均关联订单，无法释放；请先处理对应订单");
            }
        } else {
            seatsToUpdate = existingSeats;
            idsToUpdate = existingIds;
        }

        // 记录变更前状态摘要用于审计日志
        String beforeSummary = seatsToUpdate.stream()
                .map(s -> s.getSeatNo() + "=" + Seat.statusToString(s.getStatus()))
                .collect(Collectors.joining(", "));

        int affected = seatMapper.batchUpdateStatusByIds(idsToUpdate, statusCode);
        // 释放/改售被候补预留的座位时，解除对应候补预留，避免候补记录与座位状态不一致
        if (affected > 0 && !"LOCKED".equals(upperStatus)) {
            waitingService.expireReservationsForSeats(idsToUpdate);
        }
        // DB 更新成功后在事务提交后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
        if (affected > 0) {
            final Set<Long> flightIds = seatsToUpdate.stream()
                    .map(Seat::getFlightId)
                    .collect(Collectors.toSet());
            // 收集 SOLD→AVAILABLE 涉及的 flightId 集合（仅这些情况需要通知候补队列，
            // AVAILABLE→SOLD 等反向操作不应触发候补通知，否则候补用户被通知后无座会重新排队）
            final Set<Long> soldToAvailableFlightIds = "AVAILABLE".equals(upperStatus)
                    ? seatsToUpdate.stream()
                            .filter(s -> s.getStatus() != null && s.getStatus() == Seat.STATUS_SOLD)
                            .map(Seat::getFlightId)
                            .collect(Collectors.toSet())
                    : Set.of();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (Long fid : flightIds) {
                        seatService.recomputeSummaryThrottled(fid);
                        cacheService.evictFlightRelatedCache(fid);
                    }
                    for (Long fid : soldToAvailableFlightIds) {
                        waitingService.notifyNext(fid);
                    }
                }
            });
        }

        adminService.logAudit("BATCH_SET_SEAT_STATUS", "SEAT", null,
                "批量设置 " + affected + " 个座位状态为 " + upperStatus + " (座位: "
                        + seatsToUpdate.stream().map(Seat::getSeatNo).limit(SEAT_NO_PREVIEW_LIMIT).collect(Collectors.joining(","))
                        + (seatsToUpdate.size() > SEAT_NO_PREVIEW_LIMIT ? "..." : "") + ")",
                beforeSummary, upperStatus, "SUCCESS");

        Map<String, Object> result = new HashMap<>();
        result.put("affected", affected);
        result.put("skipped", skipped);
        return Result.ok(result);
    }

    @Operation(summary = "批量释放已售座位（校验关联订单）")
    @PutMapping("/seats/batch/release")
    @Transactional
    public Result<Map<String, Object>> batchReleaseSeats(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Integer> seatIdInts = (List<Integer>) body.get("seatIds");

        if (seatIdInts == null || seatIdInts.isEmpty()) {
            return Result.fail("座位ID列表不能为空");
        }
        if (seatIdInts.size() > MAX_BATCH_SEAT_IDS) {
            return Result.fail("单次批量操作不能超过500个座位");
        }

        List<Long> seatIds = seatIdInts.stream().map(Integer::longValue).collect(Collectors.toList());
        List<Seat> seats = seatMapper.selectBatchIds(seatIds);

        if (seats.isEmpty()) {
            return Result.fail("指定的座位均不存在");
        }

        // 校验所有座位为 SOLD 状态
        List<String> nonSoldSeats = seats.stream()
                .filter(s -> s.getStatus() == null || s.getStatus() != Seat.STATUS_SOLD)
                .map(Seat::getSeatNo)
                .collect(Collectors.toList());
        if (!nonSoldSeats.isEmpty()) {
            return Result.fail("以下座位非已售状态，无法释放: " + String.join(", ", nonSoldSeats));
        }

        // 校验所有座位无关联订单
        List<Long> seatIdLongs = seats.stream().map(Seat::getId).collect(Collectors.toList());
        List<Order> relatedOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().in(Order::getSeatId, seatIdLongs));
        if (!relatedOrders.isEmpty()) {
            String orderNos = relatedOrders.stream()
                    .map(Order::getOrderNo)
                    .limit(ORDER_NO_PREVIEW_LIMIT)
                    .collect(Collectors.joining(", "));
            return Result.fail("以下座位关联订单，请先处理订单: " + orderNos);
        }

        // 批量释放
        int affected = seatMapper.batchUpdateStatusByIds(seatIdLongs, Seat.STATUS_AVAILABLE);
        // DB 更新成功后在事务提交后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
        if (affected > 0) {
            final Set<Long> flightIds = seats.stream()
                    .map(Seat::getFlightId)
                    .collect(Collectors.toSet());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (Long fid : flightIds) {
                        seatService.recomputeSummaryThrottled(fid);
                        cacheService.evictFlightRelatedCache(fid);
                        waitingService.notifyNext(fid);
                    }
                }
            });
        }

        String seatNos = seats.stream().map(Seat::getSeatNo).limit(SEAT_NO_PREVIEW_LIMIT)
                .collect(Collectors.joining(","));
        adminService.logAudit("BATCH_RELEASE_SEATS", "SEAT", null,
                "批量释放 " + affected + " 个已售座位为 AVAILABLE (座位: " + seatNos
                        + (seats.size() > SEAT_NO_PREVIEW_LIMIT ? "..." : "") + ")",
                "SOLD", "AVAILABLE", "SUCCESS");

        Map<String, Object> result = new HashMap<>();
        result.put("affected", affected);
        result.put("skipped", seatIds.size() - seats.size());
        return Result.ok(result);
    }

    @Operation(summary = "批量重置航班的全部座位为可用（跳过已关联订单的座位）")
    @PostMapping("/seats/reset/{flightId}")
    @Transactional
    public Result<String> resetAllSeats(@PathVariable Long flightId) {
        // SECURITY/CORRECTNESS: never free a seat that an order points at.
        //
        // This used to reset EVERY seat of the flight, including SOLD ones, with no order
        // check at all. A seat belonging to a PAID order therefore went back on sale and
        // could be booked a second time -- the admin UI could manufacture double bookings
        // (and the accompanying summary recompute then advertised the wrong availability).
        // The single-seat release path already refuses when any order references the seat;
        // batch/release refuses too. This one simply lacked the guard.
        Long occupied;
        try {
            occupied = orderMapper.selectCount(
                    new LambdaQueryWrapper<Order>().inSql(Order::getSeatId,
                            "SELECT id FROM seats WHERE flight_id = " + flightId));
        } catch (RuntimeException e) {
            // A count failure must not silently downgrade into "reset everything" -- that is
            // the exact behaviour this guard exists to prevent.
            log.error("Refusing to reset seats for flight {}: could not determine which seats are occupied", flightId, e);
            return Result.fail("无法确认座位占用情况，已中止重置");
        }
        if (occupied != null && occupied > 0) {
            log.info("resetAllSeats for flight {} will skip {} seat(s) referenced by orders", flightId, occupied);
        }

        // Single UPDATE statement instead of N individual updates
        // 递增 version 字段维持乐观锁语义
        LambdaUpdateWrapper<Seat> wrapper = new LambdaUpdateWrapper<Seat>()
                .eq(Seat::getFlightId, flightId)
                .notExists("SELECT 1 FROM orders o WHERE o.seat_id = seats.id")
                .set(Seat::getStatus, Seat.STATUS_AVAILABLE)
                .setSql("version = version + 1");
        int affected = seatMapper.update(null, wrapper);
        // 重置会释放被候补预留的座位，同步解除这些候补预留
        if (affected > 0) {
            waitingService.expireReservationsForFlight(flightId);
        }
        // DB 更新成功后在事务提交后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
        if (affected > 0) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    seatService.recomputeSummaryThrottled(flightId);
                    cacheService.evictFlightRelatedCache(flightId);
                    waitingService.notifyNext(flightId);
                }
            });
        }
        adminService.logAudit("RESET_ALL_SEATS", "SEAT", null,
                "重置航班 " + flightId + " 全部 " + affected + " 个座位为 AVAILABLE",
                null, null, "SUCCESS");
        return Result.ok("已重置 " + affected + " 个座位为 AVAILABLE");
    }

    @Operation(summary = "批量设置航班座位（随机售出指定比例）")
    @PostMapping("/seats/randomize/{flightId}")
    @Transactional
    public Result<String> randomizeSeats(@PathVariable Long flightId,
                                          @RequestBody Map<String, Object> body) {
        double ratio = body.get("ratio") != null ? ((Number) body.get("ratio")).doubleValue() : DEFAULT_RANDOMIZE_RATIO;
        if (ratio < 0 || ratio > 1) {
            return Result.fail("比例必须在 0-1 之间");
        }
        List<Seat> seats = seatMapper.selectList(
                new LambdaQueryWrapper<Seat>().eq(Seat::getFlightId, flightId));
        if (seats.isEmpty()) {
            return Result.ok("未找到航班座位，已随机设置 0/0 个座位为 SOLD（比例 " + ratio + "）");
        }
        // 仅对 AVAILABLE 状态的座位进行随机售出，保留 SOLD 和 LOCKED 座位不变
        List<Seat> availableSeats = seats.stream()
                .filter(s -> s.getStatus() != null && s.getStatus() == Seat.STATUS_AVAILABLE)
                .collect(Collectors.toList());
        if (availableSeats.isEmpty()) {
            return Result.ok("未找到可用座位（AVAILABLE），已随机设置 0/" + seats.size() + " 个座位为 SOLD（比例 " + ratio + "）");
        }
        // 按 ratio 从可用座位中随机选择设为 SOLD
        List<Long> soldIds = new ArrayList<>();
        for (Seat s : availableSeats) {
            if (Math.random() < ratio) {
                soldIds.add(s.getId());
            }
        }
        int soldAffected = 0;
        if (!soldIds.isEmpty()) {
            soldAffected = seatMapper.batchUpdateStatusByIds(soldIds, Seat.STATUS_SOLD);
        }
        // DB 更新成功后在事务提交后重算 summary 并清除全部搜索缓存，避免刷新返回旧数据
        if (soldAffected > 0) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    seatService.recomputeSummaryThrottled(flightId);
                    cacheService.evictFlightRelatedCache(flightId);
                }
            });
        }
        adminService.logAudit("RANDOMIZE_SEATS", "SEAT", null,
                "随机设置航班 " + flightId + " 座位: " + soldAffected + "/" + availableSeats.size()
                        + " 可用座位设为 SOLD（比例 " + ratio + "），总座位 " + seats.size(),
                null, null, "SUCCESS");
        return Result.ok("已随机设置 " + soldAffected + "/" + availableSeats.size() + " 个可用座位为 SOLD（比例 " + ratio
                + "），总座位 " + seats.size() + "，实际更新行数 " + soldAffected);
    }

    // ── Airport Management ─────────────────────────────────────────────────

    @Operation(summary = "查询机场列表（支持关键词搜索）")
    @GetMapping("/airports")
    public Result<com.baomidou.mybatisplus.extension.plugins.pagination.Page<Airport>> getAirports(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        return Result.ok(airportService.listAirports(keyword, page, size));
    }

    @Operation(summary = "新增机场")
    @PostMapping("/airports")
    public Result<Airport> createAirport(@Valid @RequestBody AirportRequest request) {
        Airport airport = airportService.createAirport(request.code(), request.name(), request.city());
        adminService.logAudit("CREATE_AIRPORT", "AIRPORT", airport.getId(),
                "创建机场: " + airport.getCode() + " " + airport.getName(), null, null, "SUCCESS");
        return Result.ok(airport);
    }

    @Operation(summary = "编辑机场")
    @PutMapping("/airports/{id}")
    public Result<Airport> updateAirport(@PathVariable Long id,
                                          @Valid @RequestBody AirportRequest request) {
        Airport airport = airportService.updateAirport(id,
                request.code(), request.name(), request.city());
        adminService.logAudit("UPDATE_AIRPORT", "AIRPORT", id,
                "更新机场: " + airport.getCode(), null, null, "SUCCESS");
        return Result.ok(airport);
    }

    @Operation(summary = "查询机场关联的航班数（删除前检查）")
    @GetMapping("/airports/{id}/related-flights")
    public Result<Map<String, Object>> getRelatedFlights(@PathVariable Long id) {
        int count = airportService.countRelatedFlights(id);
        return Result.ok(Map.of("count", count, "canDelete", count == 0));
    }

    @Operation(summary = "删除机场")
    @DeleteMapping("/airports/{id}")
    public Result<String> deleteAirport(@PathVariable Long id) {
        airportService.deleteAirport(id);
        adminService.logAudit("DELETE_AIRPORT", "AIRPORT", id,
                "删除机场 id=" + id, null, null, "SUCCESS");
        return Result.ok("机场已删除");
    }

    // ── Aircraft Management ────────────────────────────────────────────────

    @Operation(summary = "查询机型列表（支持关键词搜索）")
    @GetMapping("/aircraft")
    public Result<com.baomidou.mybatisplus.extension.plugins.pagination.Page<Aircraft>> getAircraft(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        return Result.ok(aircraftService.list(keyword, page, size));
    }

    @Operation(summary = "获取全部机型列表（供下拉选择用）")
    @GetMapping("/aircraft/all")
    public Result<List<Aircraft>> getAllAircraft() {
        return Result.ok(aircraftService.listAll());
    }

    @Operation(summary = "获取机型统计数据（各机型关联航班数等）")
    @GetMapping("/aircraft/stats")
    public Result<List<Map<String, Object>>> getAircraftStats() {
        return Result.ok(aircraftService.getStats());
    }

    @Operation(summary = "新增机型")
    @PostMapping("/aircraft")
    public Result<Aircraft> createAircraft(@RequestBody Map<String, Object> body) {
        Aircraft a = aircraftService.create(toAircraftRequest(body));
        adminService.logAudit("CREATE_AIRCRAFT", "AIRCRAFT", a.getId(),
                "创建机型: " + a.getCode() + " " + a.getModel(), null, null, "SUCCESS");
        return Result.ok(a);
    }

    @Operation(summary = "编辑机型")
    @PutMapping("/aircraft/{id}")
    public Result<Aircraft> updateAircraft(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Aircraft a = aircraftService.update(id, toAircraftRequest(body));
        adminService.logAudit("UPDATE_AIRCRAFT", "AIRCRAFT", id,
                "更新机型: " + a.getCode(), null, null, "SUCCESS");
        return Result.ok(a);
    }

    @Operation(summary = "删除机型")
    @DeleteMapping("/aircraft/{id}")
    public Result<String> deleteAircraft(@PathVariable Long id) {
        aircraftService.delete(id);
        adminService.logAudit("DELETE_AIRCRAFT", "AIRCRAFT", id,
                "删除机型 id=" + id, null, null, "SUCCESS");
        return Result.ok("机型已删除");
    }

    // ── Route Management ────────────────────────────────────────────────

    @Operation(summary = "查询航线列表（支持出发/到达机场、启用状态筛选与关键词搜索）")
    @GetMapping("/routes")
    public Result<Page<Route>> getRoutes(
            @RequestParam(required = false) String fromCode,
            @RequestParam(required = false) String toCode,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        return Result.ok(routeService.listRoutes(fromCode, toCode, enabled, keyword, page, size));
    }

    @Operation(summary = "新增航线")
    @PostMapping("/routes")
    public Result<Route> createRoute(@Valid @RequestBody RouteRequest request) {
        Route route = routeService.create(request.fromCode(), request.toCode(),
                request.enabled(), request.dailyMinFlights(), request.priority());
        adminService.logAudit("CREATE_ROUTE", "ROUTE", route.getId(),
                "创建航线: " + route.getFromCode() + "-" + route.getToCode(), null, null, "SUCCESS");
        return Result.ok(route);
    }

    @Operation(summary = "编辑航线（出发/到达机场不可修改）")
    @PutMapping("/routes/{id}")
    public Result<Route> updateRoute(@PathVariable Long id,
                                     @Valid @RequestBody RouteRequest request) {
        Route route = routeService.update(id, request.enabled(),
                request.dailyMinFlights(), request.priority());
        adminService.logAudit("UPDATE_ROUTE", "ROUTE", id,
                "更新航线: " + route.getFromCode() + "-" + route.getToCode(), null, null, "SUCCESS");
        return Result.ok(route);
    }

    @Operation(summary = "启用/停用航线")
    @PutMapping("/routes/{id}/status")
    public Result<Void> updateRouteStatus(@PathVariable Long id,
                                          @RequestParam boolean enabled) {
        routeService.updateStatus(id, enabled);
        adminService.logAudit("UPDATE_ROUTE_STATUS", "ROUTE", id,
                "启停航线: " + (enabled ? "启用" : "停用"), null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "调整航线优先级")
    @PutMapping("/routes/{id}/priority")
    public Result<Void> updateRoutePriority(@PathVariable Long id,
                                             @RequestParam int priority) {
        routeService.updatePriority(id, priority);
        adminService.logAudit("UPDATE_ROUTE_PRIORITY", "ROUTE", id,
                "更新航线优先级: " + priority, null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "删除航线")
    @DeleteMapping("/routes/{id}")
    public Result<String> deleteRoute(@PathVariable Long id) {
        routeService.delete(id);
        adminService.logAudit("DELETE_ROUTE", "ROUTE", id,
                "删除航线 id=" + id, null, null, "SUCCESS");
        return Result.ok("航线已删除");
    }

    // ── Pricing Rule Management ─────────────────────────────────────────

    @Operation(summary = "查询定价规则列表（支持出发/到达机场、启用状态筛选与关键词搜索）")
    @GetMapping("/pricing-rules")
    public Result<Page<PricingRule>> getPricingRules(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String fromCode,
            @RequestParam(required = false) String toCode,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        return Result.ok(pricingRuleService.listRules(keyword, fromCode, toCode, enabled, page, size));
    }

    @Operation(summary = "新增定价规则")
    @PostMapping("/pricing-rules")
    public Result<PricingRule> createPricingRule(@Valid @RequestBody PricingRuleRequest request) {
        PricingRule rule = pricingRuleService.create(request);
        adminService.logAudit("CREATE_PRICING_RULE", "PRICING_RULE", rule.getId(),
                "创建定价规则: " + rule.getName(), null, null, "SUCCESS");
        return Result.ok(rule);
    }

    @Operation(summary = "编辑定价规则")
    @PutMapping("/pricing-rules/{id}")
    public Result<PricingRule> updatePricingRule(@PathVariable Long id,
                                                 @Valid @RequestBody PricingRuleRequest request) {
        PricingRule rule = pricingRuleService.update(id, request);
        adminService.logAudit("UPDATE_PRICING_RULE", "PRICING_RULE", id,
                "更新定价规则: " + rule.getName(), null, null, "SUCCESS");
        return Result.ok(rule);
    }

    // The admin UI has always offered a "优先级" control for pricing rules
    // (PricingRuleManagement.tsx -> updateAdminPricingRulePriority -> PUT .../priority),
    // but this endpoint did not exist, so every edit failed with a 404. Routes gained their
    // /priority endpoint (see updateRoutePriority) and pricing rules did not -- the service
    // method PricingRuleService.updatePriority was already there, only the route was missing.
    @Operation(summary = "调整定价规则优先级")
    @PutMapping("/pricing-rules/{id}/priority")
    public Result<Void> updatePricingRulePriority(@PathVariable Long id,
                                                   @RequestParam int priority) {
        pricingRuleService.updatePriority(id, priority);
        adminService.logAudit("UPDATE_PRICING_RULE_PRIORITY", "PRICING_RULE", id,
                "更新定价规则优先级: " + priority, null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "启用/停用定价规则")
    @PutMapping("/pricing-rules/{id}/status")
    public Result<Void> updatePricingRuleStatus(@PathVariable Long id,
                                                @RequestParam boolean enabled) {
        pricingRuleService.updateStatus(id, enabled);
        adminService.logAudit("UPDATE_PRICING_RULE_STATUS", "PRICING_RULE", id,
                "启停定价规则: " + (enabled ? "启用" : "停用"), null, null, "SUCCESS");
        return Result.ok(null);
    }

    @Operation(summary = "删除定价规则")
    @DeleteMapping("/pricing-rules/{id}")
    public Result<String> deletePricingRule(@PathVariable Long id) {
        pricingRuleService.delete(id);
        adminService.logAudit("DELETE_PRICING_RULE", "PRICING_RULE", id,
                "删除定价规则 id=" + id, null, null, "SUCCESS");
        return Result.ok("定价规则已删除");
    }

    @Operation(summary = "试算定价规则（dry-run，预览航线+日期的规则前后价格）")
    @PostMapping("/pricing-rules/preview")
    public Result<PricePreviewVO> previewPricingRule(
            @RequestParam String fromCode,
            @RequestParam String toCode,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.TIME) LocalTime depTime,
            @RequestParam(required = false) String airlineCode,
            @RequestParam(required = false) String aircraftType) {
        if (fromCode.equals(toCode)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "出发与到达机场不能相同");
        }
        LocalTime time = (depTime != null) ? depTime : LocalTime.NOON;
        return Result.ok(pricingService.previewPrice(fromCode, toCode, time, date, airlineCode, aircraftType));
    }

    // ========================================================================
    // Finance Dashboard (财务看板 enhance-finance-dashboard)
    // ========================================================================

    @Operation(summary = "获取财务总览KPI（今日/本月/本年收入与订单、退款、退款率、净收入、ARPU）")
    @GetMapping("/finance/overview")
    public Result<FinanceOverviewVO> financeOverview() {
        return Result.ok(adminService.getFinanceOverview());
    }

    @Operation(summary = "多维度收入分析（按航线/航空公司/舱位/会员等级分组）")
    @GetMapping("/finance/revenue-by-dimension")
    public Result<RevenueByDimensionVO> revenueByDimension(
            @RequestParam String dimension,
            @RequestParam(defaultValue = "30") int days) {
        if (!ALLOWED_REVENUE_DIMENSIONS.contains(dimension)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "dimension 只能为 route/airline/cabin/memberLevel");
        }
        if (!ALLOWED_FINANCE_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getRevenueByDimension(dimension, days));
    }

    @Operation(summary = "退款分析（退款率趋势 + 退款原因 Top10 + 争议订单）")
    @GetMapping("/finance/refund-analysis")
    public Result<RefundAnalysisVO> refundAnalysis(
            @RequestParam(defaultValue = "7") int days) {
        if (!ALLOWED_FINANCE_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getRefundAnalysis(days));
    }

    @Operation(summary = "支付渠道统计（各渠道成功率/金额/平均时长 + 失败原因 Top10）")
    @GetMapping("/finance/payment-channels")
    public Result<PaymentChannelStatsVO> paymentChannelStats(
            @RequestParam(defaultValue = "7") int days) {
        if (!ALLOWED_FINANCE_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getPaymentChannelStats(days));
    }

    @Operation(summary = "应收账款账龄分析（PENDING 订单按账龄分 5 档）")
    @GetMapping("/finance/receivables-aging")
    public Result<ReceivablesAgingVO> receivablesAging() {
        return Result.ok(adminService.getReceivablesAging());
    }

    @Operation(summary = "月度报表（汇总 + 日趋势 + Top航线 + Top航空公司 + 退款摘要 + 支付摘要）")
    @GetMapping("/finance/monthly-report")
    public Result<MonthlyReportVO> monthlyReport(
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) {
        LocalDate now = LocalDate.now();
        int y = year != null ? year : now.getYear();
        int m = month != null ? month : now.getMonthValue();
        if (m < 1 || m > MONTHS_PER_YEAR) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "month 必须在 1-12 之间");
        }
        return Result.ok(adminService.getMonthlyReport(y, m));
    }

    @Operation(summary = "导出月度报表为 CSV（项目无 PDF 依赖，降级为 CSV 导出）")
    @GetMapping("/finance/monthly-report/export")
    public void exportMonthlyReport(
            HttpServletResponse response,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) throws IOException {
        LocalDate now = LocalDate.now();
        int y = year != null ? year : now.getYear();
        int m = month != null ? month : now.getMonthValue();
        if (m < 1 || m > MONTHS_PER_YEAR) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "month 必须在 1-12 之间");
            return;
        }
        response.setContentType("text/csv; charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        String filename = "monthly-report-" + y + "-" + String.format("%02d", m) + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        // UTF-8 BOM for Excel detection
        java.io.OutputStream os = response.getOutputStream();
        os.write(CsvUtils.utf8Bom());
        adminService.exportMonthlyReport(y, m, os);
    }

    /** 把机型请求体（JSON Map）转换为参数对象，保持与既有 HTTP 契约一致。 */
    private AircraftRequest toAircraftRequest(Map<String, Object> body) {
        return AircraftRequest.builder()
                .code((String) body.get("code"))
                .manufacturer((String) body.get("manufacturer"))
                .model((String) body.get("model"))
                .category((String) body.get("category"))
                .economySeats(toInt(body.get("economySeats")))
                .businessSeats(toInt(body.get("businessSeats")))
                .firstSeats(toInt(body.get("firstSeats")))
                .maxRangeKm(toInt(body.get("maxRangeKm")))
                .cruiseSpeedKmh(toInt(body.get("cruiseSpeedKmh")))
                .build();
    }

    private Integer toInt(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(v.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ========================================================================
    // Flight Monitor Dashboard (航班运营监控大屏 enhance-flight-monitor-dashboard)
    // ========================================================================

    @Operation(summary = "航班监控总览（今日计划/已起飞/已到达/延误/取消/正常/上座率/执行率/旅客数/收入）")
    @GetMapping("/flight-monitor/overview")
    public Result<FlightMonitorOverviewVO> flightMonitorOverview() {
        return Result.ok(adminService.getFlightMonitorOverview());
    }

    @Operation(summary = "航班状态分布（今日按 status 分组 count 与 percentage）")
    @GetMapping("/flight-monitor/status-distribution")
    public Result<FlightStatusDistributionVO> flightStatusDistribution() {
        return Result.ok(adminService.getFlightStatusDistribution());
    }

    @Operation(summary = "上座率热力图（按航线分组，date 可选默认今日）")
    @GetMapping("/flight-monitor/load-factor-heatmap")
    public Result<LoadFactorHeatmapVO> loadFactorHeatmap(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(adminService.getLoadFactorHeatmap(date));
    }

    @Operation(summary = "航线执行率（按航线分组，days 限 7/30）")
    @GetMapping("/flight-monitor/route-execution")
    public Result<RouteExecutionVO> routeExecution(
            @RequestParam(defaultValue = "7") int days) {
        if (!ALLOWED_FLIGHT_MONITOR_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getRouteExecution(days));
    }

    @Operation(summary = "机型利用率（按机型分组，days 限 7/30）")
    @GetMapping("/flight-monitor/aircraft-utilization")
    public Result<AircraftUtilizationVO> aircraftUtilization(
            @RequestParam(defaultValue = "7") int days) {
        if (!ALLOWED_FLIGHT_MONITOR_DAYS.contains(days)) {
            return Result.fail(HttpStatus.BAD_REQUEST.value(), "days 只能为 7 或 30");
        }
        return Result.ok(adminService.getAircraftUtilization(days));
    }

    @Operation(summary = "航班告警（今日异常：延误/取消/低上座率/超时未起飞）")
    @GetMapping("/flight-monitor/alerts")
    public Result<FlightAlertVO> flightAlerts() {
        return Result.ok(adminService.getFlightAlerts());
    }

    @Operation(summary = "航班时间轴（按 0-23 小时聚合出发/到达/活跃数）")
    @GetMapping("/flight-monitor/timeline")
    public Result<FlightTimelineVO> flightTimeline() {
        return Result.ok(adminService.getFlightTimeline());
    }

    // ========================================================================
    // Route Occupancy Dashboard (航线客座率看板)
    // ========================================================================

    @Operation(summary = "航线客座率看板（近 N 天已起飞航班售卖实绩）")
    @GetMapping("/route-occupancy")
    public Result<RouteOccupancyDashboardVO> routeOccupancyDashboard(
            @RequestParam(defaultValue = "7") int days) {
        return Result.ok(routeOccupancyService.getDashboard(days));
    }

    @Operation(summary = "航线班次调整建议（实时计算，不持久化）")
    @GetMapping("/route-occupancy/suggestions")
    public Result<List<RouteOccupancySuggestionVO>> routeOccupancySuggestions(
            @RequestParam(defaultValue = "7") int days) {
        return Result.ok(routeOccupancyService.getSuggestions(days));
    }

    @Operation(summary = "应用客座率调整建议（写 routes 表，决策留人）")
    @PostMapping("/route-occupancy/apply")
    public Result<Route> applyRouteOccupancySuggestion(
            @Valid @RequestBody RouteOccupancyApplyRequest req) {
        Route route = routeOccupancyService.applySuggestion(req);
        adminService.logAudit("APPLY_OCCUPANCY_SUGGESTION", "ROUTE", route.getId(),
                "应用客座率建议: "
                        + ("DISABLE".equals(req.action()) ? "停用航线 " : "每日最少航班→" + req.value())
                        + route.getFromCode() + "-" + route.getToCode(),
                null, null, "SUCCESS");
        return Result.ok(route);
    }
}