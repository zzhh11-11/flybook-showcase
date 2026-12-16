package com.flight.service.payment;

import java.math.BigDecimal;

public interface PaymentGateway {
    String getChannel();

    /**
     * Whether this channel can actually take a payment right now — configured, keyed and
     * initialised. Used to keep unusable channels out of the list shown to customers, so a
     * shopper is never offered a method that is guaranteed to fail.
     */
    default boolean isAvailable() {
        return true;
    }

    /** Initiate payment. Returns payResult with payForm for redirect or status */
    PayResult pay(PayRequest request);

    /** Refund */
    PayResult refund(PayRequest request);

    /** Verify callback signature (for real gateways) */
    default boolean verifyCallback(java.util.Map<String, String> params) {
        return true;
    }

    /**
     * Actively query the payment status from the gateway.
     * Used for reconciliation when async callbacks are lost.
     *
     * <p>The default deliberately reports {@link PaymentStatus#PROCESSING}, not
     * {@code FAILED}. "This channel cannot be queried" is an absence of information, and
     * the reconciler treats a {@code FAILED} result as terminal: it writes the status
     * straight to {@code payment_records} and stops counting retries. A gateway that
     * simply does not implement this method would therefore have every in-flight payment
     * declared failed, which then removes the order from the timeout-cancellation
     * exemption and cancels a ticket the customer had already paid for. Reporting
     * {@code PROCESSING} keeps the record under reconciliation until the retry budget runs
     * out, at which point it is dead-lettered for a human.</p>
     */
    default PayResult queryPayment(String outTradeNo) {
        return new PayResult(false, null,
                "QUERY_NOT_SUPPORTED: This payment channel does not support active query.",
                null, null, PaymentStatus.PROCESSING);
    }

    /**
     * A pay or refund instruction.
     *
     * <p>For a refund, {@code amount} is the money to move <em>this time</em> and
     * {@code originalAmount} is what the original transaction was actually charged.
     * The two are only equal for a full refund of a one-shot payment. WeChat Pay v3
     * demands them separately: {@code amount.total} is defined as "原支付交易的订单总金额"
     * and is what the gateway checks the accumulated refunds against, so reporting the
     * per-call amount there makes later partial refunds look like they exceed the order.</p>
     *
     * <p>{@code refundNo} is the merchant refund number. It must stay identical across
     * retries of the same refund — "同一退款单号多次请求只退一笔" — otherwise a timeout
     * retry books a second, genuine refund. Callers that can derive a stable key should
     * always pass it; the gateways fall back to a generated value when it is null.</p>
     */
    record PayRequest(Long orderId, Long userId, BigDecimal amount, String orderNo,
                      BigDecimal originalAmount, String refundNo) {

        /** Pay, or refund with the original amount inferred by the gateway. */
        public PayRequest(Long orderId, Long userId, BigDecimal amount, String orderNo) {
            this(orderId, userId, amount, orderNo, null, null);
        }

        /** Refund that states the original charge but lets the gateway mint the refund number. */
        public PayRequest(Long orderId, Long userId, BigDecimal amount, String orderNo,
                          BigDecimal originalAmount) {
            this(orderId, userId, amount, orderNo, originalAmount, null);
        }
    }

    record PayResult(boolean success, String transactionNo, String message,
                     String payForm, String redirectUrl, PaymentStatus status) {
        /** Backward-compatible constructor for simple success/failure results */
        public PayResult(boolean success, String transactionNo, String message) {
            this(success, transactionNo, message, null, null,
                 success ? PaymentStatus.SUCCESS : PaymentStatus.FAILED);
        }
        public static PayResult pending(String txnNo, String payForm, String redirectUrl) {
            return new PayResult(false, txnNo, "PENDING", payForm, redirectUrl, PaymentStatus.PROCESSING);
        }
        public static PayResult processing(String txnNo, String msg) {
            return new PayResult(false, txnNo, msg, null, null, PaymentStatus.PROCESSING);
        }
        public static PayResult success(String txnNo, String msg) {
            return new PayResult(true, txnNo, msg, null, null, PaymentStatus.SUCCESS);
        }
        public static PayResult fail(String msg) {
            return new PayResult(false, null, msg, null, null, PaymentStatus.FAILED);
        }
    }
}
