package com.flight.gateway.config;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

import java.util.Objects;

@Configuration
public class RateLimitConfig {

    @Bean
    public KeyResolver userKeyResolver() {
        return exchange -> {
            String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");
            if (userId != null && !userId.isEmpty() && !"anonymous".equals(userId)) {
                return Mono.just(userId);
            }
            // F-09 修复：原实现取 X-Forwarded-For 的【首段】，而首段是客户端可任意伪造的值
            // （nginx 使用 $proxy_add_x_forwarded_for，把真实 remote_addr 追加在最后）。
            // 后果：攻击者每换一个 XFF 就能换取一个全新的限流令牌桶，
            // per-IP 限流（含 F-02 用于遏制连接池耗尽的 5/5 限流）可被轻易绕过。
            //
            // 现改为与后端 RiskControlService.getClientIp 完全一致：从右往左取第一个非空段，
            // 即「受信代理追加的那一跳」，忽略客户端伪造的前缀。
            String forwardedFor = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                String[] parts = forwardedFor.split(",");
                for (int i = parts.length - 1; i >= 0; i--) {
                    String seg = parts[i].trim();
                    if (!seg.isEmpty() && !"unknown".equalsIgnoreCase(seg)) {
                        return Mono.just(seg);
                    }
                }
            }
            String realIp = exchange.getRequest().getHeaders().getFirst("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return Mono.just(realIp.trim());
            }
            String ip = exchange.getRequest().getRemoteAddress() != null
                    ? exchange.getRequest().getRemoteAddress().getAddress().getHostAddress()
                    : "unknown";
            return Mono.just(ip);
        };
    }
}