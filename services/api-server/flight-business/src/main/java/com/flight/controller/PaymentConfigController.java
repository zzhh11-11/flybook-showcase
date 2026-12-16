package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.service.payment.PaymentRouter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin payment configuration endpoint.
 * <p>
 * Exposes the enabled/configured status of each registered payment channel
 * for the admin panel's payment configuration tab.
 * <p>
 * All endpoints require ADMIN role.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/payment")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PaymentConfigController {

    private final PaymentRouter paymentRouter;

    @Value("${payment.alipay.app-id:}")
    private String alipayAppId;

    @Value("${payment.alipay.enabled:false}")
    private boolean alipayEnabled;

    @Value("${payment.wechat.app-id:}")
    private String wechatAppId;

    @Value("${payment.wechat.enabled:false}")
    private boolean wechatEnabled;

    @Value("${payment.wechat.sandbox:false}")
    private boolean wechatSandbox;

    @Value("${payment.alipay.gateway-url:https://openapi-sandbox.dl.alipaydev.com/gateway.do}")
    private String alipayGatewayUrl;

    /**
     * Get the enabled/configured status for all registered payment channels.
     *
     * @return Result containing a map with key "channels" whose value is
     *         a list of ChannelStatus objects (code, label, enabled, configured, sandbox).
     */
    @GetMapping("/channels")
    public Result<Map<String, Object>> getChannels() {
        List<PaymentRouter.ChannelInfo> registered = paymentRouter.getChannels();
        Map<String, Object> configMap = buildConfigMap();

        List<ChannelStatus> channels = new ArrayList<>();
        for (PaymentRouter.ChannelInfo info : registered) {
            boolean configured = (boolean) configMap.getOrDefault(info.code() + "_configured", true);
            boolean enabled = (boolean) configMap.getOrDefault(info.code() + "_enabled", true);
            Boolean sandbox = (Boolean) configMap.get(info.code() + "_sandbox");
            channels.add(new ChannelStatus(info.code(), info.label(), enabled, configured, sandbox));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("channels", channels);

        log.debug("Payment channels queried: {} channels returned", channels.size());
        return Result.ok(data);
    }

    /**
     * Build a lookup map of configuration status for each known channel.
     * ALIPAY and WECHAT read from application properties (app-id and enabled flags).
     * SIMULATED and MOCK are always enabled and configured.
     * <p>
     * Sandbox detection:
     * <ul>
     *   <li>Alipay: sandbox if gateway URL contains "sandbox"</li>
     *   <li>WeChat: sandbox if {@code payment.wechat.sandbox} is true</li>
     *   <li>SIMULATED / MOCK: not applicable (sandbox=null, shown as "-" in UI)</li>
     * </ul>
     */
    private Map<String, Object> buildConfigMap() {
        Map<String, Object> map = new LinkedHashMap<>();

        // ALIPAY — requires app-id and enabled flag
        map.put("ALIPAY_enabled", alipayEnabled);
        map.put("ALIPAY_configured", alipayAppId != null && !alipayAppId.isBlank());
        map.put("ALIPAY_sandbox", alipayGatewayUrl != null && alipayGatewayUrl.contains("sandbox"));

        // WECHAT — requires app-id and enabled flag
        map.put("WECHAT_enabled", wechatEnabled);
        map.put("WECHAT_configured", wechatAppId != null && !wechatAppId.isBlank());
        map.put("WECHAT_sandbox", wechatSandbox);

        // SIMULATED — always active in development
        map.put("SIMULATED_enabled", true);
        map.put("SIMULATED_configured", true);

        // MOCK — always active as fallback
        map.put("MOCK_enabled", true);
        map.put("MOCK_configured", true);

        return map;
    }

    /**
     * DTO representing a single payment channel's status.
     * {@code sandbox} is null for channels that don't have sandbox/production distinction
     * (SIMULATED, MOCK), true for sandbox/test mode, false for production.
     */
    public record ChannelStatus(String code, String label, boolean enabled, boolean configured, Boolean sandbox) {
    }
}