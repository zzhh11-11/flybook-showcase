package com.flight.service.payment;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Random;

@Slf4j
@Component
@Profile("dev")
public class MockPaymentGateway implements PaymentGateway {

    private static final String HEX_CHARS = "0123456789ABCDEF";
    private static final int TXN_HEX_LENGTH = 16;
    private final Random random = new Random();

    @Override
    public String getChannel() {
        return "MOCK";
    }

    /**
     * MOCK is a legacy no-op gateway: {@code PaymentController} rejects the MOCK channel
     * outright (HTTP 400, "请使用 SIMULATED 或其他支付方式"), so it can never take a
     * payment. Report it unavailable so {@link PaymentRouter#getChannels()} does not
     * advertise a method that is guaranteed to fail — previously the shopper was shown
     * "模拟支付(即时)" and got a 400 on submit.
     */
    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public PayResult pay(PayRequest request) {
        log.info("MOCK: processing payment orderId={}, orderNo={}, amount={}",
                request.orderId(), request.orderNo(), request.amount());
        String txnNo = "TXN" + randomHex(TXN_HEX_LENGTH);
        return PayResult.success(txnNo, "模拟支付成功");
    }

    @Override
    public PayResult refund(PayRequest request) {
        log.info("MOCK: processing refund orderId={}, orderNo={}, amount={}",
                request.orderId(), request.orderNo(), request.amount());
        String txnNo = "REF" + randomHex(TXN_HEX_LENGTH);
        return PayResult.success(txnNo, "模拟退款成功");
    }

    private String randomHex(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(HEX_CHARS.charAt(random.nextInt(HEX_CHARS.length())));
        }
        return sb.toString();
    }
}
