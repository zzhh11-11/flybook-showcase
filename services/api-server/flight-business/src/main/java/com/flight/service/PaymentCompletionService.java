package com.flight.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.flight.dto.response.OrderVO;
import com.flight.entity.PaymentRecord;
import com.flight.mapper.PaymentRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Applies the money-critical half of a payment callback inside a single transaction:
 * the conditional update of {@code payment_records} <em>and</em> the order transition to
 * PAID.
 *
 * <p><strong>Why this is a separate bean.</strong> The logic used to live inline in
 * {@link PaymentService#handlePaymentCallback}, which is reached from
 * {@link PaymentService#handlePaymentNotify} through a plain {@code this} call. Spring's
 * {@code @Transactional} is proxy-based, so a self-invocation bypasses it entirely: on the
 * Alipay/WeChat callback path the annotation did nothing and the record update committed
 * on its own before {@code payOrder()} ran.</p>
 *
 * <p>The consequence was a state that nothing repaired. If {@code payOrder()} then failed,
 * the payment record was already committed as {@code SUCCESS} while the order stayed
 * {@code PENDING}; the gateway's next retry hit the "same status" fast path and returned
 * success without ever paying the order, {@code reconcileProcessingOrders} only scans
 * {@code PROCESSING} records, and {@code cancelExpiredOrders} only exempts orders with a
 * {@code PROCESSING} record -- so the paid order was eventually cancelled. A customer who
 * had paid lost the ticket.</p>
 *
 * <p>Splitting the transition into its own bean makes the proxy apply on every path, so
 * the two writes now commit together or not at all. A failure rolls the record back to
 * {@code PROCESSING}, which keeps the order exempt from timeout cancellation and lets the
 * next callback or the scheduled reconciler finish the job.</p>
 *
 * <p>Dead-letter writes deliberately stay in {@link PaymentService}, outside this
 * transaction, so they still survive the rollback that follows a rejected callback.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentCompletionService {

    private final PaymentRecordMapper paymentRecordMapper;
    private final OrderService orderService;

    /** What {@link #applyTransition} actually did. */
    public enum Outcome {
        /** Another callback won the race; nothing was changed. */
        ALREADY_APPLIED,
        /** The record moved to a non-SUCCESS status; the order is untouched. */
        APPLIED,
        /** The record moved to SUCCESS and the order is now PAID. */
        APPLIED_AND_PAID
    }

    /**
     * @param outcome   what happened
     * @param paidOrder the paid order when {@code outcome == APPLIED_AND_PAID}, else {@code null}
     */
    public record TransitionOutcome(Outcome outcome, OrderVO paidOrder) {
    }

    /**
     * Atomically move the payment record from its current status to {@code status}, and
     * mark the order PAID when that status is {@code SUCCESS}.
     *
     * <p>Idempotency comes from the conditional {@code WHERE status = oldStatus} clause:
     * only the first callback to arrive matches a row, every later one sees zero affected
     * rows and reports {@link Outcome#ALREADY_APPLIED}. Because the order update now shares
     * this transaction, a failure here rolls the record back too instead of leaving the
     * record and the order disagreeing.</p>
     *
     * @param record       the payment record as read by the caller (its status is the expected old status)
     * @param status       the new status derived from the gateway
     * @param gatewayTxnId gateway transaction id, may be {@code null}
     * @param buyerId      payer identifier, may be {@code null}
     * @return what happened, plus the paid order when payment completed
     */
    @Transactional
    public TransitionOutcome applyTransition(PaymentRecord record, String status,
                                             String gatewayTxnId, String buyerId) {
        String oldStatus = record.getStatus();

        int updated = paymentRecordMapper.update(null,
                new LambdaUpdateWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getId, record.getId())
                        .eq(PaymentRecord::getStatus, oldStatus)
                        .set(PaymentRecord::getStatus, status)
                        .set(PaymentRecord::getNotifyStatus, status)
                        .set(gatewayTxnId != null, PaymentRecord::getGatewayTxnId, gatewayTxnId)
                        .set(buyerId != null, PaymentRecord::getBuyerId, buyerId)
                        .set(PaymentRecord::getPaidAt, LocalDateTime.now()));

        if (updated == 0) {
            log.info("Payment transition skipped, already applied: outTradeNo={}, oldStatus={}",
                    record.getOutTradeNo(), oldStatus);
            return new TransitionOutcome(Outcome.ALREADY_APPLIED, null);
        }

        log.info("Payment record updated: outTradeNo={}, status={}, gatewayTxnId={}",
                record.getOutTradeNo(), status, gatewayTxnId);

        if (!"SUCCESS".equals(status)) {
            return new TransitionOutcome(Outcome.APPLIED, null);
        }

        OrderVO paidOrder = orderService.payOrder(record.getOrderId(), record.getUserId());
        log.info("Order marked as PAID via callback: orderId={}, outTradeNo={}",
                record.getOrderId(), record.getOutTradeNo());
        return new TransitionOutcome(Outcome.APPLIED_AND_PAID, paidOrder);
    }
}