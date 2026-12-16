package com.flight.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 短信验证码服务。
 *
 * <p>职责：
 * <ul>
 *   <li>校验手机号格式</li>
 *   <li>三层频控（1 分钟 / 1 小时 / 1 天）</li>
 *   <li>生成并存储 6 位数字验证码到 Redis</li>
 *   <li>调用 {@link SmsService} 发送短信</li>
 *   <li>校验与消费验证码</li>
 * </ul>
 *
 * <p>安全策略：
 * <ul>
 *   <li>Redis 异常时 fail-closed（校验一律返回 false）</li>
 *   <li>dev 环境接受固定码 000000 作为 bypass（生产环境严禁启用）</li>
 *   <li>verifyCode 不消费验证码，登录/注册成功后需调用 {@link #removeCode}</li>
 * </ul>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SmsCodeService {

    private final SmsService smsService;
    private final StringRedisTemplate redisTemplate;

    @Value("${spring.profiles.active:prod}")
    private String activeProfile;

    @Value("${risk.sms.fail-lock.minutes:5}")
    private long failLockMinutes;

    @Value("${risk.sms.fail-lock.max-attempts:5}")
    private int failLockMaxAttempts;

    @Value("${risk.sms.fail-lock.lock-minutes:15}")
    private long failLockLockMinutes;

    /**
     * 独立 bypass 开关，默认关闭。即使 dev profile 下也需显式开启才接受固定码 000000。
     * 通过 SMS_BYPASS_ENABLED=true 显式启用。
     */
    @Value("${sms.bypass.enabled:false}")
    private boolean bypassEnabled;

    private boolean isDevProfile;

    @jakarta.annotation.PostConstruct
    void init() {
        isDevProfile = activeProfile != null && activeProfile.contains("dev");
        if (isDevProfile && bypassEnabled) {
            log.warn("DEV PROFILE + SMS_BYPASS_ENABLED=true: 短信验证码 '000000' 将被接受为 bypass。"
                    + "生产环境严禁启用该配置。");
        }
    }

    // ==================== 常量 ====================

    /** 验证码 Redis key 前缀：sms:code:{phone} */
    private static final String CODE_PREFIX = "sms:code:";
    /** 1 分钟频控 key 前缀：sms:ratelimit:min:{phone} */
    private static final String RATELIMIT_MIN_PREFIX = "sms:ratelimit:min:";
    /** 1 小时频控 key 前缀：sms:ratelimit:hour:{phone} */
    private static final String RATELIMIT_HOUR_PREFIX = "sms:ratelimit:hour:";
    /** 1 天频控 key 前缀：sms:ratelimit:day:{phone} */
    private static final String RATELIMIT_DAY_PREFIX = "sms:ratelimit:day:";

    /** 短信验证码错误计数 key 前缀：sms:fail:{phone} */
    private static final String FAIL_PREFIX = "sms:fail:";
    /** 短信验证码锁定 key 前缀：sms:lock:{phone} */
    private static final String LOCK_PREFIX = "sms:lock:";

    /** 验证码有效期（分钟） */
    private static final long CODE_EXPIRE_MINUTES = 5;

    /** 1 分钟频控阈值：1 分钟内最多发送 1 次 */
    private static final int RATELIMIT_MIN_THRESHOLD = 1;
    /** 1 小时频控阈值：1 小时内最多发送 5 次 */
    private static final int RATELIMIT_HOUR_THRESHOLD = 5;
    /** 1 天频控阈值：1 天内最多发送 10 次 */
    private static final int RATELIMIT_DAY_THRESHOLD = 10;

    /** 1 分钟频控窗口（秒） */
    private static final long RATELIMIT_MIN_TTL_SECONDS = 60L;
    /** 1 小时频控窗口（秒） */
    private static final long RATELIMIT_HOUR_TTL_SECONDS = 3600L;
    /** 1 天频控窗口（秒） */
    private static final long RATELIMIT_DAY_TTL_SECONDS = 86400L;

    /** 手机号正则：国内手机号 1[3-9] 开头 + 9 位数字 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    /** 验证码最小值（含），保证 6 位数字 */
    private static final int CODE_MIN = 100000;
    /** 验证码最大值（不含） */
    private static final int CODE_MAX = 1000000;

    // ==================== 公开方法 ====================

    /**
     * 发送短信验证码。
     *
     * <p>流程：
     * <ol>
     *   <li>校验手机号格式，非法直接返回 false</li>
     *   <li>三层频控（1 分钟 / 1 小时 / 1 天），超限则回滚计数并返回 false</li>
     *   <li>生成 6 位数字验证码，存入 Redis（key=sms:code:{phone}, TTL=5min）</li>
     *   <li>调用 {@link SmsService#send} 发送</li>
     * </ol>
     *
     * <p>失败返回 false（不抛异常），调用方根据返回值决定 {@code Result.fail}。
     *
     * @param phone 目标手机号
     * @return true 表示短信已被服务商接受；false 表示发送失败（格式非法/频控命中/服务商拒绝）
     */
    public boolean sendCode(String phone) {
        if (!isValidPhone(phone)) {
            log.warn("短信验证码发送失败：手机号格式非法 phone={}", phone);
            return false;
        }

        // 三层频控：依次 INCR，超限则回滚已增计数
        String minKey = RATELIMIT_MIN_PREFIX + phone;
        String hourKey = RATELIMIT_HOUR_PREFIX + phone;
        String dayKey = RATELIMIT_DAY_PREFIX + phone;

        // 1 分钟频控
        Long minCount = redisTemplate.opsForValue().increment(minKey);
        if (minCount != null && minCount == 1) {
            redisTemplate.expire(minKey, RATELIMIT_MIN_TTL_SECONDS, TimeUnit.SECONDS);
        }
        if (minCount != null && minCount > RATELIMIT_MIN_THRESHOLD) {
            redisTemplate.opsForValue().decrement(minKey);
            log.warn("短信验证码频控命中（1分钟）phone={} count={}", phone, minCount);
            return false;
        }

        // 1 小时频控
        Long hourCount = redisTemplate.opsForValue().increment(hourKey);
        if (hourCount != null && hourCount == 1) {
            redisTemplate.expire(hourKey, RATELIMIT_HOUR_TTL_SECONDS, TimeUnit.SECONDS);
        }
        if (hourCount != null && hourCount > RATELIMIT_HOUR_THRESHOLD) {
            redisTemplate.opsForValue().decrement(hourKey);
            redisTemplate.opsForValue().decrement(minKey);
            log.warn("短信验证码频控命中（1小时）phone={} count={}", phone, hourCount);
            return false;
        }

        // 1 天频控
        Long dayCount = redisTemplate.opsForValue().increment(dayKey);
        if (dayCount != null && dayCount == 1) {
            redisTemplate.expire(dayKey, RATELIMIT_DAY_TTL_SECONDS, TimeUnit.SECONDS);
        }
        if (dayCount != null && dayCount > RATELIMIT_DAY_THRESHOLD) {
            redisTemplate.opsForValue().decrement(dayKey);
            redisTemplate.opsForValue().decrement(hourKey);
            redisTemplate.opsForValue().decrement(minKey);
            log.warn("短信验证码频控命中（1天）phone={} count={}", phone, dayCount);
            return false;
        }

        // 生成并存储验证码
        String code = generateCode();
        redisTemplate.opsForValue().set(CODE_PREFIX + phone, code,
                CODE_EXPIRE_MINUTES, TimeUnit.MINUTES);

        // 调用短信服务发送
        boolean accepted = smsService.send(phone, code);
        if (!accepted) {
            log.warn("短信服务商拒绝发送 phone={} provider={}",
                    phone, smsService.getProviderName());
            return false;
        }
        log.info("短信验证码已发送 phone={} provider={}",
                phone, smsService.getProviderName());
        return true;
    }

    /**
     * 校验验证码。
     *
     * <p>规则：
     * <ul>
     *   <li>dev 环境接受固定码 000000（日志 WARN 告警）</li>
     *   <li>正常环境从 Redis 读取 sms:code:{phone} 比对</li>
     *   <li>Redis 异常时 fail-closed 返回 false</li>
     *   <li>本方法不消费验证码，仅校验；登录/注册成功后需调用 {@link #removeCode}</li>
     * </ul>
     *
     * @param phone 手机号
     * @param code  待校验的验证码
     * @return true 表示校验通过；false 表示校验失败
     */
    public boolean verifyCode(String phone, String code) {
        if (!isValidPhone(phone)) {
            log.warn("短信验证码校验失败：手机号格式非法 phone={}", phone);
            recordFailedAttempt(phone);
            return false;
        }
        if (code == null || code.isEmpty()) {
            log.warn("短信验证码校验失败：code 为空 phone={}", phone);
            recordFailedAttempt(phone);
            return false;
        }

        // dev 模式 bypass：固定码 000000 直接通过（需 SMS_BYPASS_ENABLED=true 显式开启）
        if (isDevProfile && bypassEnabled && "000000".equals(code)) {
            log.warn("DEV-ONLY bypass activated for phone={}", phone);
            clearFailedAttempts(phone);
            return true;
        }

        // 正常模式：从 Redis 读取并比对，异常时 fail-closed
        try {
            String storedCode = redisTemplate.opsForValue().get(CODE_PREFIX + phone);
            if (storedCode == null) {
                log.warn("短信验证码校验失败：验证码已过期或不存在 phone={}", phone);
                recordFailedAttempt(phone);
                return false;
            }
            boolean matched = storedCode.equals(code);
            if (!matched) {
                log.warn("短信验证码校验失败：验证码不匹配 phone={}", phone);
                recordFailedAttempt(phone);
            } else {
                clearFailedAttempts(phone);
            }
            return matched;
        } catch (Exception e) {
            log.error("Redis 异常，短信验证码校验 fail-closed phone={} err={}",
                    phone, e.getMessage());
            recordFailedAttempt(phone);
            return false;
        }
    }

    /**
     * 消费验证码（删除 Redis key）。
     *
     * <p>用于登录或注册成功后防止重放。
     *
     * @param phone 手机号
     */
    public void removeCode(String phone) {
        redisTemplate.delete(CODE_PREFIX + phone);
    }

    /**
     * 检查手机号是否处于短信验证码错误锁定状态。
     *
     * <p>Redis 异常时 fail-closed 返回 false。
     *
     * @param phone 手机号
     * @return true 表示已锁定；false 表示未锁定或校验异常
     */
    public boolean isLocked(String phone) {
        if (!isValidPhone(phone)) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(LOCK_PREFIX + phone));
        } catch (Exception e) {
            log.error("Redis 异常，isLocked fail-closed phone={} err={}",
                    phone, e.getMessage());
            return false;
        }
    }

    /**
     * 记录一次短信验证码校验失败。
     *
     * <p>对 {@code sms:fail:{phone}} 计数，首次设置 5 分钟过期；
     * 当计数达到阈值时设置 {@code sms:lock:{phone}} 15 分钟过期，并清空错误计数。
     *
     * <p>Redis 异常时静默忽略，不抛异常。</p>
     *
     * @param phone 手机号
     */
    public void recordFailedAttempt(String phone) {
        if (!isValidPhone(phone)) {
            return;
        }
        try {
            String failKey = FAIL_PREFIX + phone;
            Long count = redisTemplate.opsForValue().increment(failKey);
            if (count != null && count == 1L) {
                redisTemplate.expire(failKey, failLockMinutes, TimeUnit.MINUTES);
            }
            if (count != null && count >= failLockMaxAttempts) {
                String lockKey = LOCK_PREFIX + phone;
                redisTemplate.opsForValue().set(lockKey, "1", failLockLockMinutes, TimeUnit.MINUTES);
                redisTemplate.delete(failKey);
            }
        } catch (Exception e) {
            log.error("Redis 异常，recordFailedAttempt 忽略 phone={} err={}",
                    phone, e.getMessage());
        }
    }

    /**
     * 清除指定手机号的错误计数与锁定状态。
     *
     * <p>Redis 异常时静默忽略，不抛异常。</p>
     *
     * @param phone 手机号
     */
    public void clearFailedAttempts(String phone) {
        if (!isValidPhone(phone)) {
            return;
        }
        try {
            redisTemplate.delete(FAIL_PREFIX + phone);
            redisTemplate.delete(LOCK_PREFIX + phone);
        } catch (Exception e) {
            log.error("Redis 异常，clearFailedAttempts 忽略 phone={} err={}",
                    phone, e.getMessage());
        }
    }

    // ==================== 私有方法 ====================

    private boolean isValidPhone(String phone) {
        return phone != null && PHONE_PATTERN.matcher(phone).matches();
    }

    private String generateCode() {
        int code = ThreadLocalRandom.current().nextInt(CODE_MIN, CODE_MAX);
        return String.valueOf(code);
    }
}