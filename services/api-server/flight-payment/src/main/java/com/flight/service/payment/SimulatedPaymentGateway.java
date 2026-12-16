package com.flight.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestTemplate;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executor;

/**
 * High-fidelity simulated payment gateway.
 *
 * Payment outcome distribution (configurable via application.yml):
 *   - 70% success (immediate async callback after 200-800ms)
 *   - 15% failure (balance insufficient / card error)
 *   - 10% delayed success (PROCESSING for 3-8 seconds, then async callback)
 *   -  3% timeout (stays PROCESSING forever, needs manual cancel after 30min)
 *   -  2% blocked by risk control
 *
 * Uses a SecureRandom for non-deterministic, unique transaction numbers.
 * Uses @Async("eventExecutor") to simulate async callbacks via RestTemplate.
 */
@Slf4j
@Component
@org.springframework.context.annotation.Profile("dev")
public class SimulatedPaymentGateway implements PaymentGateway {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String HEX_CHARS = "0123456789ABCDEF";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int TXN_HEX_LENGTH = 8;
    private static final int FORM_SUCCESS_DELAY_MIN = 200;
    private static final int FORM_SUCCESS_DELAY_MAX = 801;
    private static final int FAIL_DELAY_MIN = 400;
    private static final int FAIL_DELAY_MAX = 1201;
    private static final int DELAYED_SUCCESS_DELAY_MIN = 3000;
    private static final int DELAYED_SUCCESS_DELAY_MAX = 8001;
    private static final int TIMEOUT_FORM_DELAY_MS = 300000;
    private static final int CALLBACK_SUCCESS_DELAY_MAX = 3001;
    private static final int DEFAULT_CALLBACK_DELAY_MS = 200;
    private static final double REFUND_SUCCESS_RATE = 0.90;

    private final RestTemplate restTemplate;
    private final Executor eventExecutor;

    @Value("${payment.callback.base-url:http://localhost:8080}")
    private String callbackBaseUrl;

    @Value("${payment.simulation.success-rate:0.70}")
    private double successRate;

    @Value("${payment.simulation.delay-success-rate:0.10}")
    private double delaySuccessRate;

    @Value("${payment.simulation.fail-rate:0.15}")
    private double failRate;

    @Value("${payment.simulation.timeout-rate:0.03}")
    private double timeoutRate;

    @Value("${payment.simulation.risk-block-rate:0.02}")
    private double riskBlockRate;

    /**
     * Dev 退款成功开关（SubTask 9.1）。
     * true  -> SIMULATED 渠道退款直接返回 SUCCESS（dev 环境默认）
     * false -> 走原有随机失败逻辑（prod 环境保持原行为）
     */
    @Value("${payment.simulation.refund-success:false}")
    private boolean refundSuccessForced;

    /**
     * Dev 演示开关：为 true 时跳过随机结果分布，恒返回 SUCCESS。
     * 用于 dev/演示环境避免 15% 随机失败 / 3% 超时 / 2% 风控阻断阻塞下单主流程；
     * 设为 false 可恢复完整分布以测试失败/超时/风控分支。生产环境默认 false
     * （SimulatedPaymentGateway 仅在 dev profile 生效，prod 使用真实网关）。
     */
    @Value("${payment.simulation.force-success:false}")
    private boolean forceSuccess;

    /** Cryptographically strong random for unique transaction numbers */
    private final Random random;

    public SimulatedPaymentGateway(RestTemplate restTemplate,
                                   @Qualifier("eventExecutor") Executor eventExecutor) {
        this.restTemplate = restTemplate;
        this.eventExecutor = eventExecutor;
        this.random = new SecureRandom();
    }

    @Override
    public String getChannel() {
        return "SIMULATED";
    }

    /**
     * Generate a realistic transaction number like SIM20260611A8F3.
     */
    private String generateTransactionNo() {
        String date = LocalDate.now().format(DATE_FMT);
        StringBuilder hex = new StringBuilder(TXN_HEX_LENGTH);
        for (int i = 0; i < TXN_HEX_LENGTH; i++) {
            hex.append(HEX_CHARS.charAt(random.nextInt(HEX_CHARS.length())));
        }
        return "SIM" + date + hex;
    }

    /**
     * Determine payment outcome based on configured probability distribution.
     */
    private String determineOutcome() {
        // Dev/demo: force the golden path so checkout never fails randomly.
        if (forceSuccess) {
            return "SUCCESS";
        }
        double roll = random.nextDouble();
        double cumulative = 0.0;

        cumulative += successRate;
        if (roll < cumulative) {
            return "SUCCESS";
        }

        cumulative += failRate;
        if (roll < cumulative) {
            return "FAIL";
        }

        cumulative += delaySuccessRate;
        if (roll < cumulative) {
            return "DELAYED_SUCCESS";
        }

        cumulative += timeoutRate;
        if (roll < cumulative) {
            return "TIMEOUT";
        }

        // remaining: riskBlockRate
        return "RISK_BLOCK";
    }

    /**
     * Initiate a simulated payment.
     *
     * Returns PayResult.pending() with an HTML payForm that simulates the
     * payment page. The payForm auto-triggers an async callback to the
     * notify endpoint after a realistic delay.
     */
    @Override
    public PayResult pay(PayRequest request) {
        String txnNo = generateTransactionNo();
        String outcome = determineOutcome();

        log.info("SIMULATED payment initiated: orderNo={}, orderId={}, amount={}, txnNo={}, outcome={}",
                request.orderNo(), request.orderId(), request.amount(), txnNo, outcome);

        String payForm = generatePayForm(request, txnNo, outcome);

        // Kick off async callback simulation
        scheduleAsyncCallback(request, txnNo, outcome);

        if ("RISK_BLOCK".equals(outcome)) {
            return PayResult.fail("RISK_BLOCK: Payment blocked by risk control");
        }

        // Simulated gateway uses inline payForm instead of redirect, so redirectUrl is null.
        return PayResult.pending(txnNo, payForm, null);
    }

    /**
     * Generate an HTML payForm that simulates a payment page.
     *
     * <p>DEFECT-006 fix: The form no longer auto-submits to the notify
     * endpoint. The browser-side callback was unreliable because
     * {@code callbackBaseUrl} points to the backend port (8082) which is
     * not reachable from the browser in some Docker networking setups.
     * The backend already fires an async RestTemplate callback after
     * transaction commit (see {@link #scheduleAsyncCallback}), which is
     * sufficient to update the order status. The frontend polls the
     * payment status to detect completion.</p>
     *
     * <p>The payForm now only renders a visual simulation of the payment
     * processing flow (connecting → processing → verifying → done).</p>
     */
    private String generatePayForm(PayRequest request, String txnNo, String outcome) {
        // Visual-only delay for the final status message; does NOT trigger any HTTP call.
        int visualDelayMs = getFormDelay(outcome);
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>Simulated Payment - %s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                               background: linear-gradient(135deg, #667eea 0%%, #764ba2 100%%);
                               min-height: 100vh; display: flex; align-items: center; justify-content: center; }
                        .card { background: white; border-radius: 16px; padding: 40px; max-width: 480px;
                                width: 90%%; box-shadow: 0 20px 60px rgba(0,0,0,0.3); }
                        .card h2 { color: #333; margin-bottom: 24px; font-size: 22px; text-align: center; }
                        .row { display: flex; justify-content: space-between; padding: 12px 0;
                               border-bottom: 1px solid #eee; }
                        .row .label { color: #666; }
                        .row .value { font-weight: 600; color: #333; }
                        .amount { font-size: 32px; text-align: center; color: #e74c3c; margin: 20px 0;
                                  font-weight: 700; }
                        .status { text-align: center; padding: 20px; }
                        .spinner { display: inline-block; width: 40px; height: 40px; border: 4px solid #f3f3f3;
                                   border-top: 4px solid #667eea; border-radius: 50%%; animation: spin 1s linear infinite; }
                        .spinner.done { border-top-color: #10b981; animation: none; border-radius: 50%%;
                                        border-color: #10b981 #10b981 #10b981 #10b981; }
                        @keyframes spin { 0%% { transform: rotate(0deg); } 100%% { transform: rotate(360deg); } }
                        .info { text-align: center; color: #888; font-size: 13px; margin-top: 16px; }
                        .sim-badge { display: inline-block; background: #667eea; color: white; padding: 2px 10px;
                                     border-radius: 12px; font-size: 11px; margin-bottom: 8px; }
                        #done-block { display: none; text-align: center; padding: 12px 0; }
                        #done-block .ok { color: #10b981; font-size: 22px; font-weight: 600; }
                    </style>
                    <script>
                        // Visual-only status progression. No network calls are made from the browser.
                        // The backend fires an async RestTemplate callback after transaction commit,
                        // and the frontend polls /api/pay/{id}/status to detect completion.
                        setTimeout(function() {
                            document.getElementById('status-text').innerText = 'Processing payment...';
                        }, 600);
                        setTimeout(function() {
                            document.getElementById('status-text').innerText = 'Verifying with bank...';
                        }, 1400);
                        setTimeout(function() {
                            document.getElementById('spinner').classList.add('done');
                            document.getElementById('status-text').innerText = 'Payment completed. Please wait...';
                            document.getElementById('done-block').style.display = 'block';
                        }, %d);
                    </script>
                </head>
                <body>
                    <div class="card">
                        <div style="text-align:center;"><span class="sim-badge">SIMULATED GATEWAY</span></div>
                        <h2>Payment Confirmation</h2>
                        <div class="row"><span class="label">Order No</span><span class="value">%s</span></div>
                        <div class="row"><span class="label">Transaction No</span><span class="value">%s</span></div>
                        <div class="amount">¥%.2f</div>
                        <div class="row"><span class="label">Order ID</span><span class="value">%d</span></div>
                        <div class="row"><span class="label">User ID</span><span class="value">%d</span></div>
                        <div class="status">
                            <div id="spinner" class="spinner"></div>
                            <p id="status-text" style="margin-top:12px;color:#666;">Connecting to payment network...</p>
                        </div>
                        <div id="done-block">
                            <p class="ok">✓ Transaction Submitted</p>
                        </div>
                        <div class="info">
                            Outcome: <strong>%s</strong> | This is a simulated payment for development/testing.
                        </div>
                    </div>
                </body>
                </html>
                """.formatted(buildPayFormArgs(request, txnNo, outcome, visualDelayMs));
    }

    /**
     * Build the format arguments for the pay form template.
     *
     * <p>Dynamic string values (orderNo, txnNo, outcome) are HTML-escaped before
     * being interpolated into the template to prevent injection (修复：此前直接
     * 用 %s 拼接未转义)。Numeric values (amount/orderId/userId) are system-generated
     * and not user free text, so no escaping is required.</p>
     */
    private Object[] buildPayFormArgs(PayRequest request, String txnNo, String outcome, int visualDelayMs) {
        return new Object[]{
                escapeHtml(txnNo),
                visualDelayMs,
                escapeHtml(request.orderNo()),
                escapeHtml(txnNo),
                request.amount(),
                request.orderId(),
                request.userId(),
                escapeHtml(outcome)
        };
    }

    /**
     * HTML 转义，防止将订单号/交易号等动态值拼入支付页面 HTML 时产生注入。
     */
    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    /**
     * Calculate the visual delay for the pay form's status progression.
     *
     * <p>This is purely a UI animation delay and does NOT trigger any HTTP
     * callback. The actual payment notification is handled by the async
     * RestTemplate callback in {@link #doAsyncCallback}.</p>
     */
    private int getFormDelay(String outcome) {
        return switch (outcome) {
            case "FAIL" -> random.nextInt(FAIL_DELAY_MIN, FAIL_DELAY_MAX);
            case "DELAYED_SUCCESS" -> random.nextInt(DELAYED_SUCCESS_DELAY_MIN, DELAYED_SUCCESS_DELAY_MAX);
            case "TIMEOUT" -> TIMEOUT_FORM_DELAY_MS;
            // SUCCESS and any unknown outcome use the standard success delay
            default -> random.nextInt(FORM_SUCCESS_DELAY_MIN, FORM_SUCCESS_DELAY_MAX);
        };
    }

    /**
     * Schedule an async callback to the notify endpoint.
     * <p>
     * Registers a {@link TransactionSynchronization} so the callback fires
     * only after the calling transaction commits — avoiding the race where
     * the callback executes before the PaymentRecord INSERT is visible.
     * <p>
     * NOTE: This method must run SYNCHRONOUSLY in the caller's thread (the
     * transaction thread) so that {@link TransactionSynchronizationManager}
     * can associate the synchronization with the active transaction. The
     * actual callback work ({@link #doAsyncCallback}) is dispatched to the
     * {@code eventExecutor} from inside {@code afterCommit()}, so it runs
     * asynchronously without blocking the HTTP response.
     * <p>
     * Previous implementation used {@code @Async} on this method, which had
     * two problems: (1) self-invocation from {@link #pay} bypassed the AOP
     * proxy so {@code @Async} was ignored; (2) even if the proxy were used,
     * the async thread would have no transaction context, causing
     * {@code registerSynchronization} to throw {@code IllegalStateException}.
     */
    private void scheduleAsyncCallback(PayRequest request, String txnNo, String outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // Dispatch to executor so the HTTP response is not blocked
                eventExecutor.execute(() -> doAsyncCallback(request, txnNo, outcome));
            }
        });
    }

    /**
     * Perform the actual async HTTP callback after the caller's transaction commits.
     * This is the extracted body of the old scheduleAsyncCallback, with the delay
     * now safely inside afterCommit.
     */
    private void doAsyncCallback(PayRequest request, String txnNo, String outcome) {
        String notifyUrl = callbackBaseUrl + "/api/payment/simulated/notify";

        Map<String, Object> callbackBody = new LinkedHashMap<>();
        callbackBody.put("orderId", request.orderId());
        callbackBody.put("orderNo", request.orderNo());
        callbackBody.put("transactionNo", txnNo);
        callbackBody.put("userId", request.userId());
        callbackBody.put("amount", request.amount().toString());
        callbackBody.put("outcome", outcome);

        try {
            // Simulate realistic latency before callback (commit already happened)
            long delayMs;
            switch (outcome) {
                case "SUCCESS":
                    delayMs = random.nextInt(1000, CALLBACK_SUCCESS_DELAY_MAX);
                    break;
                case "FAIL":
                    delayMs = random.nextInt(FAIL_DELAY_MIN, FAIL_DELAY_MAX);
                    break;
                case "DELAYED_SUCCESS":
                    delayMs = random.nextInt(DELAYED_SUCCESS_DELAY_MIN, DELAYED_SUCCESS_DELAY_MAX);
                    break;
                case "TIMEOUT":
                    // Never call back — stays PROCESSING forever
                    log.warn("SIMULATED timeout: orderNo={}, txnNo={} will never receive callback (simulates user abandonment)",
                            request.orderNo(), txnNo);
                    return;
                default:
                    delayMs = DEFAULT_CALLBACK_DELAY_MS;
            }

            log.info("SIMULATED async callback firing after commit: txnNo={}, outcome={}, delayMs={}",
                    txnNo, outcome, delayMs);

            Thread.sleep(delayMs);

            // Prepare the actual outcome for callback
            if ("DELAYED_SUCCESS".equals(outcome)) {
                callbackBody.put("outcome", "SUCCESS"); // delayed success eventually succeeds
            }

            // Append success/fail details
            if ("FAIL".equals(outcome)) {
                String[] failReasons = {
                        "BALANCE_INSUFFICIENT",
                        "CARD_DECLINED",
                        "BANK_TIMEOUT",
                        "INVALID_CARD_NUMBER",
                        "CVV_MISMATCH"
                };
                callbackBody.put("errorCode", failReasons[random.nextInt(failReasons.length)]);
                callbackBody.put("status", "FAILED");
            } else {
                callbackBody.put("status", "SUCCESS");
            }

            // Send HTTP POST to notify endpoint
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(callbackBody, headers);

            log.info("SIMULATED callback POST to {}: {}", notifyUrl, callbackBody);
            String response = restTemplate.postForObject(notifyUrl, entity, String.class);
            log.info("SIMULATED callback response: {}", response);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("SIMULATED callback interrupted for txnNo={}", txnNo);
        } catch (Exception e) {
            log.error("SIMULATED callback failed for txnNo={}, outcome={}: {}",
                    txnNo, outcome, e.getMessage(), e);
        }
    }

    /**
     * Refund via simulated gateway.
     * 90% success rate with 1-3 second delay.
     *
     * <p>SubTask 9.1: 当 {@code payment.simulated.refund-success=true} 时（dev 环境默认），
     * 直接返回 SUCCESS，避免 ACCOUNT_FROZEN 等随机失败阻塞退款流程。
     * 生产环境保持 {@code false}，走原有随机失败逻辑以测试异常路径。</p>
     */
    @Override
    public PayResult refund(PayRequest request) {
        String txnNo = generateTransactionNo();

        log.info("SIMULATED refund initiated: orderNo={}, orderId={}, amount={}, txnNo={}, refundSuccessForced={}",
                request.orderNo(), request.orderId(), request.amount(), txnNo, refundSuccessForced);

        // Dev 开关：直接返回 SUCCESS，跳过随机失败
        if (refundSuccessForced) {
            log.info("SIMULATED refund success (forced by payment.simulated.refund-success=true): txnNo={}", txnNo);
            return PayResult.success(txnNo, "REFUND_SUCCESS");
        }

        double roll = random.nextDouble();

        if (roll < REFUND_SUCCESS_RATE) {
            // 90% success
            try {
                long delayMs = random.nextInt(1000, CALLBACK_SUCCESS_DELAY_MAX); // 1-3 seconds
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            log.info("SIMULATED refund success: txnNo={}", txnNo);
            return PayResult.success(txnNo, "REFUND_SUCCESS");
        } else {
            // 10% failure
            String[] refundFailReasons = {
                    "REFUND_LIMIT_EXCEEDED",
                    "REFUND_WINDOW_CLOSED",
                    "ACCOUNT_FROZEN"
            };
            String reason = refundFailReasons[random.nextInt(refundFailReasons.length)];
            log.warn("SIMULATED refund failed: txnNo={}, reason={}", txnNo, reason);
            return PayResult.fail("REFUND_FAILED: " + reason);
        }
    }
}