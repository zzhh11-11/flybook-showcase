package com.flight.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Collections;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate redisTemplate;

    @Value("${ratelimit.enabled:true}")
    private boolean enabled;

    @Value("${ratelimit.capacity:100}")
    private int capacity;

    @Value("${ratelimit.refill-interval-seconds:60}")
    private int refillIntervalSeconds;

    @Value("${ratelimit.ai.capacity:10}")
    private int aiCapacity;

    @Value("${ratelimit.ai.refill-interval-seconds:60}")
    private int aiRefillIntervalSeconds;

    private static final String KEY_PREFIX = "ratelimit:";
    private static final String AI_KEY_PREFIX = "ratelimit:ai:";
    private static final int HTTP_TOO_MANY_REQUESTS = 429;

    /**
     * Atomic INCR + EXPIRE via Lua script (BUG-006 fix).
     *
     * <p>The previous implementation used two separate Redis commands
     * (increment + expire), which created a race window: if the process
     * crashed or the expire call failed between them, the counter key
     * would persist with TTL=-1 (never expire), causing permanent rate
     * limiting. Lua scripts execute as a single atomic operation in Redis,
     * eliminating the race.</p>
     */
    private static final String RATE_LIMIT_LUA =
            "local current = redis.call('INCR', KEYS[1]) "
            + "if current == 1 then "
            + "  redis.call('EXPIRE', KEYS[1], ARGV[1]) "
            + "end "
            + "return current";

    private static final RedisScript<Long> RATE_LIMIT_SCRIPT =
            new DefaultRedisScript<>(RATE_LIMIT_LUA, Long.class);

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!enabled) {
            return true;
        }

        String requestUri = request.getRequestURI();
        boolean isAiEndpoint = isAiEndpoint(requestUri);

        String keyPrefix = isAiEndpoint ? AI_KEY_PREFIX : KEY_PREFIX;
        int cap = isAiEndpoint ? aiCapacity : capacity;
        int refillSeconds = isAiEndpoint ? aiRefillIntervalSeconds : refillIntervalSeconds;

        // Determine client key: use user ID if authenticated, otherwise IP
        String clientKey = getClientKey(request);
        String rateLimitKey = keyPrefix + clientKey;

        // Atomic sliding window: INCR + EXPIRE in a single Lua script (BUG-006 fix)
        Long count = redisTemplate.execute(
                RATE_LIMIT_SCRIPT,
                Collections.singletonList(rateLimitKey),
                String.valueOf(refillSeconds));

        if (count != null && count > cap) {
            log.warn("Rate limit exceeded for client: {}, path: {}", clientKey, requestUri);
            response.setStatus(HTTP_TOO_MANY_REQUESTS);
            response.setContentType("application/json;charset=UTF-8");
            if (isAiEndpoint) {
                response.getWriter().write("{\"code\":429,\"message\":\"AI 请求过于频繁，请稍后重试\"}");
            } else {
                response.getWriter().write("{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\",\"data\":null}");
            }
            return false;
        }

        return true;
    }

    /**
     * Check if the request URI targets an AI endpoint that consumes paid LLM tokens.
     */
    private boolean isAiEndpoint(String requestUri) {
        return "/api/chat".equals(requestUri)
                || requestUri.startsWith("/api/recommend/")
                || requestUri.startsWith("/api/weather/");
    }

    private String getClientKey(HttpServletRequest request) {
        // Try authenticated user first
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Long userId) {
            return "user:" + userId;
        }
        // Fallback to IP
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isBlank()) {
            ip = request.getRemoteAddr();
        }
        return "ip:" + ip;
    }
}