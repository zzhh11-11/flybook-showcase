package com.flight.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flight.config.RiskControlService;
import com.flight.dto.request.ChangeRequest;
import com.flight.dto.request.CreateOrderRequest;
import com.flight.dto.request.RefundRequest;
import com.flight.dto.response.ChangePreviewVO;
import com.flight.dto.response.OrderStatsVO;
import com.flight.dto.response.OrderVO;
import com.flight.dto.response.Result;
import com.flight.service.OrderService;
import com.flight.service.OrderStatsService;
import com.flight.service.PaymentService;
import com.flight.util.PageParamValidator;
import io.micrometer.core.instrument.Counter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static com.flight.util.SecurityUtil.getCurrentUserId;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "订单", description = "订单创建、支付、退款、改签")
public class OrderController {

    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final int HTTP_FORBIDDEN = 403;
    private static final int DEFAULT_PAGE_NUMBER = 1;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final OrderService orderService;
    private final OrderStatsService orderStatsService;
    private final PaymentService paymentService;
    private final RiskControlService riskControlService;
    private final Counter orderCreatedCounter;
    private final Counter orderPaidCounter;
    private final Counter orderPaymentFailedCounter;
    private final Counter orderRefundCounter;
    private final Counter orderChangeCounter;

    @Operation(
            summary = "创建订单",
            description = "创建新的航班订单。包含风控检查，同一用户每分钟最多下单5次。"
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "订单创建成功",
                    content = @Content(schema = @Schema(implementation = OrderVO.class))),
            @ApiResponse(responseCode = "400", description = "请求参数错误"),
            @ApiResponse(responseCode = "429", description = "下单过于频繁，请稍后再试")
    })
    @PostMapping
    public Result<OrderVO> create(@Valid @RequestBody CreateOrderRequest request) {
        Long userId = getCurrentUserId();
        // 风控：检查下单频率
        if (!riskControlService.checkOrderFrequency(userId)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "下单过于频繁，请稍后再试");
        }
        OrderVO order = orderService.createOrder(request, userId);
        orderCreatedCounter.increment();
        return Result.ok(order);
    }

    @Operation(
            summary = "批量创建订单",
            description = "批量创建多个订单，用于团购或多人出行场景。"
    )
    @PostMapping("/batch")
    public Result<List<OrderVO>> createBatch(@Valid @RequestBody CreateOrderRequest request) {
        Long userId = getCurrentUserId();
        if (!riskControlService.checkOrderFrequency(userId)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "下单过于频繁，请稍后再试");
        }
        List<OrderVO> orders = orderService.createOrders(request, userId);
        return Result.ok(orders);
    }

    // SECURITY: PUT /api/orders/{id}/pay was removed here. It called
    // OrderService.payOrder(), which validates ownership and that the order is
    // PENDING -- but never verifies that any money was actually paid. Any logged-in
    // user could therefore mark their own order PAID and receive a ticket for free.
    // Payment must go through POST /api/pay/{orderId}, which hands off to a payment
    // gateway and only marks the order paid from a verified callback
    // (PaymentService -> OrderService.payOrder).

    @Operation(
            summary = "获取我的订单列表",
            description = "获取当前用户的订单（分页），按创建时间倒序。"
    )
    @GetMapping
    public Result<Page<OrderVO>> myOrders(
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_NUMBER) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        PageParamValidator.validate(page, size);
        Long userId = getCurrentUserId();
        Page<OrderVO> orders = orderService.getMyOrders(userId, page, size);
        return Result.ok(orders);
    }

    @Operation(
            summary = "获取当前用户的全部订单列表",
            description = "返回当前用户的所有订单（不分页），按创建时间倒序。"
    )
    @GetMapping("/all")
    public Result<List<OrderVO>> myOrdersAll() {
        Long userId = getCurrentUserId();
        List<OrderVO> orders = orderService.getMyOrders(userId);
        return Result.ok(orders);
    }

    @Operation(summary = "根据ID获取订单详情")
    @GetMapping("/{id}")
    public Result<OrderVO> getById(@PathVariable Long id) {
        Long userId = getCurrentUserId();
        OrderVO order = orderService.getOrderById(id, userId);
        return Result.ok(order);
    }

    @Operation(summary = "取消订单")
    @PostMapping("/{id}/cancel")
    public Result<OrderVO> cancel(@PathVariable Long id) {
        Long userId = getCurrentUserId();
        OrderVO order = orderService.cancelOrder(id, userId);
        return Result.ok(order);
    }

    @PostMapping("/{id}/refund")
    public Result<OrderVO> refund(@PathVariable Long id,
                                  @Valid @RequestBody(required = false) RefundRequest request) {
        Long userId = getCurrentUserId();
        String reason = request != null ? request.getReason() : null;
        // User refund now enters REFUND_PENDING — admin audit required.
        // Payment gateway refund, seat release, and mile deduction happen during admin audit.
        OrderVO order = orderService.refundOrder(id, userId, reason);
        orderRefundCounter.increment();
        return Result.ok(order);
    }

    @Operation(
            summary = "改签订单",
            description = "将已支付订单改签到新航班/座位。包含风控限流：同一用户每秒最多 10 次改签请求（10 QPS/user）。"
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "改签成功",
                    content = @Content(schema = @Schema(implementation = OrderVO.class))),
            @ApiResponse(responseCode = "400", description = "订单状态不允许改签或座位不可用"),
            @ApiResponse(responseCode = "404", description = "订单不存在"),
            @ApiResponse(responseCode = "429", description = "改签过于频繁，请稍后再试")
    })
    @PostMapping("/{id}/change")
    public Result<OrderVO> change(@PathVariable Long id,
                                  @Valid @RequestBody ChangeRequest request,
                                  HttpServletResponse response) {
        Long userId = getCurrentUserId();
        // Task 6.2: 改签限流 10 QPS/user（Redis key risk:exchange:user:{uid}），与 Task 2 一致返回 429 + Retry-After
        if (!riskControlService.checkExchangeFrequency(userId)) {
            response.setHeader("Retry-After", "1");
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "改签请求过于频繁，请稍后再试");
        }
        OrderVO order = orderService.changeOrder(id, userId, request.getNewFlightId(), request.getNewSeatId(), request.getReason());
        orderChangeCounter.increment();
        return Result.ok(order);
    }

    @Operation(summary = "改签费用预计算")
    @GetMapping("/{id}/change/preview")
    public Result<ChangePreviewVO> previewChange(
            @PathVariable Long id,
            @RequestParam Long newFlightId,
            @RequestParam Long newSeatId) {
        Long userId = getCurrentUserId();
        return Result.ok(orderService.previewChange(id, newFlightId, newSeatId, userId));
    }

    @GetMapping("/by-group/{groupOrderNo}")
    @io.github.resilience4j.ratelimiter.annotation.RateLimiter(name = "group-order-lookup")
    public Result<List<OrderVO>> getByGroup(@PathVariable String groupOrderNo) {
        Long userId = getCurrentUserId();
        List<OrderVO> orders = orderService.getOrdersByGroupNo(groupOrderNo);
        // Ownership verification: ensure the current user owns at least one order
        // in the group (prevents IDOR where users could enumerate group order numbers)
        boolean ownsAny = orders.stream().anyMatch(o -> o.getUserId().equals(userId));
        if (!ownsAny) {
            return Result.fail(HTTP_FORBIDDEN, "无权访问该团购订单");
        }
        return Result.ok(orders);
    }

    @GetMapping("/stats")
    public Result<OrderStatsVO> stats() {
        Long userId = getCurrentUserId();
        OrderStatsVO stats = orderStatsService.getStats(userId);
        return Result.ok(stats);
    }
}