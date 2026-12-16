package com.flight.service.payment;

import com.flight.exception.BadRequestException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class PaymentRouter {

    private static final Map<String, String> CHANNEL_LABELS = Map.of(
        "ALIPAY", "支付宝",
        "WECHAT", "微信支付",
        "SIMULATED", "模拟支付(完整流程)",
        "MOCK", "模拟支付(即时)"
    );

    private final List<PaymentGateway> gateways;
    private final Map<String, PaymentGateway> gatewayMap = new HashMap<>();

    @PostConstruct
    public void init() {
        for (PaymentGateway g : gateways) {
            gatewayMap.put(g.getChannel(), g);
        }
        logChannels();
    }

    private void logChannels() {
        var logger = LoggerFactory.getLogger(PaymentRouter.class);
        logger.info("Payment channels registered: {}", gatewayMap.keySet());
    }

    /**
     * Resolve the gateway for {@code channel}.
     *
     * <p>Throws {@link BadRequestException} (HTTP 400) rather than
     * {@code IllegalArgumentException}: an unknown or not-yet-configured channel is a bad
     * request from the caller, not a server fault, and it used to surface as a 500.</p>
     */
    public PaymentGateway route(String channel) {
        PaymentGateway gateway = channel == null ? null : gatewayMap.get(channel.toUpperCase(java.util.Locale.ROOT));
        if (gateway == null) {
            throw new BadRequestException("不支持的支付渠道: " + channel);
        }
        if (!gateway.isAvailable()) {
            throw new BadRequestException("支付渠道当前不可用: " + channel);
        }
        return gateway;
    }

    /** Channel codes that are registered AND currently usable. */
    public List<String> getAvailableChannels() {
        return gatewayMap.entrySet().stream()
            .filter(e -> e.getValue().isAvailable())
            .map(Map.Entry::getKey)
            .toList();
    }

    /**
     * List channels with display labels for frontend rendering. Only channels that can
     * actually take a payment are returned, so the UI never offers a dead method.
     */
    public List<ChannelInfo> getChannels() {
        return gatewayMap.entrySet().stream()
            .filter(e -> e.getValue().isAvailable())
            .map(e -> new ChannelInfo(e.getKey(), CHANNEL_LABELS.getOrDefault(e.getKey(), e.getKey())))
            .toList();
    }

    public record ChannelInfo(String code, String label) {
    }
}