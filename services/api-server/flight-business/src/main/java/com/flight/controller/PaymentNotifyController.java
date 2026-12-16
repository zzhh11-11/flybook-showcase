package com.flight.controller;

import com.flight.dto.response.PaymentStatusVO;
import com.flight.dto.response.Result;
import com.flight.service.PaymentService;
import com.flight.util.SecurityUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/payment")
@RequiredArgsConstructor
public class PaymentNotifyController {

    private final PaymentService paymentService;

    @Value("${payment.frontend-result-url:http://localhost:3000/payment/result}")
    private String frontendResultUrl;

    /**
     * Frontend orders list page URL. Used as the redirect target when
     * Alipay sync return detects the order is already PAID.
     */
    @Value("${payment.frontend-orders-url:http://localhost:3000/orders}")
    private String frontendOrdersUrl;

    /**
     * Alipay async notify callback.
     * Alipay POSTs to this URL after payment is completed.
     */
    @PostMapping("/alipay/notify")
    public String alipayNotify(HttpServletRequest request) {
        Map<String, String> params = new HashMap<>();
        request.getParameterMap().forEach((k, v) -> params.put(k, v[0]));

        log.info("Alipay notify received: out_trade_no={}, trade_status={}",
                 params.get("out_trade_no"), params.get("trade_status"));

        try {
            // Verify signature first, then process
            String result = paymentService.handlePaymentNotify("ALIPAY", params);
            log.info("Alipay notify handled: {}", result);
            return result;
        } catch (Exception e) {
            log.error("Alipay notify error", e);
            return "fail";
        }
    }

    /**
     * Alipay 同步跳转(return_url)回调。
     * <p>
     * 支付宝在用户完成支付后会同步 GET 跳转到 return_url,携带支付参数和签名。
     * 此端点负责后端验签,验签通过后重定向到前端结果页,避免前端直接使用
     * 未验签的参数渲染结果。
     * <p>
     * 注意:同步跳转的验签与异步 notify 相同,都用 verifyCallback()。
     * 同步跳转不携带 cookie,因此该端点需在 SecurityConfig 中 permitAll。
     * <p>
     * 跳转策略(优先级从上到下):
     * <ol>
     *   <li>查询订单实际状态,若已 PAID(SUCCESS),重定向到 {@code /orders?paid=1&orderNo=...},
     *       让用户立即看到支付成功。无论同步验签是否通过,只要订单已支付就跳转。
     *       (异步 notify 是订单状态的真源;同步 return_url 的 RSA2 验签在沙箱环境偶发失败)</li>
     *   <li>订单未支付(PROCESSING / NOT_FOUND),保持原逻辑跳转到 {@code /payment/result},
     *       前端 PaymentResultPage 通过 out_trade_no 轮询确认。</li>
     * </ol>
     */
    @GetMapping("/alipay/return")
    public void alipayReturn(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Map<String, String> params = new HashMap<>();
        request.getParameterMap().forEach((k, v) -> params.put(k, v[0]));

        String outTradeNo = params.get("out_trade_no");
        log.info("Alipay return received: out_trade_no={}, trade_status={}",
                 outTradeNo, params.get("trade_status"));

        // Step 1: Try signature verification + idempotent processing.
        // Sandbox env may throw RSA2 verify errors; we don't abort on failure
        // because async notify may have already marked the order PAID.
        boolean verifyOk = false;
        try {
            String result = paymentService.handlePaymentNotify("ALIPAY", params);
            verifyOk = "success".equals(result);
        } catch (Exception e) {
            log.warn("Alipay return verify error: {}", e.getMessage());
        }

        // Step 2: Query actual order status. Source of truth is async notify —
        // even if sync verification failed, the order may already be PAID.
        if (outTradeNo != null && !outTradeNo.isEmpty()) {
            try {
                PaymentStatusVO statusVO = paymentService.queryPaymentStatusByOutTradeNo(outTradeNo);
                if (statusVO != null && "SUCCESS".equalsIgnoreCase(statusVO.getStatus())) {
                    String orderNo = statusVO.getOrderNo() != null ? statusVO.getOrderNo() : "";
                    log.info("Alipay return: order {} already PAID (verifyOk={}), redirecting to /orders",
                             orderNo, verifyOk);
                    response.sendRedirect(frontendOrdersUrl + "?paid=1&orderNo=" + orderNo);
                    return;
                }
                log.info("Alipay return: order not PAID yet, status={}, redirecting to /payment/result",
                         statusVO != null ? statusVO.getStatus() : "null");
            } catch (Exception e) {
                log.warn("Alipay return: failed to query payment status for out_trade_no={}: {}",
                         outTradeNo, e.getMessage());
            }
        }

        // Step 3: Order not yet PAID — fall back to /payment/result (frontend polls).
        //
        // SECURITY: only the identifier travels in the URL, never a verdict. Earlier
        // versions appended "status=success&trade_status=TRADE_SUCCESS" here, which
        // PaymentResultPage rendered as a success page when polling did not confirm in
        // time. Anyone can type a query string, so that turned the result page into a
        // forgeable "payment succeeded" screen (and it fired precisely in the case where
        // the order was still PROCESSING). The frontend now polls out_trade_no for the
        // authoritative status and says "unknown" when it cannot confirm.
        String redirectUrl = frontendResultUrl + "?out_trade_no=" + (outTradeNo != null ? outTradeNo : "");
        if (!verifyOk) {
            log.info("Alipay return: sync signature verification did not pass; "
                    + "relying on async notify / polling for out_trade_no={}", outTradeNo);
        }
        response.sendRedirect(redirectUrl);
    }

    // NOTE: The simulated payment callback used to live here, annotated
    // @Profile("dev") on the request-mapping method. @Profile has no effect on a
    // method like this, so the endpoint stayed live in production and let anyone
    // mark an order paid from the request body alone. It now lives in
    // SimulatedPaymentNotifyController, which carries @Profile("dev") on the class
    // where the annotation is actually honoured.

    /**
     * WechatPay async notify callback.
     *
     * WeChat Pay API v3 sends callbacks as JSON with the following headers:
     *   Wechatpay-Timestamp   — Unix timestamp
     *   Wechatpay-Nonce       — Random nonce string
     *   Wechatpay-Signature   — Base64-encoded RSA-SHA256 signature
     *   Wechatpay-Serial      — WeChat platform certificate serial number
     *
     * The JSON body contains an encrypted "resource" field that must be
     * decrypted with AES-256-GCM using the API v3 key. The decrypted
     * content contains the actual payment notification data.
     *
     * Verification and decryption are delegated to
     * WechatPayGateway.verifyCallback().
     *
     * WeChat requires the response to be exactly: {"code": "SUCCESS", "message": "成功"}
     * (HTTP 200 with JSON). Any other response triggers retries.
     */
    @PostMapping("/wechat/notify")
    public Map<String, String> wechatNotify(HttpServletRequest request) {
        try {
            // Read raw JSON body (WeChat callbacks are JSON, not form-encoded)
            String body = new String(request.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            log.info("Wechat notify received: size={}B, serial={}",
                    body.length(), request.getHeader("Wechatpay-Serial"));

            // Build params map with special keys for WechatPayGateway.verifyCallback()
            Map<String, String> params = new HashMap<>();
            params.put("_wechat_body",      body);
            params.put("_wechat_timestamp", request.getHeader("Wechatpay-Timestamp"));
            params.put("_wechat_nonce",     request.getHeader("Wechatpay-Nonce"));
            params.put("_wechat_signature", request.getHeader("Wechatpay-Signature"));
            params.put("_wechat_serial",    request.getHeader("Wechatpay-Serial"));

            // handlePaymentNotify calls gateway.verifyCallback(params) which:
            //   1. Verifies the HTTP signature using WeChat public key
            //   2. Decrypts the resource ciphertext using API v3 key (AES-256-GCM)
            //   3. Puts out_trade_no, trade_status, trade_no, buyer_id into params
            //   4. Calls handlePaymentCallback with the normalized fields
            String result = paymentService.handlePaymentNotify("WECHAT", params);
            log.info("Wechat notify handled: {}", result);

            if ("success".equals(result)) {
                return Map.of("code", "SUCCESS", "message", "成功");
            } else {
                // Return FAIL only for verification errors; WeChat will retry
                return Map.of("code", "FAIL", "message", "验签失败");
            }
        } catch (Exception e) {
            log.error("Wechat notify error", e);
            // WeChat will retry on non-200 or non-SUCCESS responses
            return Map.of("code", "FAIL", "message", e.getMessage() != null ? e.getMessage() : "系统错误");
        }
    }

    /**
     * Query payment status (for frontend polling).
     * Returns a typed {@link PaymentStatusVO} with predictable fields.
     */
    @GetMapping("/status/{orderId}")
    public Result<PaymentStatusVO> queryPaymentStatus(@PathVariable Long orderId) {
        Long userId = SecurityUtil.getCurrentUserId();
        return Result.ok(paymentService.queryPaymentStatus(orderId, userId));
    }

    /**
     * On-demand refresh of an order's payment status.
     * <p>
     * Allows the authenticated user to actively trigger a query against the
     * payment gateway to fetch the true payment status, instead of waiting
     * for the scheduled reconciliation task (every 10 minutes). Useful when
     * the async callback is lost or delayed and the order is stuck in PENDING.
     * <p>
     * Requires authentication (default security config). Ownership of the
     * order is verified inside the service.
     */
    @PostMapping("/orders/{orderId}/refresh-status")
    public Result<PaymentStatusVO> refreshOrderStatus(@PathVariable Long orderId) {
        Long userId = SecurityUtil.getCurrentUserId();
        return Result.ok(paymentService.refreshOrderPaymentStatus(orderId, userId));
    }

    /**
     * Query payment status by out_trade_no (for frontend polling when orderId is unavailable).
     * This endpoint is used when Alipay return_url redirects directly to frontend with
     * out_trade_no parameter. No authentication required since the browser may not have
     * a valid session cookie after returning from Alipay.
     */
    @GetMapping("/status/by-out-trade-no/{outTradeNo}")
    public Result<PaymentStatusVO> queryPaymentStatusByOutTradeNo(@PathVariable String outTradeNo) {
        PaymentStatusVO vo = paymentService.queryPaymentStatusByOutTradeNo(outTradeNo);
        if (vo == null) {
            return Result.fail(HttpStatus.NOT_FOUND.value(), "支付记录不存在");
        }
        return Result.ok(vo);
    }
}