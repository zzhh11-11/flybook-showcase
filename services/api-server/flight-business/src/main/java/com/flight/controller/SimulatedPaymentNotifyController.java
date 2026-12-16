package com.flight.controller;

import com.flight.exception.ForbiddenException;
import com.flight.service.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Simulated payment callback, enabled <strong>only in the {@code dev} profile</strong>.
 *
 * <p><strong>Why this is a separate class.</strong> This endpoint previously lived in
 * {@link PaymentNotifyController} and was annotated {@code @Profile("dev")} <em>on the
 * request-mapping method</em>. {@code @Profile} is only honoured on bean definitions
 * ({@code @Component}, {@code @Configuration}, {@code @Bean}) — on a controller method it
 * is silently ignored. The consequence was that an unauthenticated endpoint which marks an
 * order paid based purely on the {@code status} field of the request body stayed
 * <em>live in production</em>, allowing anyone to obtain a ticket without paying.
 *
 * <p>Moving the method onto a class that carries {@code @Profile("dev")} makes the
 * exclusion real: outside the dev profile this controller is never registered, so the
 * route does not exist. {@link com.flight.config.SecurityConfig} deliberately does not
 * permit this path, and {@link com.flight.config.SecurityConfigDev} permits it only in
 * dev, where {@code SimulatedPaymentGateway} posts to it from an async thread that has no
 * {@code SecurityContext}.
 *
 * <p>Real gateways are unaffected: Alipay and WeChat callbacks stay in
 * {@link PaymentNotifyController} and continue to verify signatures.
 */
@Slf4j
@RestController
@RequestMapping("/api/payment")
@RequiredArgsConstructor
@Profile("dev")
public class SimulatedPaymentNotifyController {

    private final PaymentService paymentService;

    /**
     * Simulated payment callback (internal — called by the async thread in
     * SimulatedPaymentGateway). Does NOT require authentication because
     * the async thread has no SecurityContext.
     *
     * <p>SECURITY: This endpoint is for development/testing only, and is registered
     * exclusively in the {@code dev} profile. The real gateways (Alipay/WeChat) use
     * signature verification instead.
     */
    @PostMapping("/simulated/notify")
    public String simulatedNotify(@RequestBody Map<String, Object> body) {
        log.info("Simulated notify received: {}", body);
        try {
            // Use userId from the request body (sent by SimulatedPaymentGateway)
            Object bodyUserId = body.get("userId");
            Long requestUserId = bodyUserId != null ? Long.valueOf(bodyUserId.toString()) : null;

            // SimulatedPaymentGateway sends: orderNo, outcome, transactionNo, userId, amount
            // NOTE: The "orderNo" field in the callback body is actually the outTradeNo
            // (already prefixed with "ORD" by PaymentService.processPayment), because the
            // gateway receives the outTradeNo as request.orderNo(). Do NOT add "ORD" again.
            String orderNo = (String) body.get("orderNo");
            String status = (String) body.getOrDefault("status", body.get("outcome"));
            String gatewayTxnId = (String) body.get("transactionNo");
            String buyerId = requestUserId != null ? requestUserId.toString() : "0";
            BigDecimal callbackAmount = null;
            Object amountObj = body.get("amount");
            if (amountObj != null) {
                try {
                    callbackAmount = new BigDecimal(amountObj.toString());
                } catch (NumberFormatException e) {
                    log.warn("Invalid amount in simulated notify: {}", amountObj);
                }
            }

            // Use orderNo directly as outTradeNo (it already includes the "ORD" prefix)
            String outTradeNo = orderNo;

            paymentService.handlePaymentCallback(outTradeNo, status, gatewayTxnId, buyerId, callbackAmount);
            return "success";
        } catch (ForbiddenException e) {
            log.error("Simulated notify forbidden: {}", e.getMessage());
            return "fail";
        } catch (Exception e) {
            log.error("Simulated notify error", e);
            return "fail";
        }
    }
}