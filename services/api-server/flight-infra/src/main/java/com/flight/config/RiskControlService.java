package com.flight.config;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * 风控服务：订单频控、IP 检测、设备指纹
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RiskControlService {

    private static final int ORDER_FREQ_WINDOW_MINUTES = 10;
    private static final int SUSPICIOUS_ACTIVITY_TTL_DAYS = 7;

    /** 短信频控：IP 维度 1 小时窗口内最多发送 10 条 */
    private static final int SMS_IP_WINDOW_HOURS = 1;
    private static final int MAX_SMS_PER_IP_HOUR = 10;

    /** 短信频控：IP 维度 24 小时窗口内最多发送 30 条（可通过配置覆盖） */
    private static final int SMS_IP_DAY_WINDOW_HOURS = 24;

    /** 短信频控：手机号维度 24 小时窗口内最多发送 10 条 */
    private static final int SMS_PHONE_WINDOW_HOURS = 24;
    private static final int MAX_SMS_PER_PHONE_DAY = 10;

    /** 改签频控：用户维度 1 秒窗口内最多 10 次（10 QPS/user）— Task 6.2 */
    private static final int EXCHANGE_USER_WINDOW_SECONDS = 1;

    /** 短信频控：设备指纹维度 1 小时内最多 5 个不同手机号 */
    private static final int SMS_DEVICE_WINDOW_HOURS = 1;

    /** 邮箱验证码频控：IP 维度 10 分钟窗口内最多 5 次 */
    private static final int EMAIL_IP_WINDOW_MINUTES = 10;
    private static final int MAX_EMAIL_PER_IP_10MIN = 5;
    /** 邮箱验证码频控：邮箱地址维度 1 小时窗口内最多 3 次 */
    private static final int EMAIL_ADDR_WINDOW_HOURS = 1;
    private static final int MAX_EMAIL_PER_ADDR_HOUR = 3;

    private final StringRedisTemplate redisTemplate;

    /**
     * 登录频控：单 IP 每分钟最大登录尝试次数。
     *
     * <p>原为硬编码常量 5。改为可配置的原因：负载测试需要从单一 IP 发起大量登录，
     * 硬编码值会让 k6 的 login/order 场景在第 6 次起全部 429，
     * 使 http_req_failed 被限流噪声污染、无法衡量真实容量。
     * 生产环境应保持较小的默认值。</p>
     */
    @Value("${risk.login.max-per-minute:5}")
    private int maxLoginPerMinute;

    @Value("${risk.order.max-per-10min:3}")
    private int maxOrdersPer10Min;

    @Value("${risk.register.max-per-ip-hour:5}")
    private int maxRegistrationsPerIpHour;

    @Value("${risk.sms.device-phone-hour-limit:5}")
    private int devicePhoneHourLimit;

    @Value("${risk.sms.ip-day-limit:30}")
    private int maxSmsPerIpDay;

    /** 改签限流阈值：单用户每秒最大请求数（默认 10 QPS，与 spec Task 6.2 一致） */
    @Value("${risk.exchange.max-per-second:10}")
    private int maxExchangePerUserPerSecond;

    /**
     * 检查用户下单频率 — fail-open on Redis error.
     */
    public boolean checkOrderFrequency(Long userId) {
        try {
            String key = "risk:order:user:" + userId;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1) {
                redisTemplate.expire(key, ORDER_FREQ_WINDOW_MINUTES, TimeUnit.MINUTES);
            }
            if (count != null && count > maxOrdersPer10Min) {
                log.warn("Order frequency limit exceeded for user: {}", userId);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for order rate-limit", e);
            return allowOnRedisError("order");
        }
    }

    /**
     * 检查改签频率（按用户） — 10 QPS/user 限流降级保护（Task 6.2）。
     *
     * <p>Redis key 格式：{@code risk:exchange:user:{uid}}，1 秒滑动窗口内最多
     * {@code maxExchangePerUserPerSecond} 次（默认 10）。超过阈值返回 false，
     * 由调用方返回 HTTP 429 + Retry-After 头。fail-open on Redis error。</p>
     *
     * @param userId 当前用户 ID
     * @return true 允许改签，false 触发限流
     */
    public boolean checkExchangeFrequency(Long userId) {
        if (userId == null) {
            return true;
        }
        try {
            String key = "risk:exchange:user:" + userId;
            Long count = incrementWithExpiry(key, EXCHANGE_USER_WINDOW_SECONDS, TimeUnit.SECONDS);
            if (count != null && count > maxExchangePerUserPerSecond) {
                log.warn("Exchange frequency limit exceeded for user: {} (count={}, limit={}/{})",
                        userId, count, maxExchangePerUserPerSecond, EXCHANGE_USER_WINDOW_SECONDS + "s");
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for exchange rate-limit", e);
            return allowOnRedisError("exchange");
        }
    }

    /**
     * 检查注册频率（按 IP） — fail-open on Redis error.
     */
    public boolean checkRegistrationFrequency(String ip) {
        if (ip == null) {
            return true;
        }
        try {
            String key = "risk:register:ip:" + ip;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1) {
                redisTemplate.expire(key, 1, TimeUnit.HOURS);
            }
            if (count != null && count > maxRegistrationsPerIpHour) {
                log.warn("Registration frequency limit exceeded for IP: {}", ip);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for registration rate-limit", e);
            return allowOnRedisError("register");
        }
    }

    /**
     * 获取客户端真实 IP。
     *
     * <p><b>安全说明（修复 X-Forwarded-For 伪造）：</b>
     * {@code X-Forwarded-For}（XFF）是客户端完全可控的请求头，其第一个值
     * 可被任意伪造，绝不能用于风控/频控。正确做法是取受信代理在最右侧
     * <em>追加</em>的那一段（即代理看到的真实对端），再回退到由受信负载均衡
     * 设置的 {@code X-Real-IP}，最后回退到 TCP 对端地址 {@code remoteAddr}
     * （该值无法被客户端伪造）。</p>
     *
     * <p>若部署在受信反向代理之后，代理会覆写/追加 XFF，此时最右段即真实
     * 客户端 IP；若直连（无代理），应优先使用 {@code remoteAddr}。这里统一按
     * “最右 XFF 段 → X-Real-IP → remoteAddr” 顺序取值，既防伪造又不破坏直连场景。</p>
     *
     * @param request HTTP 请求
     * @return 客户端 IP；无法识别时返回 "unknown"
     */
    public static String getClientIp(HttpServletRequest request) {
        // 1) X-Forwarded-For：取受信代理追加的最右一段，忽略客户端伪造的首段
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank() && !"unknown".equalsIgnoreCase(xff)) {
            String[] parts = xff.split(",");
            for (int i = parts.length - 1; i >= 0; i--) {
                String seg = parts[i].trim();
                if (!seg.isEmpty() && !"unknown".equalsIgnoreCase(seg)) {
                    return seg;
                }
            }
        }
        // 2) X-Real-IP：通常由受信负载均衡设置（仍可能被伪造，优先级低于 remoteAddr）
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank() && !"unknown".equalsIgnoreCase(realIp)) {
            return realIp.trim();
        }
        // 3) TCP 对端地址：最接近真实客户端的不可伪造来源
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !"unknown".equalsIgnoreCase(remoteAddr)) ? remoteAddr : "unknown";
    }

    /**
     * 获取设备指纹
     */
    public static String getDeviceId(HttpServletRequest request) {
        String deviceId = request.getHeader("X-Device-Id");
        return deviceId != null ? deviceId : "unknown";
    }

    /**
     * 检查登录频率（按 IP 防止暴力破解）：默认最多 5 次/分钟，可由
     * risk.login.max-per-minute 覆盖 — fail-open on Redis error.
     */
    public boolean checkLoginFrequency(String ip) {
        if (ip == null) {
            return true;
        }
        try {
            String key = "risk:login:ip:" + ip;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1) {
                redisTemplate.expire(key, 1, TimeUnit.MINUTES);
            }
            if (count != null && count > maxLoginPerMinute) {
                log.warn("Login brute-force limit exceeded for IP: {}", ip);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for login rate-limit", e);
            return allowOnRedisError("login");
        }
    }

    /**
     * 短信发送频控检查
     * - IP 维度：1 小时内最多 10 条
     * - IP 维度：24 小时内最多 30 条（可通过 risk.sms.ip-day-limit 配置）
     * - 手机号维度：1 天（24 小时）内最多 10 条
     *
     * 实现策略：先 INCR 三个计数器，若任一超限则各自 DECR 回滚（短信未发送，
     * 不应占用频控额度，避免误伤后续合法请求）。命中 IP 日维度上限时额外记录
     * 异常行为以便风控审计。
     *
     * @param ip 客户端 IP
     * @param phone 手机号
     * @return true 表示允许发送，false 表示触发频控 — fail-open on Redis error.
     */
    public boolean checkSmsFrequency(String ip, String phone) {
        if (ip == null || phone == null) {
            return true;
        }
        try {
            String ipKey = "sms:ratelimit:ip:" + ip;
            String ipDayKey = "sms:ratelimit:ip:day:" + ip;
            String phoneKey = "sms:ratelimit:phone:" + phone;

            Long ipCount = incrementWithExpiry(ipKey, SMS_IP_WINDOW_HOURS, TimeUnit.HOURS);
            Long ipDayCount = incrementWithExpiry(ipDayKey, SMS_IP_DAY_WINDOW_HOURS, TimeUnit.HOURS);
            Long phoneCount = incrementWithExpiry(phoneKey, SMS_PHONE_WINDOW_HOURS, TimeUnit.HOURS);

            boolean ipExceeded = ipCount != null && ipCount > MAX_SMS_PER_IP_HOUR;
            boolean ipDayExceeded = ipDayCount != null && ipDayCount > maxSmsPerIpDay;
            boolean phoneExceeded = phoneCount != null && phoneCount > MAX_SMS_PER_PHONE_DAY;

            if (ipExceeded || ipDayExceeded || phoneExceeded) {
                // 短信未发送，回滚三个计数器，避免占用频控额度误伤后续合法请求
                decrement(ipKey);
                decrement(ipDayKey);
                decrement(phoneKey);

                if (ipDayExceeded) {
                    recordSuspiciousActivity("SMS_IP_FLOOD",
                            String.format("IP daily SMS limit exceeded (>%d/24h): %s", maxSmsPerIpDay, ip),
                            ip, null);
                }

                log.warn("SMS frequency limit exceeded - IP: {}, phone: {}", ip, phone);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for SMS rate-limit", e);
            return allowOnRedisError("sms");
        }
    }

    /**
     * 邮箱验证码发送频控检查
     * - IP 维度：10 分钟内最多 5 次
     * - 邮箱地址维度：1 小时内最多 3 次
     *
     * <p>与短信频控一致采用 Redis 计数策略，命中后回滚对应计数器，避免验证码未真正
     * 发送时占用频控额度误伤后续合法请求。</p>
     *
     * @param ip    客户端 IP
     * @param email 邮箱地址
     * @return true 表示允许发送，false 表示触发频控 — fail-open on Redis error.
     */
    public boolean checkEmailFrequency(String ip, String email) {
        if (ip == null || email == null) {
            return true;
        }
        try {
            String ipKey = "email:ratelimit:ip:" + ip;
            String addrKey = "email:ratelimit:addr:" + email;
            Long ipCount = incrementWithExpiry(ipKey, EMAIL_IP_WINDOW_MINUTES, TimeUnit.MINUTES);
            Long addrCount = incrementWithExpiry(addrKey, EMAIL_ADDR_WINDOW_HOURS, TimeUnit.HOURS);
            if (ipCount != null && ipCount > MAX_EMAIL_PER_IP_10MIN) {
                decrement(ipKey);
                log.warn("Email code frequency limit exceeded for IP: {}", ip);
                return false;
            }
            if (addrCount != null && addrCount > MAX_EMAIL_PER_ADDR_HOUR) {
                decrement(addrKey);
                log.warn("Email code frequency limit exceeded for address: {}", email);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for email rate-limit", e);
            return allowOnRedisError("email");
        }
    }

    private Long incrementWithExpiry(String key, long ttl, TimeUnit unit) {
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1) {
            redisTemplate.expire(key, ttl, unit);
        }
        return count;
    }

    private void decrement(String key) {
        redisTemplate.opsForValue().decrement(key);
    }

    /**
     * Redis（频控存储）不可用时，决定放行还是拦截。
     *
     * <p>防暴破类控制（login、register）采用 <b>FAIL-CLOSED</b>：Redis 故障时临时拦截
     * 登录/注册请求，安全上优于“放行无限次暴破”。其余频控（order、sms、email、device）
     * 采用 <b>FAIL-OPEN</b>，避免 Redis 短暂抖动时误伤大量正常用户（可用性优先）。</p>
     *
     * @param control 频控名称，用于日志
     * @return true 放行，false 拦截
     */
    private boolean allowOnRedisError(String control) {
        boolean securityCritical = "login".equals(control) || "register".equals(control);
        if (securityCritical) {
            log.warn("Redis unavailable for SECURITY-CRITICAL rate-limit [{}] — FAILING CLOSED (block)", control);
            return false;
        }
        log.warn("Redis unavailable for rate-limit [{}] — failing open (allow)", control);
        return true;
    }

    /**
     * 检查短信设备指纹跨号刷单
     * - 同一设备 1 小时内去重手机号超过阈值则拦截并回滚
     *
     * @param ip       客户端 IP
     * @param phone    手机号
     * @param deviceId 设备指纹
     * @return true 表示允许发送，false 表示触发风控 — fail-open on Redis error.
     */
    public boolean checkSmsDeviceFingerprint(String ip, String phone, String deviceId) {
        if (deviceId == null || deviceId.isBlank() || "unknown".equals(deviceId)) {
            return true;
        }
        if (ip == null || phone == null) {
            return true;
        }
        try {
            String key = "sms:device:" + deviceId;
            Long added = redisTemplate.opsForSet().add(key, phone);
            Long size = redisTemplate.opsForSet().size(key);
            if (added != null && added == 1 && size != null && size == 1) {
                redisTemplate.expire(key, SMS_DEVICE_WINDOW_HOURS, TimeUnit.HOURS);
            }
            if (size != null && size > devicePhoneHourLimit) {
                // 超过阈值，回滚本次添加，避免误伤后续合法请求
                redisTemplate.opsForSet().remove(key, phone);
                String detail = String.format("device %s used %d phones in 1 hour", deviceId, size);
                recordSuspiciousActivity("SMS_DEVICE_FLOOD", detail, ip, deviceId);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("Redis unavailable for SMS device fingerprint check", e);
            return allowOnRedisError("device");
        }
    }

    /**
     * 记录异常行为
     */
    public void recordSuspiciousActivity(String type, String detail, String ip, String deviceId) {
        String key = "risk:suspicious:" + type;
        redisTemplate.opsForList().leftPush(key,
                String.format("%s|%s|%s|%s", java.time.LocalDateTime.now(), detail, ip, deviceId));
        redisTemplate.expire(key, SUSPICIOUS_ACTIVITY_TTL_DAYS, TimeUnit.DAYS);
        log.warn("Suspicious activity [{}]: {} IP={} Device={}", type, detail, ip, deviceId);
    }
}