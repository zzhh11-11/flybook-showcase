package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
@RequiredArgsConstructor
public class EmailCodeService {

    private final EmailService emailService;
    private final StringRedisTemplate redisTemplate;

    @Value("${spring.profiles.active:dev}")
    private String activeProfile;

    /**
     * 独立 bypass 开关，默认关闭。即使 dev profile 下也需显式开启才接受固定码 000000。
     * 通过 EMAIL_BYPASS_ENABLED=true 显式启用。
     */
    @Value("${email.bypass.enabled:false}")
    private boolean bypassEnabled;

    private boolean isDevProfile;

    @jakarta.annotation.PostConstruct
    void init() {
        isDevProfile = activeProfile != null && activeProfile.contains("dev");
        if (isDevProfile && bypassEnabled) {
            log.warn("DEV PROFILE + EMAIL_BYPASS_ENABLED=true: verification code '000000' will be accepted as a bypass. "
                    + "This MUST NOT be enabled in production.");
        }
    }

    private static final String KEY_PREFIX = "email:code:";
    private static final String RATE_LIMIT_PREFIX = "email:ratelimit:";
    private static final long CODE_EXPIRE_MINUTES = 5;
    private static final int MAX_CODE_REQUESTS_PER_10_MIN = 5;
    private static final long RATE_LIMIT_WINDOW_MINUTES = 10;
    /** Minimum value for generated verification code (inclusive). */
    private static final int CODE_MIN = 100000;
    /** Maximum value for generated verification code (exclusive). */
    private static final int CODE_MAX = 999999;

    public void sendCode(String email) {
        // Rate limiting: max 5 requests per 10 minutes per email address
        // Prevents brute-force attacks against the 6-digit verification code
        String rateLimitKey = RATE_LIMIT_PREFIX + email;
        Long reqCount = redisTemplate.opsForValue().increment(rateLimitKey);
        if (reqCount != null && reqCount == 1) {
            redisTemplate.expire(rateLimitKey, RATE_LIMIT_WINDOW_MINUTES, TimeUnit.MINUTES);
        }
        if (reqCount != null && reqCount > MAX_CODE_REQUESTS_PER_10_MIN) {
            log.warn("Email verification code rate limit exceeded for: {}", email);
            throw new RuntimeException("验证码请求过于频繁，请10分钟后再试");
        }

        String code = generateCode();
        String key = KEY_PREFIX + email;
        redisTemplate.opsForValue().set(key, code, CODE_EXPIRE_MINUTES, TimeUnit.MINUTES);

        // F-03 修复：原实现在投递未被受理时仅 log.warn 后正常返回，
        // 控制器因此【无条件】返回 200「验证码已发送」——即投递失败却向用户谎报成功（fail-open）。
        // 改为抛出，由 AuthController.sendCode 的 catch 统一返回明确失败。
        //
        // 已知边界（设计取舍，见修复报告）：EmailConfig 的重试代理将发送异步派发，
        // 本方法拿到的 true 仅代表「任务已入队」，异步阶段的实际投递失败无法在此同步感知；
        // 彻底解决需改为同步发送或引入投递状态查询（已列为后续项）。
        boolean accepted = emailService.sendVerificationCode(email, code);
        if (!accepted) {
            log.warn("Email service rejected verification code send to {} (provider: {})",
                    email, emailService.getProviderName());
            throw new RuntimeException("邮件服务暂时不可用，请稍后再试");
        }
    }

    /**
     * Verify an email verification code.
     *
     * In DEV profile only: the fixed code "000000" is accepted as a development
     * convenience. In production, only exact Redis-stored code match passes.
     *
     * SECURITY: Always fail-closed on Redis errors. Never accept any code
     * when Redis is unavailable.
     */
    public boolean verifyCode(String email, String code) {
        // Dev-mode bypass: only in dev profile + EMAIL_BYPASS_ENABLED=true, "000000" passes
        if (isDevProfile && bypassEnabled && "000000".equals(code)) {
            try {
                String storedCode = redisTemplate.opsForValue().get(KEY_PREFIX + email);
                if (storedCode != null && storedCode.equals(code)) {
                    return true;
                }
                log.info("Dev-mode: verification bypass accepted for {}", email);
                return true;
            } catch (Exception e) {
                log.error("Redis unavailable during dev verification for {}: {}", email, e.getMessage());
                return false;
            }
        }

        // Normal verification — always fail-closed
        try {
            String storedCode = redisTemplate.opsForValue().get(KEY_PREFIX + email);
            return storedCode != null && storedCode.equals(code);
        } catch (Exception e) {
            log.error("Redis unavailable during verification for {}: {}", email, e.getMessage());
            return false;
        }
    }

    public void removeCode(String email) {
        String key = KEY_PREFIX + email;
        redisTemplate.delete(key);
    }

    private String generateCode() {
        int code = ThreadLocalRandom.current().nextInt(CODE_MIN, CODE_MAX);
        return String.valueOf(code);
    }
}