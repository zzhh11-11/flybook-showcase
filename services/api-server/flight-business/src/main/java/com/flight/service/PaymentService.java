package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flight.dto.response.OrderVO;
import com.flight.dto.response.PaymentStatusVO;
import com.flight.dto.response.PaymentVO;
import com.flight.entity.ChangeRefund;
import com.flight.entity.Order;
import com.flight.entity.PaymentDeadLetter;
import com.flight.entity.PaymentRecord;
import com.flight.event.InventorySyncEvent;
import com.flight.exception.BadRequestException;
import com.flight.exception.ForbiddenException;
import com.flight.mapper.ChangeRefundMapper;
import com.flight.mapper.OrderMapper;
import com.flight.mapper.PaymentDeadLetterMapper;
import com.flight.mapper.PaymentRecordMapper;
import com.flight.service.payment.PaymentGateway;
import com.flight.service.payment.PaymentRouter;
import com.flight.service.payment.PaymentStatus;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.ratelimiter.annotation.RateLimiter;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final OrderMapper orderMapper;
    private final OrderService orderService;
    private final PaymentRouter paymentRouter;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentDeadLetterMapper paymentDeadLetterMapper;
    private final ChangeRefundMapper changeRefundMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final RedissonClient redissonClient;
    private final PaymentCompletionService paymentCompletionService;

    /** Jackson ObjectMapper for serializing raw callback params to JSON. */
    /** 订单号前缀 "ORD" 的长度。 */
    private static final int ORDER_NO_PREFIX_LENGTH = 3;
    /**
     * 死信表 NOT NULL 列（out_trade_no / channel）在原始信息缺失时的占位值。
     * 用固定字符串而非 null，否则 V46 定义的 NOT NULL 列会让整条死信插入失败。
     */
    private static final String UNKNOWN_OUT_TRADE_NO = "UNKNOWN";
    /** 支付对账分布式锁等待秒数。 */
    private static final long LOCK_WAIT_SECONDS = 5L;
    /** 支付对账分布式锁持有秒数。 */
    private static final long LOCK_LEASE_SECONDS = 30L;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** Maximum retry attempts for payment record lookup. */
    private static final int PAYMENT_LOOKUP_RETRIES = 3;
    /** Delay between payment record lookup retries in milliseconds. */
    private static final long PAYMENT_LOOKUP_RETRY_DELAY_MS = 500;
    /** Order timeout threshold in minutes. */
    private static final int ORDER_TIMEOUT_MINUTES = 30;
    /** 改签链回溯的最大层数，防止脏数据成环导致死循环。 */
    private static final int MAX_CHANGE_CHAIN_DEPTH = 5;

    @Value("${payment.reconcile.interval-ms:600000}")
    private long reconcileIntervalMs;

    @Value("${payment.reconcile.threshold-minutes:5}")
    private int reconcileThresholdMinutes;

    @Value("${payment.reconcile.max-retry:3}")
    private int reconcileMaxRetry;

    @Value("${payment.cancel.expired-minutes:30}")
    private int cancelExpiredMinutes;

    // ------------------------------------------------------------------
    // Payment initiation (protected by Retry + CircuitBreaker)
    // ------------------------------------------------------------------

    /**
     * Initiate a payment for an order.
     * <p>
     * Resilience4j protection:
     * <ul>
     *   <li>{@code @CircuitBreaker(name = "payment-gateway")} — opens after 50%
     *       failure rate, fails fast for 20s.</li>
     *   <li>{@code @Retry(name = "payment-retry")} — up to 3 attempts with
     *       exponential backoff (1s, 2s, 4s).</li>
     * </ul>
     * <p>
     * Creates a PaymentRecord with status=PROCESSING, calls the gateway,
     * and returns the payForm/redirectUrl for the frontend to render.
     * CRITICAL: The order is NOT marked as paid here -- that happens on callback.
     */
    @CircuitBreaker(name = "payment-gateway", fallbackMethod = "processPaymentFallback")
    @Retry(name = "payment-retry")
    @Transactional
    public PaymentVO processPayment(Long orderId, Long userId, String channel) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BadRequestException("订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }
        if (!"PENDING".equals(order.getStatus())) {
            throw new BadRequestException("订单状态不允许支付");
        }

        String outTradeNo = "ORD" + order.getOrderNo();

        // ---- Idempotency check (幂等校验) ----
        PaymentRecord existing = paymentRecordMapper.getByTradeNo(outTradeNo);
        if (existing != null) {
            switch (existing.getStatus()) {
                case "SUCCESS":
                    throw new BadRequestException("该订单已支付，无需重复支付");
                case "PROCESSING":
                    log.warn("Duplicate payment attempt on processing order: outTradeNo={}", outTradeNo);
                    throw new BadRequestException("该订单正在支付处理中，请稍后查询支付状态");
                case "FAILED":
                    log.info("Retrying previously failed payment: outTradeNo={}", outTradeNo);
                    // Allow retry for failed payments — fall through
                    break;
                default:
                    log.warn("Duplicate payment attempt with status={}: outTradeNo={}",
                            existing.getStatus(), outTradeNo);
                    throw new BadRequestException("该订单已有支付记录，状态: " + existing.getStatus());
            }
        }

        // Route to gateway and initiate payment
        PaymentGateway gateway = paymentRouter.route(channel);
        PaymentGateway.PayRequest payReq = new PaymentGateway.PayRequest(
                orderId, userId, order.resolvePaidAmount(), outTradeNo);  // pass prefixed outTradeNo to gateway
        PaymentGateway.PayResult result = gateway.pay(payReq);

        // Save or update payment record
        PaymentRecord record = existing != null ? existing : new PaymentRecord();
        record.setOrderId(orderId);
        record.setUserId(userId);
        record.setAmount(order.resolvePaidAmount());
        record.setChannel(channel);
        record.setOutTradeNo(outTradeNo);
        record.setStatus(result.status().name());
        record.setTransactionNo(result.transactionNo());
        record.setCreatedAt(existing != null ? existing.getCreatedAt() : LocalDateTime.now());

        if (existing != null) {
            paymentRecordMapper.updateById(record);
        } else {
            paymentRecordMapper.insert(record);
        }

        // Build response -- include payForm or redirectUrl for the frontend
        PaymentVO vo = new PaymentVO();
        vo.setTransactionNo(result.transactionNo());
        vo.setAmount(order.resolvePaidAmount());
        vo.setChannel(channel);
        vo.setSuccess(result.success());
        vo.setPayForm(result.payForm());
        vo.setRedirectUrl(result.redirectUrl());
        vo.setStatus(result.status().name());
        vo.setMessage(result.message());
        if (result.success()) {
            vo.setPaidAt(LocalDateTime.now());
        }
        return vo;
    }

    /**
     * Fallback for {@link #processPayment(Long, Long, String)}.
     * <p>
     * Triggered when the circuit breaker is OPEN or all retry attempts
     * are exhausted.  Returns a degraded PaymentVO with a clear error
     * message so the frontend can display a user-friendly notice.
     * <p>
     * Does NOT throw — graceful degradation for payment initiation.
     *
     * @param orderId order ID
     * @param userId  user ID
     * @param channel payment channel
     * @param t       the exception that triggered the fallback
     * @return fallback PaymentVO with error information
     */
    public PaymentVO processPaymentFallback(Long orderId, Long userId, String channel, Throwable t) {
        // DEFECT D-02: 业务校验异常（订单不存在 / 无权操作 / 状态不允许 / 重复支付）
        // 不是"网关不可用"，必须原样抛回，让 GlobalExceptionHandler 返回 4xx 语义。
        // 否则用户会看到"支付网关暂时不可用"并陷入无休止的轮询等待。
        // 依赖 yml 的 ignore-exceptions 不够可靠（base-config 继承 + Retry/CB 异常包装
        // 都会让异常以不同形态到达这里），故在代码层再兜一道。
        // Resilience4j may wrap the original exception (e.g. when @Retry exhausts
        // its attempts), so unwrap the cause chain before deciding.
        Throwable root = t;
        while (root != null && !(root instanceof BadRequestException) && !(root instanceof ForbiddenException)
                && root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        if (root instanceof BadRequestException) {
            log.warn("Payment rejected by business rule (not a gateway failure): orderId={}, channel={}, reason={}",
                    orderId, channel, root.getMessage());
            throw (BadRequestException) root;
        }
        if (root instanceof ForbiddenException) {
            log.warn("Payment denied by ownership check: orderId={}, userId={}", orderId, userId);
            throw (ForbiddenException) root;
        }

        log.error("Payment gateway fallback triggered: orderId={}, channel={}, error={}",
                orderId, channel, t.getMessage());

        PaymentVO vo = new PaymentVO();
        vo.setTransactionNo(null);
        vo.setAmount(null);
        vo.setChannel(channel);
        vo.setSuccess(false);
        vo.setStatus("FALLBACK");
        vo.setMessage("支付网关暂时不可用，请稍后重试或选择其他支付方式");
        return vo;
    }

    // ------------------------------------------------------------------
    // Payment callback (protected by RateLimiter)
    // ------------------------------------------------------------------

    /**
     * Handle a real gateway callback (Alipay/Wechat).
     * <p>
     * Protected by {@code @RateLimiter(name = "payment-callback")} to
     * prevent callback flooding (DoS protection) — limits to 100 calls/second.
     * <p>
     * Verifies signature, extracts fields, and delegates to
     * {@link #handlePaymentCallback(String, String, String, String)}.
     */
    @RateLimiter(name = "payment-callback")
    public String handlePaymentNotify(String channel, Map<String, String> params) {
        PaymentGateway gateway = paymentRouter.route(channel);

        // Verify callback authenticity
        if (!gateway.verifyCallback(params)) {
            log.error("Invalid callback signature for channel: {}", channel);
            String outTradeNo = params.get("out_trade_no");
            writeDeadLetter(outTradeNo, channel, params, PaymentDeadLetter.REASON_SIGN_VERIFY_FAILED, null, null);
            return "fail";
        }

        String outTradeNo = params.get("out_trade_no");
        String tradeStatus = params.get("trade_status");
        String gatewayTxnId = params.get("trade_no");
        String buyerId = params.get("buyer_id");
        String amountStr = params.get("total_amount");

        // Map gateway-specific trade status to our internal status
        String mappedStatus = mapTradeStatus(tradeStatus);

        // Parse callback amount for validation
        BigDecimal callbackAmount = null;
        if (amountStr != null && !amountStr.isBlank()) {
            try {
                callbackAmount = new BigDecimal(amountStr);
            } catch (NumberFormatException e) {
                log.warn("Invalid total_amount in callback: {}", amountStr);
            }
        }

        handlePaymentCallback(outTradeNo, mappedStatus, gatewayTxnId, buyerId, callbackAmount);
        return "success";
    }

    // ------------------------------------------------------------------
    // Payment callback processing
    // ------------------------------------------------------------------

    /**
     * Process a payment callback from any source (simulated, real gateway).
     * <p>
     * Implements idempotency via atomic status transition: uses a conditional
     * UPDATE with the old status in the WHERE clause so that only the first
     * callback to arrive wins. Subsequent callbacks see affected rows == 0
     * and return immediately.
     * <p>
     * On successful payment, updates the order via {@code orderService.payOrder()}.
     *
     * <p><strong>Deliberately NOT {@code @Transactional}.</strong> This method is the
     * orchestrator: it validates, writes dead letters, and then delegates the
     * record-update-plus-order-update pair to
     * {@link PaymentCompletionService#applyTransition}, which is a separate bean and is
     * therefore actually proxied. Keeping the transaction there means every channel takes
     * the same path, and it keeps the dead-letter writes outside the transaction so they
     * still survive the rollback that follows a rejected callback.</p>
     *
     * @param callbackAmount the amount from the gateway callback, validated against the payment record
     */
    public void handlePaymentCallback(String outTradeNo, String status, String gatewayTxnId,
                                       String buyerId, BigDecimal callbackAmount) {
        // Parameter validation: reject callbacks missing required fields
        if (outTradeNo == null || outTradeNo.isBlank()) {
            throw new BadRequestException("回调缺少 out_trade_no");
        }
        if (status == null || status.isBlank()) {
            throw new BadRequestException("回调缺少 status");
        }

        // Retry up to 3 times with 500ms delay to handle transaction commit timing
        PaymentRecord record = null;
        for (int i = 0; i < PAYMENT_LOOKUP_RETRIES; i++) {
            record = paymentRecordMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<PaymentRecord>()
                            .eq("out_trade_no", outTradeNo));
            if (record != null) {
                break;
            }
            try {
                Thread.sleep(PAYMENT_LOOKUP_RETRY_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (record == null) {
            log.error("Payment record not found for outTradeNo: {}", outTradeNo);
            writeDeadLetter(outTradeNo, "UNKNOWN", null, PaymentDeadLetter.REASON_RECORD_NOT_FOUND, callbackAmount, null);
            throw new BadRequestException("支付记录不存在: " + outTradeNo);
        }

        // Validate callback amount is present and matches the payment record amount
        if (callbackAmount == null) {
            log.warn("Payment callback missing total_amount: outTradeNo={}", outTradeNo);
            throw new BadRequestException("回调缺少 total_amount,拒绝回调");
        }
        if (record.getAmount() != null && callbackAmount.compareTo(record.getAmount()) != 0) {
            log.warn("Payment amount mismatch: outTradeNo={}, callbackAmount={}, recordAmount={}",
                    outTradeNo, callbackAmount, record.getAmount());
            writeDeadLetter(outTradeNo, record.getChannel(), null, PaymentDeadLetter.REASON_AMOUNT_MISMATCH, callbackAmount, record.getAmount());
            throw new BadRequestException("支付金额不匹配，拒绝回调");
        }

        // Idempotency: atomically transition from old status to new status.
        // Only the first callback wins; concurrent callbacks see affected rows == 0.
        String oldStatus = record.getStatus();

        // Fast path: if the record is already in the target status, this is a
        // duplicate callback (e.g. Alipay retry). Return silently so the caller
        // can reply "success" to the gateway instead of "fail". Without this,
        // the atomic UPDATE below would still match (status = oldStatus = newStatus)
        // and re-invoke orderService.payOrder(), which throws on the already-PAID
        // order and causes the gateway to see "fail" and keep retrying (DEFECT-007).
        if (oldStatus.equals(status)) {
            log.info("Payment callback already processed (idempotent, same status), outTradeNo={}, status={}",
                    outTradeNo, status);
            return;
        }

        // The record update and the order update must commit together, so the pair lives
        // in PaymentCompletionService: that call crosses a bean boundary, which is what
        // makes @Transactional take effect. See that class for the failure mode this fixes.
        PaymentCompletionService.TransitionOutcome outcome =
                paymentCompletionService.applyTransition(record, status, gatewayTxnId, buyerId);

        if (outcome.outcome() == PaymentCompletionService.Outcome.ALREADY_APPLIED) {
            log.info("Payment callback already processed (idempotent via atomic update), outTradeNo={}, oldStatus={}",
                    outTradeNo, oldStatus);
            return;
        }

        if (outcome.outcome() == PaymentCompletionService.Outcome.APPLIED_AND_PAID) {
            // 触发库存同步事件（异步消费，失败不阻塞支付成功响应）
            publishInventorySyncEvent(record, outcome.paidOrder());
        }
    }

    /**
     * 发布库存同步事件。同步失败不阻塞支付成功响应。
     *
     * <p>事件由 {@code InventorySyncListener} 异步消费，确保 Redis 库存与 DB 已售座位数一致。
     * 若监听器处理失败，会写入补偿表由定时任务重试。</p>
     */
    private void publishInventorySyncEvent(PaymentRecord record, OrderVO paidOrder) {
        try {
            Long flightId = paidOrder != null ? paidOrder.getFlightId() : null;
            Long seatId = paidOrder != null ? paidOrder.getSeatId() : null;
            if (flightId == null) {
                log.warn("Skip inventory sync event: flightId is null, orderId={}", record.getOrderId());
                return;
            }
            eventPublisher.publishEvent(new InventorySyncEvent(
                    record.getUserId(), record.getOrderId(), flightId, seatId));
            log.info("InventorySyncEvent published: orderId={}, flightId={}, seatId={}",
                    record.getOrderId(), flightId, seatId);
        } catch (Exception e) {
            log.error("Failed to publish InventorySyncEvent (does not block payment): orderId={}",
                    record.getOrderId(), e);
        }
    }

    /**
     * Query the current payment status for an order (for frontend polling).
     * Returns a typed {@link PaymentStatusVO} instead of an untyped Map.
     *
     * @param orderId the order ID to query
     * @param userId  the current authenticated user ID, used for ownership
     *                verification to prevent IDOR (insecure direct object reference)
     */
    public PaymentStatusVO queryPaymentStatus(Long orderId, Long userId) {
        // Ownership check: verify the order belongs to the requesting user
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return PaymentStatusVO.builder()
                    .status("NOT_FOUND")
                    .build();
        }
        if (userId != null && !order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权查询此订单的支付状态");
        }

        List<PaymentRecord> records = paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderId, orderId)
                        .orderByDesc(PaymentRecord::getCreatedAt)
                        .last("LIMIT 1"));

        if (records.isEmpty()) {
            return PaymentStatusVO.builder()
                    .status("NOT_FOUND")
                    .build();
        }

        PaymentRecord record = records.get(0);

        // Fetch the order number for frontend display
        String orderNo = order.getOrderNo();

        return PaymentStatusVO.builder()
                .status(record.getStatus())
                .orderNo(orderNo)
                .paidAt(record.getPaidAt() != null ? record.getPaidAt().toString() : null)
                .gatewayTxnId(record.getGatewayTxnId())
                .amount(record.getAmount())
                .channel(record.getChannel())
                .transactionNo(record.getTransactionNo())
                .build();
    }

    /**
     * Query payment status by out_trade_no (for frontend polling when orderId is unavailable).
     * Used by PaymentResultPage when Alipay return_url redirects directly to frontend
     * with out_trade_no parameter (not orderId).
     *
     * <p>No userId verification is performed — this endpoint is intended for the
     * post-Alipay-redirect scenario where the browser may not have a valid session
     * cookie. The out_trade_no itself acts as an opaque handle (it is the "ORD" + orderNo
     * value generated server-side and passed to the gateway).</p>
     *
     * @param outTradeNo the out_trade_no (ORD + orderNo)
     * @return PaymentStatusVO with status and paidAt, or {@code null} if no payment
     *         record exists for the given out_trade_no (controller returns 404)
     */
    public PaymentStatusVO queryPaymentStatusByOutTradeNo(String outTradeNo) {
        PaymentRecord record = paymentRecordMapper.getByTradeNo(outTradeNo);
        if (record == null) {
            return null;
        }

        // Fetch the order number for frontend display (consistent with queryPaymentStatus)
        String orderNo = null;
        if (record.getOrderId() != null) {
            Order order = orderMapper.selectById(record.getOrderId());
            if (order != null) {
                orderNo = order.getOrderNo();
            }
        }
        // Fallback: derive orderNo from outTradeNo by stripping the "ORD" prefix
        if (orderNo == null && outTradeNo != null && outTradeNo.startsWith("ORD")) {
            orderNo = outTradeNo.substring(ORDER_NO_PREFIX_LENGTH);
        }

        return PaymentStatusVO.builder()
                .status(record.getStatus())
                .orderNo(orderNo)
                .paidAt(record.getPaidAt() != null ? record.getPaidAt().toString() : null)
                .gatewayTxnId(record.getGatewayTxnId())
                .amount(record.getAmount())
                .channel(record.getChannel())
                .transactionNo(record.getTransactionNo())
                .build();
    }

    /**
     * On-demand refresh of an order's payment status.
     * <p>
     * Allows a user to actively trigger a query against the payment gateway
     * to fetch the true payment status, instead of waiting for the scheduled
     * {@link #reconcileProcessingOrders()} task (which runs every 10 minutes).
     * <p>
     * Logic:
     * <ol>
     *   <li>Verify order ownership (throws BadRequestException / ForbiddenException).</li>
     *   <li>If the order is no longer PENDING, return the current status
     *       without querying the gateway.</li>
     *   <li>Locate the latest payment record (by created_at desc). If none,
     *       return PENDING.</li>
     *   <li>If the record is already SUCCESS but the order is still PENDING
     *       (callback updated the record but failed to sync the order),
     *       call {@code orderService.payOrder()} under the reconcile lock.</li>
     *   <li>If the record is PROCESSING, query the gateway for the true
     *       status. On SUCCESS, atomically update the record and call
     *       {@code orderService.payOrder()}. On any other status
     *       (WAIT_BUYER_PAY / TRADE_CLOSED / not found), do not modify
     *       anything and return PENDING.</li>
     * </ol>
     * <p>
     * Uses the same Redisson distributed lock as
     * {@link #reconcileProcessingOrders()} ("lock:payment:reconcile") to
     * avoid concurrent conflicts with the reconciliation task on the same
     * order. A short wait (5s) is used so a user request can ride out a
     * running reconciliation batch.
     *
     * @param orderId the order ID to refresh
     * @param userId  the current authenticated user ID, used for ownership
     *                verification to prevent IDOR
     * @return PaymentStatusVO with the refreshed status
     */
    public PaymentStatusVO refreshOrderPaymentStatus(Long orderId, Long userId) {
        // 1. Ownership check
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BadRequestException("订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            throw new ForbiddenException("无权操作此订单");
        }

        // 2. If the order is no longer PENDING, no need to query the gateway
        if (!"PENDING".equals(order.getStatus())) {
            return queryPaymentStatus(orderId, userId);
        }

        // 3. Query the latest payment record (by created_at desc)
        List<PaymentRecord> records = paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderId, orderId)
                        .orderByDesc(PaymentRecord::getCreatedAt)
                        .last("LIMIT 1"));
        if (records.isEmpty()) {
            // No payment record — order has not initiated payment
            return PaymentStatusVO.builder()
                    .status("PENDING")
                    .orderNo(order.getOrderNo())
                    .build();
        }

        PaymentRecord record = records.get(0);

        // 4. Record already SUCCESS but order still PENDING — sync order status.
        //    The callback may have updated the record but failed to update the order.
        if ("SUCCESS".equals(record.getStatus())) {
            RLock lock = redissonClient.getLock("lock:payment:reconcile");
            boolean locked = false;
            try {
                locked = lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
                if (!locked) {
                    log.warn("On-demand refresh skipped: could not acquire reconcile lock, orderId={}", orderId);
                    return queryPaymentStatus(orderId, userId);
                }
                // Re-read inside the lock to avoid races with reconcile/callback
                Order freshOrder = orderMapper.selectById(orderId);
                PaymentRecord freshRecord = paymentRecordMapper.selectById(record.getId());
                if (freshRecord != null && "SUCCESS".equals(freshRecord.getStatus())
                        && freshOrder != null && "PENDING".equals(freshOrder.getStatus())) {
                    OrderVO paidOrder = orderService.payOrder(orderId, userId);
                    log.info("Order marked as PAID via on-demand refresh (record already SUCCESS): orderId={}, outTradeNo={}",
                            orderId, freshRecord.getOutTradeNo());
                    publishInventorySyncEvent(freshRecord, paidOrder);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("On-demand refresh interrupted while acquiring reconcile lock: orderId={}", orderId);
            } finally {
                if (locked && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
            return queryPaymentStatus(orderId, userId);
        }

        // 5. Record PROCESSING — query the gateway for the true status
        if ("PROCESSING".equals(record.getStatus())) {
            RLock lock = redissonClient.getLock("lock:payment:reconcile");
            boolean locked = false;
            try {
                locked = lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
                if (!locked) {
                    log.warn("On-demand refresh skipped: could not acquire reconcile lock, orderId={}", orderId);
                    return buildPaymentStatusVO(record, order);
                }
                // Re-read the record inside the lock
                PaymentRecord fresh = paymentRecordMapper.selectById(record.getId());
                if (fresh == null) {
                    return buildPaymentStatusVO(record, order);
                }
                // If another thread already finalized the record, return its status
                if (!"PROCESSING".equals(fresh.getStatus())) {
                    return buildPaymentStatusVO(fresh, order);
                }

                // Query the gateway for the true status (same as reconcileProcessingOrders)
                PaymentGateway.PayResult result = paymentRouter.route(fresh.getChannel())
                        .queryPayment(fresh.getOutTradeNo());
                String status = result.status().name();

                if ("SUCCESS".equals(status)) {
                    // Atomic status transition (only first writer wins)
                    int updated = paymentRecordMapper.update(null,
                            new LambdaUpdateWrapper<PaymentRecord>()
                                    .eq(PaymentRecord::getId, fresh.getId())
                                    .eq(PaymentRecord::getStatus, "PROCESSING")
                                    .set(PaymentRecord::getStatus, "SUCCESS")
                                    .set(PaymentRecord::getNotifyStatus, "SUCCESS")
                                    .set(result.transactionNo() != null,
                                            PaymentRecord::getGatewayTxnId, result.transactionNo())
                                    .set(PaymentRecord::getPaidAt, LocalDateTime.now()));
                    if (updated > 0) {
                        log.info("On-demand refresh updated payment record: outTradeNo={}, status=SUCCESS, gatewayTxnId={}",
                                fresh.getOutTradeNo(), result.transactionNo());
                        OrderVO paidOrder = orderService.payOrder(orderId, userId);
                        log.info("Order marked as PAID via on-demand refresh: orderId={}, outTradeNo={}",
                                orderId, fresh.getOutTradeNo());
                        publishInventorySyncEvent(fresh, paidOrder);
                    } else {
                        log.info("On-demand refresh skip: record already updated by concurrent writer, outTradeNo={}",
                                fresh.getOutTradeNo());
                    }
                    // Re-read to return the final status (from us or a concurrent writer)
                    PaymentRecord finalRecord = paymentRecordMapper.selectById(fresh.getId());
                    return buildPaymentStatusVO(finalRecord != null ? finalRecord : fresh, order);
                }

                // Other statuses (WAIT_BUYER_PAY / TRADE_CLOSED / not found):
                // do not modify, return PENDING
                log.info("On-demand refresh: gateway status not SUCCESS, outTradeNo={}, status={}",
                        fresh.getOutTradeNo(), status);
                return PaymentStatusVO.builder()
                        .status("PENDING")
                        .orderNo(order.getOrderNo())
                        .build();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("On-demand refresh interrupted while acquiring reconcile lock: orderId={}", orderId);
                return buildPaymentStatusVO(record, order);
            } finally {
                if (locked && lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        // 6. Other record statuses (FAILED etc.) — return current record status
        return buildPaymentStatusVO(record, order);
    }

    /**
     * Build a {@link PaymentStatusVO} from a payment record and order.
     * Shared helper used by {@link #refreshOrderPaymentStatus(Long, Long)}.
     */
    private PaymentStatusVO buildPaymentStatusVO(PaymentRecord record, Order order) {
        return PaymentStatusVO.builder()
                .status(record.getStatus())
                .orderNo(order != null ? order.getOrderNo() : null)
                .paidAt(record.getPaidAt() != null ? record.getPaidAt().toString() : null)
                .gatewayTxnId(record.getGatewayTxnId())
                .amount(record.getAmount())
                .channel(record.getChannel())
                .transactionNo(record.getTransactionNo())
                .build();
    }

    /**
     * Process a refund through the original payment gateway.
     * <p>
     * Finds the original successful payment record and the corresponding
     * ChangeRefund record (created by OrderService.refundOrder) to obtain
     * the fee-deducted refund amount.  Sends THAT amount to the gateway,
     * NOT the full original payment amount, ensuring the gateway refund
     * and the application's payment_records stay in sync.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentVO processRefund(Long orderId, Long userId) {
        return processRefund(orderId, userId, null);
    }

    /**
     * Refund variant that takes the approved amount from the caller.
     *
     * <p><strong>Why the amount is passed in rather than read back.</strong> This method
     * runs with {@code REQUIRES_NEW}, so it cannot see rows written by the caller's
     * still-open transaction. {@code OrderService.auditRefund} updates
     * {@code change_refunds.refund_amount} with the figure the administrator actually
     * approved and then calls this method -- which, reading the table for itself, would
     * only ever find the <em>request-time</em> estimate written earlier by
     * {@code refundOrder}. Because the fee depends on how close departure is, the two
     * differ, and the gateway was refunding the stale figure while
     * {@code change_refunds} recorded the approved one. Alipay's refund idempotency key
     * is stable per order ({@code "RF" + orderId}), so a wrong amount could never be
     * corrected afterwards.</p>
     *
     * @param approvedRefundAmount authoritative amount decided by the caller, or
     *                             {@code null} to fall back to the ChangeRefund row /
     *                             the full original payment
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentVO processRefund(Long orderId, Long userId, BigDecimal approvedRefundAmount) {
        // Idempotency: a refund that already succeeded (or is still in flight) wins.
        // A FAILED record must NOT short-circuit -- the previous attempt never moved money
        // through the channel, and returning it here is what made failed refunds
        // permanently un-retryable.
        PaymentRecord existingRefund = paymentRecordMapper.selectOne(
                new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderId, orderId)
                        .likeRight(PaymentRecord::getOutTradeNo, "REFUND_")
                        .orderByDesc(PaymentRecord::getCreatedAt)
                        .last("LIMIT 1"));
        // D-16: 拆分退款会让一笔业务退款产生多条 REFUND_ 记录，因此「已有退款记录」本身
        // 不再是「已退完」的充分条件 —— 只有这条记录覆盖了本次业务金额时才算幂等命中。
        // 否则（例如第一笔成功、第二笔失败后重试）会误判为「退款已处理」，把没退的钱吞掉。
        boolean existingCoversRequest = approvedRefundAmount == null
                || (existingRefund != null && existingRefund.getAmount() != null
                        && existingRefund.getAmount().compareTo(approvedRefundAmount) >= 0);
        if (existingRefund != null && !"FAILED".equals(existingRefund.getStatus()) && existingCoversRequest) {
            PaymentVO vo = new PaymentVO();
            vo.setTransactionNo(existingRefund.getTransactionNo());
            vo.setAmount(existingRefund.getAmount());
            vo.setChannel(existingRefund.getChannel());
            vo.setSuccess("SUCCESS".equals(existingRefund.getStatus()));
            vo.setStatus(existingRefund.getStatus());
            vo.setMessage("退款已处理，请勿重复退款");
            return vo;
        }

        // Business amount to hand back. The caller's approved figure wins; otherwise fall
        // back to the ChangeRefund row written by refundOrder().
        BigDecimal refundAmount = approvedRefundAmount;
        if (refundAmount == null) {
            ChangeRefund changeRefund = changeRefundMapper.selectOne(
                    new LambdaQueryWrapper<ChangeRefund>()
                            .eq(ChangeRefund::getOrderId, orderId)
                            .in(ChangeRefund::getType, "REFUND", "CHANGE")
                            .orderByDesc(ChangeRefund::getCreatedAt)
                            .last("LIMIT 1"));
            refundAmount = changeRefund != null ? changeRefund.getRefundAmount() : null;
        }

        // D-16: 一笔退款可能横跨改签链上的多张订单，必须按「每笔实际收款」拆分。
        // 涨价改签时新订单的 price 只是差价（例：原订单收 800，新订单补 1480），
        // 而退票要按整张新票票价（2240）减手续费来退。若把 2016 一次性挂到新订单那笔
        // 1480 的支付上，就超出了该笔实收；支付宝明确拒绝 refund amount > 原支付金额，
        // 真实渠道会直接失败、订单永远卡在 REFUND_PENDING。所以这里沿改签链收集所有
        // 「钱进来的」支付记录，逐笔退、每笔不超过它自己的实收余额。
        List<PaymentRecord> chainPayments = collectRefundChainPayments(orderId);
        if (chainPayments.isEmpty()) {
            throw new BadRequestException("无已支付记录");
        }
        List<RefundLeg> legs = buildRefundLegs(orderId, chainPayments);

        BigDecimal totalAvailable = BigDecimal.ZERO;
        for (RefundLeg leg : legs) {
            totalAvailable = totalAvailable
                    .add(leg.capacity())
                    .add(leg.alreadyRefunded());
        }
        if (refundAmount == null || refundAmount.compareTo(BigDecimal.ZERO) <= 0) {
            // 没有业务金额时，把链上还能退的钱全部退掉
            refundAmount = totalAvailable;
        }
        if (refundAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("退款金额必须大于 0");
        }
        if (refundAmount.compareTo(totalAvailable) > 0) {
            // 宁可整笔拒绝并留给人工，也不要在渠道上退到一半才发现钱不够：
            // 钱一旦离开账户就再也无法「撤销」，只会在账上留下对不齐的记录。
            throw new BadRequestException("退款金额超过可退余额：应退 " + refundAmount.toPlainString()
                    + "，可退 " + totalAvailable.toPlainString());
        }

        BigDecimal remaining = refundAmount;
        BigDecimal totalRefunded = BigDecimal.ZERO;
        String lastTransactionNo = null;
        String lastChannel = null;
        String lastMessage = null;
        boolean allSucceeded = true;

        for (RefundLeg leg : legs) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            // 本机制此前已经退出去的部分要计入本次业务金额，否则重试会重复退款
            BigDecimal covered = leg.alreadyRefunded().min(remaining);
            remaining = remaining.subtract(covered);
            totalRefunded = totalRefunded.add(covered);
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            BigDecimal share = leg.capacity().min(remaining);
            if (share.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            PaymentRecord payment = leg.payment();
            PaymentGateway gateway = paymentRouter.route(payment.getChannel());
            // originalAmount 是该笔支付在渠道上的原订单金额（微信 v3 的 amount.total），
            // 不是本次这条腿的 share；退款单号用本条腿的流水号，重试时复用同一串，
            // 渠道才不会把一次超时重试当成第二笔新退款。
            BigDecimal originalAmount = payment.getAmount() == null
                    ? share
                    : payment.getAmount();
            PaymentGateway.PayRequest refundReq = new PaymentGateway.PayRequest(
                    orderId, userId, share, payment.getOutTradeNo(),
                    originalAmount, leg.refundOutTradeNo());
            PaymentGateway.PayResult result = gateway.refund(refundReq);
            lastTransactionNo = result.transactionNo();
            lastChannel = payment.getChannel();
            lastMessage = result.message();

            // 一笔退款对应一条 payment_records 记录，流水号按「被退的那笔支付」拼装：
            // out_trade_no 有唯一索引，且重试时必须能按同一个键找回上一条记录并 UPDATE，
            // 否则渠道已经退过钱、账上却查不到。
            PaymentRecord existingLegRow = paymentRecordMapper.selectOne(
                    new LambdaQueryWrapper<PaymentRecord>()
                            .eq(PaymentRecord::getOutTradeNo, leg.refundOutTradeNo())
                            .last("LIMIT 1"));
            PaymentRecord refundRecord = existingLegRow != null ? existingLegRow : new PaymentRecord();
            refundRecord.setOrderId(orderId);
            refundRecord.setUserId(userId);
            refundRecord.setAmount(share);
            refundRecord.setChannel(payment.getChannel());
            refundRecord.setOutTradeNo(leg.refundOutTradeNo());
            refundRecord.setStatus(result.status().name());
            refundRecord.setTransactionNo(result.transactionNo());
            refundRecord.setPaidAt(result.success() ? LocalDateTime.now() : null);
            if (existingLegRow != null) {
                paymentRecordMapper.updateById(refundRecord);
            } else {
                refundRecord.setCreatedAt(LocalDateTime.now());
                paymentRecordMapper.insert(refundRecord);
            }

            if (!result.success()) {
                // 失败即中止：后续各笔不再发起，最末一条记录必为失败状态，
                // 重试时上面按 out_trade_no 找回成功笔、跳过、只补失败笔。
                allSucceeded = false;
                break;
            }
            totalRefunded = totalRefunded.add(share);
            remaining = remaining.subtract(share);
        }

        boolean fullyRefunded = allSucceeded && remaining.compareTo(BigDecimal.ZERO) <= 0;
        PaymentVO vo = new PaymentVO();
        vo.setTransactionNo(lastTransactionNo);
        vo.setAmount(totalRefunded);
        vo.setChannel(lastChannel);
        vo.setSuccess(fullyRefunded);
        vo.setStatus(fullyRefunded ? PaymentStatus.SUCCESS.name() : PaymentStatus.FAILED.name());
        vo.setMessage(fullyRefunded
                ? (lastMessage != null ? lastMessage : "REFUND_SUCCESS")
                : (lastMessage != null ? lastMessage : "退款失败"));
        return vo;
    }

    /**
     * 收集改签链上所有「钱真的进来过」的支付记录，按从新到旧排列。
     *
     * <p>起点是当前订单自己：涨价改签产生的新订单收过差价，它有自己的支付记录；
     * 降价改签产生的新订单 amountDue=0、直接置 PAID，没有支付记录，钱是在链上一张
     * 订单收的。这里沿 {@code change_refunds.new_order_id}（改签时写入，指向新订单）
     * 逐级反向查找，直到链头。用已访问集合防脏数据成环，最多回溯
     * {@value #MAX_CHANGE_CHAIN_DEPTH} 层。</p>
     *
     * @param orderId 当前（可能是改签产生的）订单 ID
     * @return 链上所有成功入账的支付记录（已排除退款流水）；没有则返回空列表
     */
    private List<PaymentRecord> collectRefundChainPayments(Long orderId) {
        List<PaymentRecord> payments = new ArrayList<>();
        Long currentOrderId = orderId;
        Set<Long> visited = new HashSet<>();
        for (int depth = 0; depth < MAX_CHANGE_CHAIN_DEPTH; depth++) {
            if (!visited.add(currentOrderId)) {
                log.warn("改签链出现环：orderId={}, visited={}", orderId, visited);
                break;
            }
            payments.addAll(findMoneyInPayments(currentOrderId));
            ChangeRefund changeRecord = changeRefundMapper.selectOne(
                    new LambdaQueryWrapper<ChangeRefund>()
                            .eq(ChangeRefund::getNewOrderId, currentOrderId)
                            .eq(ChangeRefund::getType, "CHANGE")
                            .orderByDesc(ChangeRefund::getCreatedAt)
                            .last("LIMIT 1"));
            if (changeRecord == null) {
                // 链到头了
                break;
            }
            currentOrderId = changeRecord.getOrderId();
        }
        return payments;
    }

    /** 某张订单「钱进来」的支付记录（排除退款流水，退款单不是原始支付）。 */
    private List<PaymentRecord> findMoneyInPayments(Long orderId) {
        return paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getOrderId, orderId)
                        .eq(PaymentRecord::getStatus, "SUCCESS")
                        // 改签降价时原订单会留下一条 SUCCESS 的 REFUND_xxx 记录，若把它当
                        // 「原始支付」再去退款，渠道侧 out_trade_no 指向退款单，语义错位。
                        .notLikeRight(PaymentRecord::getOutTradeNo, "REFUND_")
                        .orderByDesc(PaymentRecord::getCreatedAt));
    }

    /**
     * 把每笔链上支付换算成「这次还能退多少」。
     *
     * <p>{@code alreadyRefunded} 是本机制（{@code REFUND_CHG_} 流水）已经退出去的钱，
     * 重试时要计入业务金额、不能再退一次；{@code capacity} 是这笔支付在渠道侧还剩的
     * 可退额度 = 实收 − 已退（含该订单自己普通退款退掉的差价），永远不会超过实收。</p>
     */
    private List<RefundLeg> buildRefundLegs(Long orderId, List<PaymentRecord> payments) {
        List<RefundLeg> legs = new ArrayList<>();
        for (PaymentRecord payment : payments) {
            String refundOutTradeNo = legRefundOutTradeNo(payment, orderId);
            BigDecimal usedTotal = BigDecimal.ZERO;
            BigDecimal alreadyRefunded = BigDecimal.ZERO;
            for (PaymentRecord row : refundRowsForLeg(payment, refundOutTradeNo)) {
                if (row.getAmount() == null) {
                    continue;
                }
                usedTotal = usedTotal.add(row.getAmount());
                if (refundOutTradeNo.equals(row.getOutTradeNo())) {
                    alreadyRefunded = alreadyRefunded.add(row.getAmount());
                }
            }
            BigDecimal paid = payment.getAmount() == null ? BigDecimal.ZERO : payment.getAmount();
            BigDecimal capacity = paid.subtract(usedTotal).max(BigDecimal.ZERO);
            legs.add(new RefundLeg(payment, refundOutTradeNo, alreadyRefunded, capacity));
        }
        return legs;
    }

    /**
     * 该笔支付上已经退出去的钱。
     *
     * <p>两个键都要查：本机制写的 {@code REFUND_CHG_<支付流水号>}，以及该订单自己
     * 普通退款写的 {@code REFUND_<支付流水号>}（改签降价时原订单退过差价，那笔钱
     * 同样占用了渠道的可退额度）。</p>
     */
    private List<PaymentRecord> refundRowsForLeg(PaymentRecord payment, String legRefundOutTradeNo) {
        List<String> keys = new ArrayList<>();
        keys.add(legRefundOutTradeNo);
        String plainKey = "REFUND_" + payment.getOutTradeNo();
        if (!plainKey.equals(legRefundOutTradeNo)) {
            keys.add(plainKey);
        }
        return paymentRecordMapper.selectList(
                new LambdaQueryWrapper<PaymentRecord>()
                        .in(PaymentRecord::getOutTradeNo, keys)
                        .eq(PaymentRecord::getStatus, "SUCCESS"));
    }

    /**
     * 某笔支付的退款流水号。
     *
     * <p>被退的是当前订单自己的支付时，沿用 {@code "REFUND_" + 原支付流水号"}（与历史
     * 行为一致）；被退的是改签链上另一张订单的支付时，改用
     * {@code "REFUND_CHG_" + 原支付流水号"}——{@code out_trade_no} 有唯一索引，若照抄
     * 就会与那张订单自己的退款撞键。</p>
     */
    private String legRefundOutTradeNo(PaymentRecord payment, Long orderId) {
        boolean ownOrderPayment = payment.getOrderId() != null && payment.getOrderId().equals(orderId);
        return (ownOrderPayment ? "REFUND_" : "REFUND_CHG_") + payment.getOutTradeNo();
    }

    /** 拆分退款中的一笔：被退的支付、退款流水号、已退金额、剩余可退额度。 */
    private record RefundLeg(PaymentRecord payment, String refundOutTradeNo,
                             BigDecimal alreadyRefunded, BigDecimal capacity) {
    }

    /**
     * SubTask 9.3: 异步退款入口（用于改签差价退款场景）。
     * <p>
     * 改签产生差价需要退款时，同步调用 {@link #processRefund} 会阻塞 HTTP 请求，
     * 当支付渠道响应较慢（如 SIMULATED 渠道 1-3s 延迟 + 重试）容易触发
     * Gateway 504 超时。该方法通过 {@code @Async("eventExecutor")} 在后台线程
     * 执行退款，主流程（改签）立即返回 200。
     * </p>
     * <p>
     * 异步退款失败时不影响改签订单状态，仅记录日志，由后台任务或 admin 处理。
     * </p>
     *
     * @param orderId 订单 ID
     * @param userId  用户 ID
     */
    @Async("eventExecutor")
    public void processRefundAsync(Long orderId, Long userId) {
        try {
            log.info("Async refund started for change order: orderId={}, userId={}", orderId, userId);
            PaymentVO result = processRefund(orderId, userId);
            log.info("Async refund completed: orderId={}, success={}, status={}, message={}",
                    orderId, result.isSuccess(), result.getStatus(), result.getMessage());
        } catch (Exception e) {
            // 异步退款失败仅记录日志，不影响已完成的改签订单状态
            log.error("Async refund failed for orderId={}, userId={}: {} — 改签订单状态保持不变，需 admin 介入处理",
                    orderId, userId, e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------
    // Timeout cancellation (scheduled)
    // ------------------------------------------------------------------

    /**
     * Scan for PENDING orders that were created more than 30 minutes ago
     * and have not been paid, and cancel them automatically.
     * <p>
     * Runs every 5 minutes (300,000 ms). Each order is cancelled
     * independently — a failure on one does not prevent the next.
     * <p>
     * The cancellation delegates to {@link OrderService#cancelOrder(Long, Long)}
     * which handles seat release, state machine transition, and waiting-list
     * notification in a single transaction.
     */
    @Scheduled(fixedDelay = 300_000)
    @Transactional
    public void cancelExpiredOrders() {
        RLock lock = redissonClient.getLock("lock:payment:cancel-expired");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running cancelExpiredOrders, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("cancelExpiredOrders lock acquisition interrupted, skipping");
            return;
        }
        try {
            LocalDateTime threshold = LocalDateTime.now().minusMinutes(cancelExpiredMinutes);

            List<Order> expiredOrders = orderMapper.selectList(
                    new LambdaQueryWrapper<Order>()
                            .eq(Order::getStatus, "PENDING")
                            .lt(Order::getCreatedAt, threshold));

            if (expiredOrders.isEmpty()) {
                return;
            }

            log.info("Found {} expired PENDING orders (created before {}), initiating timeout cancellation",
                    expiredOrders.size(), threshold);

            int successCount = 0;
            int failCount = 0;
            for (Order order : expiredOrders) {
                try {
                    // 检查是否存在「未终结」的支付记录，避免在用户已支付或支付在途时误取消订单。
                    // PROCESSING = 支付在途；SUCCESS = 渠道已经收了钱。
                    // SUCCESS 这一支尤其关键：它正是 PaymentCompletionService 描述的
                    // 「记录已提交、订单未更新」分裂态的残留。若此时取消订单，等于把用户
                    // 已经付款的票直接作废并释放座位。
                    Long unsettledPaymentCount = paymentRecordMapper.selectCount(
                            new LambdaQueryWrapper<PaymentRecord>()
                                    .eq(PaymentRecord::getOrderId, order.getId())
                                    .in(PaymentRecord::getStatus, "PROCESSING", "SUCCESS"));
                    if (unsettledPaymentCount > 0) {
                        log.info("Skipping cancel: payment in progress or already paid, orderId={}, orderNo={}",
                                order.getId(), order.getOrderNo());
                        continue;
                    }
                    orderService.cancelOrder(order.getId(), order.getUserId());
                    successCount++;
                    log.info("Timeout cancelled order: orderNo={}, userId={}, createdAt={}",
                            order.getOrderNo(), order.getUserId(), order.getCreatedAt());
                } catch (Exception e) {
                    failCount++;
                    log.error("Failed to timeout cancel order: orderNo={}, userId={}, error={}",
                            order.getOrderNo(), order.getUserId(), e.getMessage());
                }
            }

            log.info("Timeout cancellation complete: {} succeeded, {} failed out of {}",
                    successCount, failCount, expiredOrders.size());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    // ------------------------------------------------------------------
    // Reconciliation (scheduled)
    // ------------------------------------------------------------------

    /**
     * Reconcile PROCESSING payment records by actively querying the gateway.
     * <p>
     * Runs every 10 minutes. Scans for PaymentRecords in PROCESSING status
     * older than 5 minutes (to avoid racing with in-flight callbacks) and
     * calls the gateway's queryPayment() to determine the true status.
     * <p>
     * On SUCCESS: atomically updates the record to SUCCESS and marks the
     * order as PAID via {@link OrderService#payOrder(Long, Long)}.
     * On FAILED: atomically updates the record to FAILED; the order remains
     * PENDING and will be cancelled by {@link #cancelExpiredOrders()}.
     * On PROCESSING: skips (still in progress at the gateway).
     */
    @Scheduled(fixedDelayString = "${payment.reconcile.interval-ms:600000}")
    public void reconcileProcessingOrders() {
        RLock lock = redissonClient.getLock("lock:payment:reconcile");
        try {
            if (!lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                log.debug("Another instance is running reconcileProcessingOrders, skipping");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("reconcileProcessingOrders lock acquisition interrupted, skipping");
            return;
        }
        try {
            LocalDateTime threshold = LocalDateTime.now().minusMinutes(reconcileThresholdMinutes);

            // Refund records are excluded: the gateway's payment-query API takes the
            // ORIGINAL trade number, so querying a "REFUND_..." out_trade_no returns
            // "not found" -- which this reconciler would then write down as FAILED even
            // though the refund may have succeeded. Alipay has no refund-query wired up
            // here, so a stuck refund is left for a human rather than guessed at.
            List<PaymentRecord> processingRecords = paymentRecordMapper.selectList(
                    new LambdaQueryWrapper<PaymentRecord>()
                            .eq(PaymentRecord::getStatus, "PROCESSING")
                            .notLikeRight(PaymentRecord::getOutTradeNo, "REFUND_")
                            .lt(PaymentRecord::getCreatedAt, threshold)
                            .lt(PaymentRecord::getReconcileRetryCount, reconcileMaxRetry));

            if (processingRecords.isEmpty()) {
                return;
            }

            log.info("Found {} PROCESSING payment records older than {}, initiating reconciliation",
                    processingRecords.size(), threshold);

            int successCount = 0;
            int failCount = 0;
            for (PaymentRecord record : processingRecords) {
                try {
                    PaymentGateway.PayResult result = paymentRouter.route(record.getChannel())
                            .queryPayment(record.getOutTradeNo());
                    String status = result.status().name();

                    switch (status) {
                        case "SUCCESS", "FAILED" -> {
                            String oldStatus = record.getStatus();
                            // Fast path: idempotent skip if already in target status
                            if (oldStatus.equals(status)) {
                                log.info("Reconcile skip: record already in target status, outTradeNo={}, status={}",
                                        record.getOutTradeNo(), status);
                                successCount++;
                                continue;
                            }
                            // Atomic status transition (only first writer wins)
                            int updated = paymentRecordMapper.update(null,
                                    new LambdaUpdateWrapper<PaymentRecord>()
                                            .eq(PaymentRecord::getId, record.getId())
                                            .eq(PaymentRecord::getStatus, oldStatus)
                                            .set(PaymentRecord::getStatus, status)
                                            .set(PaymentRecord::getNotifyStatus, status)
                                            .set(result.transactionNo() != null,
                                                    PaymentRecord::getGatewayTxnId, result.transactionNo())
                                            .set(PaymentRecord::getPaidAt, LocalDateTime.now()));
                            if (updated == 0) {
                                log.info("Reconcile skip: record already updated by concurrent callback, outTradeNo={}, oldStatus={}",
                                        record.getOutTradeNo(), oldStatus);
                                successCount++;
                                continue;
                            }
                            log.info("Reconcile updated payment record: outTradeNo={}, status={}, gatewayTxnId={}",
                                    record.getOutTradeNo(), status, result.transactionNo());
                            if ("SUCCESS".equals(status)) {
                                OrderVO paidOrder = orderService.payOrder(record.getOrderId(), record.getUserId());
                                log.info("Order marked as PAID via reconcile: orderId={}, outTradeNo={}",
                                        record.getOrderId(), record.getOutTradeNo());
                                publishInventorySyncEvent(record, paidOrder);
                            }
                            successCount++;
                        }
                        case "PROCESSING" -> {
                            // retryCount+1,达限写死信
                            int newRetryCount = (record.getReconcileRetryCount() == null ? 0 : record.getReconcileRetryCount()) + 1;
                            paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                                    .eq(PaymentRecord::getId, record.getId())
                                    .set(PaymentRecord::getReconcileRetryCount, newRetryCount));
                            if (newRetryCount >= reconcileMaxRetry) {
                                writeDeadLetter(record.getOutTradeNo(), record.getChannel(), null,
                                        PaymentDeadLetter.REASON_STUCK_PROCESSING, record.getAmount(), record.getAmount());
                                log.warn("Payment record stuck in PROCESSING after {} retries, dead letter written: outTradeNo={}",
                                        reconcileMaxRetry, record.getOutTradeNo());
                            } else {
                                log.info("Reconcile still PROCESSING (retry {}/{}): outTradeNo={}",
                                        newRetryCount, reconcileMaxRetry, record.getOutTradeNo());
                            }
                            successCount++;
                        }
                        default -> {
                            log.warn("Reconcile skip: unknown gateway status, outTradeNo={}, status={}",
                                    record.getOutTradeNo(), status);
                            successCount++;
                        }
                    }
                } catch (Exception e) {
                    failCount++;
                    log.error("Reconcile failed for payment record: outTradeNo={}, error={}",
                            record.getOutTradeNo(), e.getMessage(), e);
                    // Failing to even ASK the gateway must still consume the retry budget.
                    // Otherwise a record whose channel became unavailable (route() now rejects
                    // it with 400) is retried every cycle forever and never escalated, because
                    // the counter is otherwise only advanced by a successful "still
                    // PROCESSING" answer.
                    try {
                        int retryAfterError = (record.getReconcileRetryCount() == null
                                ? 0 : record.getReconcileRetryCount()) + 1;
                        paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                                .eq(PaymentRecord::getId, record.getId())
                                .set(PaymentRecord::getReconcileRetryCount, retryAfterError));
                        if (retryAfterError >= reconcileMaxRetry) {
                            writeDeadLetter(record.getOutTradeNo(), record.getChannel(), null,
                                    PaymentDeadLetter.REASON_STUCK_PROCESSING,
                                    record.getAmount(), record.getAmount());
                            log.warn("Payment record could not be reconciled after {} attempts, "
                                            + "dead letter written: outTradeNo={}",
                                    reconcileMaxRetry, record.getOutTradeNo());
                        }
                    } catch (Exception nested) {
                        log.error("Failed to record reconcile failure for outTradeNo={}: {}",
                                record.getOutTradeNo(), nested.getMessage());
                    }
                }
            }

            log.info("Reconciliation complete: {} succeeded, {} failed out of {}",
                    successCount, failCount, processingRecords.size());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Write a payment callback failure to the dead-letter table for later
     * replay/manual intervention.  This method intentionally does NOT use
     * {@code @Transactional}: it is called from inside {@code @Transactional}
     * methods (e.g. {@link #handlePaymentCallback}), and we want the dead-letter
     * insert to commit independently of the surrounding transaction.  With
     * MyBatis-Plus a single {@code insert} auto-commits, so even if the caller
     * later throws and rolls back, the dead-letter row is already persisted.
     * All exceptions are swallowed (logged at ERROR) so that dead-letter
     * failures never mask the original business error.
     */
    public void writeDeadLetter(String outTradeNo, String channel, Map<String, String> params,
                                String reason, BigDecimal callbackAmount, BigDecimal recordAmount) {
        try {
            PaymentDeadLetter deadLetter = new PaymentDeadLetter();
            // out_trade_no / channel / raw_params are NOT NULL in V46 with no column default,
            // so a bare null here aborts the insert with
            // "Field 'xxx' doesn't have a default value" and the failure reason is lost.
            // That is exactly the case for a signature-verification failure: the gateway
            // rejected the payload, so params may be absent or carry no out_trade_no.
            // Persist a placeholder instead so the dead letter still lands and can be
            // inspected/replayed by an operator.
            deadLetter.setOutTradeNo(isBlank(outTradeNo) ? UNKNOWN_OUT_TRADE_NO : outTradeNo);
            deadLetter.setChannel(isBlank(channel) ? UNKNOWN_OUT_TRADE_NO : channel);
            deadLetter.setRawParams(serializeRawParams(params));
            deadLetter.setFailureReason(reason);
            deadLetter.setCallbackAmount(callbackAmount);
            deadLetter.setRecordAmount(recordAmount);
            deadLetter.setReplayCount(0);
            paymentDeadLetterMapper.insert(deadLetter);
            log.warn("Payment callback dead letter written: outTradeNo={}, reason={}", outTradeNo, reason);
        } catch (Exception e) {
            log.error("Failed to write payment dead letter: outTradeNo={}, reason={}", outTradeNo, reason, e);
        }
    }

    /** 空值判定（含全空白串）。 */
    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 序列化死信原始回调参数。raw_params 是 NOT NULL 列，参数缺失时落空对象 {@code "{}"}
     * 而不是 null，保证死信行能写入（重放时 controller 会把它解析成空 Map）。
     */
    private static String serializeRawParams(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return "{}";
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(params);
        } catch (Exception e) {
            log.warn("Failed to serialize dead-letter raw params, storing empty object", e);
            return "{}";
        }
    }

    /**
     * Reset the reconcile retry counter to 0 for a payment record.  Called
     * after a dead-letter replay succeeds so that the record becomes eligible
     * for scheduled reconciliation again.
     */
    public void resetReconcileRetryCount(String outTradeNo) {
        paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOutTradeNo, outTradeNo)
                .set(PaymentRecord::getReconcileRetryCount, 0));
    }

    /**
     * Map gateway-specific trade status strings to our internal PaymentStatus values.
     */
    private String mapTradeStatus(String tradeStatus) {
        if (tradeStatus == null) {
            return "UNKNOWN";
        }
        return switch (tradeStatus.toUpperCase(Locale.ROOT)) {
            case "TRADE_SUCCESS", "SUCCESS" -> "SUCCESS";
            case "TRADE_CLOSED", "FAILED" -> "FAILED";
            case "WAIT_BUYER_PAY", "PROCESSING" -> "PROCESSING";
            case "TRADE_FINISHED" -> "SUCCESS";
            default -> tradeStatus.toUpperCase(Locale.ROOT);
        };
    }
}