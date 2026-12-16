package com.flight.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Shared CORS configuration loaded in all Spring profiles.
 *
 * <p>This provides defense-in-depth for direct backend access even though the
 * API gateway already handles CORS. Allowed origins are read from
 * {@code flight.cors.allowed-origins} so production deployments must explicitly
 * whitelist their frontend domains.</p>
 */
@Configuration
public class CorsConfig {

    /** CORS 预检结果缓存秒数。 */
    private static final long CORS_MAX_AGE_SECONDS = 3600L;

    /**
     * 允许的浏览器源，逗号分隔。
     *
     * <p>必须同时包含 {@code localhost} 与 {@code 127.0.0.1}（以及 IPv6 环回 {@code [::1]}）：
     * 浏览器把这两者视为**不同的源**，只登记 localhost 时，用户从 {@code http://127.0.0.1:3000}
     * 打开站点后所有非简单请求（登录、下单、支付、refresh）都会被 CORS 拒绝，而 GET 因不触发
     * 预检仍正常，故障表现极具迷惑性。</p>
     *
     * <p>默认值与网关 application.yml / ai-server config.py / .env.example 对齐；勿再加回 :5173。</p>
     */
    @Value("${flight.cors.allowed-origins:http://localhost,http://localhost:3000,"
            + "http://127.0.0.1,http://127.0.0.1:3000,http://[::1],http://[::1]:3000}")
    private String allowedOrigins;

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        configuration.setAllowedOrigins(origins);

        // Methods and headers are fixed per project contract.
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        configuration.setAllowedHeaders(Arrays.asList(
                "Authorization", "Content-Type", "X-Requested-With",
                "X-Signature", "X-Timestamp", "X-Nonce", "X-XSRF-TOKEN", "X-Device-Id"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(CORS_MAX_AGE_SECONDS);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
