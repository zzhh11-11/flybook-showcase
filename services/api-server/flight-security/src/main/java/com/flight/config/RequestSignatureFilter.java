package com.flight.config;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/**
 * API Request Signature Filter — provides anti-replay protection for critical endpoints.
 *
 * <p>Only applies to: /api/orders/**, /api/payment/**</p>
 *
 * <p>Validation flow:
 * <ol>
 *   <li>Read X-Signature, X-Timestamp, X-Nonce from request headers</li>
 *   <li>Reject if timestamp deviates > 60s from server time (replay window)</li>
 *   <li>Atomically reserve nonce in Redis via SETNX (prevents TOCTOU race)</li>
 *   <li>Compute HMAC-SHA256(body + timestamp + nonce) and compare with X-Signature</li>
 * </ol>
 *
 * <p>Nonce is reserved BEFORE signature validation so that a failed signature
 * still consumes the nonce — this prevents an attacker from probing with invalid
 * signatures then replaying with a valid one using the same nonce.</p>
 *
 * <p>Graceful degradation: If api.sign.secret is not set, the filter logs a warning
 * and passes all requests through. This ensures development environments work without
 * configuring a signing secret.</p>
 *
 * <p>Must run AFTER authentication filter (JwtAuthFilter) so that the security context
 * is established before signature validation.</p>
 */
@Component
public class RequestSignatureFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(RequestSignatureFilter.class);

    /** Set once when the "no signing secret" warning has been emitted (DEFECT D-06). */
    private static final java.util.concurrent.atomic.AtomicBoolean DISABLED_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Header name for the HMAC-SHA256 signature. */
    private static final String HEADER_SIGNATURE = "X-Signature";

    /** Header name for the Unix epoch timestamp (seconds). */
    private static final String HEADER_TIMESTAMP = "X-Timestamp";

    /** Header name for the unique nonce (random string, used once). */
    private static final String HEADER_NONCE = "X-Nonce";

    /** Maximum allowed clock skew in seconds. */
    private static final long TIMESTAMP_TOLERANCE_SECONDS = 60;

    /** TTL for nonce entries in Redis (prevents replay within this window). */
    private static final Duration NONCE_TTL = Duration.ofMinutes(5);

    /** HMAC algorithm. */
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    /** Redis key prefix for nonce storage. */
    private static final String NONCE_KEY_PREFIX = "api:nonce:";

    /** Paths that require request signature validation. */
    private static final List<String> PROTECTED_PATH_PATTERNS = List.of(
            "/api/orders/**",
            "/api/payment/**"
    );

    /**
     * Paths excluded from signature validation even if they match a protected
     * pattern.  External payment gateway callbacks (Alipay, WeChat) arrive
     * without X-Signature headers and rely on gateway-specific signature
     * verification instead.
     */
    private static final List<String> EXCLUDED_PATH_PATTERNS = List.of(
            "/api/payment/*/notify",
            "/api/payment/simulated/notify",
            "/api/payment/alipay/notify",
            "/api/payment/wechat/notify"
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * Decodes and resolves the request path to prevent URL-encoded bypass attacks.
     * For example, {@code /api/%6Frders/123} (where {@code %6F} = 'o') would be
     * decoded to {@code /api/orders/123} before pattern matching.
     */
    private final UrlPathHelper urlPathHelper = new UrlPathHelper();

    /** Shared secret for HMAC computation. Set via API_SIGN_SECRET env var. */
    @Value("${api.sign.secret:${API_SIGN_SECRET:}}")
    private String signSecret;

    @Autowired
    private Environment environment;

    /**
     * Validate configuration at startup.  In production, the signing secret
     * MUST be set — fail-fast instead of silently disabling anti-replay
     * protection.  In dev, a missing secret is acceptable (graceful
     * degradation with a warning log).
     *
     * @throws IllegalStateException if running in a non-dev profile without
     *         a configured signing secret
     */
    @PostConstruct
    public void validateConfiguration() {
        if (signSecret == null || signSecret.isBlank()) {
            boolean isDevProfile = false;
            for (String profile : environment.getActiveProfiles()) {
                if ("dev".equalsIgnoreCase(profile.trim())) {
                    isDevProfile = true;
                    break;
                }
            }
            if (!isDevProfile) {
                throw new IllegalStateException(
                        "api.sign.secret (API_SIGN_SECRET) is not set in a non-dev profile. "
                                + "Anti-replay protection cannot be disabled in production. "
                                + "Set the API_SIGN_SECRET environment variable to a strong secret.");
            }
            LOG.warn("api.sign.secret is not set — request signature validation DISABLED (dev profile). "
                    + "Set API_SIGN_SECRET environment variable to enable anti-replay protection.");
        }
    }

    /**
     * StringRedisTemplate for nonce storage. Optional — if Redis is unavailable
     * (e.g., in tests without Redis), nonce checking is skipped.
     */
    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        // Use UrlPathHelper to decode the path, preventing URL-encoded bypass attacks
        // (e.g., /api/%6Frders/123 would bypass /api/orders/** pattern matching if raw URI is used)
        String path = urlPathHelper.getPathWithinApplication(request);

        // Skip if the path does not match any protected pattern
        if (!isProtectedPath(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        // Graceful degradation: if signing secret is not configured, skip validation.
        // DEFECT D-06: 此前每个受保护请求都会打一条 WARN，本地 dev 下即产生数万行噪音，
        // 把真实告警淹没。按"每个进程只打一次"降噪；启动期的那条 WARN 仍保留，
        // 因此配置缺失依然可见，不会静默。
        if (signSecret == null || signSecret.isBlank()) {
            if (DISABLED_WARNED.compareAndSet(false, true)) {
                LOG.warn("api.sign.secret is not set — request signature validation DISABLED. "
                        + "Set API_SIGN_SECRET environment variable to enable anti-replay protection. "
                        + "(This warning is shown once per process; subsequent requests skip validation silently.)");
            }
            filterChain.doFilter(request, response);
            return;
        }

        // Extract signature headers
        String signature = request.getHeader(HEADER_SIGNATURE);
        String timestampStr = request.getHeader(HEADER_TIMESTAMP);
        String nonce = request.getHeader(HEADER_NONCE);

        // Validate header presence
        if (signature == null || signature.isBlank()
                || timestampStr == null || timestampStr.isBlank()
                || nonce == null || nonce.isBlank()) {
            LOG.warn("Missing signature headers for {} — X-Signature={}, X-Timestamp={}, X-Nonce={}",
                    path, signature != null, timestampStr != null, nonce != null);
            response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                    "Missing required headers: X-Signature, X-Timestamp, X-Nonce");
            return;
        }

        // Step 1: Validate timestamp (anti-replay window)
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampStr);
        } catch (NumberFormatException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid X-Timestamp: must be a Unix epoch timestamp in seconds");
            return;
        }

        long now = System.currentTimeMillis() / 1000;
        long drift = Math.abs(now - timestamp);
        if (drift > TIMESTAMP_TOLERANCE_SECONDS) {
            LOG.warn("Request timestamp expired for {} — drift={}s, tolerance={}s",
                    path, drift, TIMESTAMP_TOLERANCE_SECONDS);
            response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                    "Request timestamp expired — clock skew exceeds " + TIMESTAMP_TOLERANCE_SECONDS + " seconds");
            return;
        }

        // Step 2: Atomically reserve nonce in Redis (anti-replay)
        // Using setIfAbsent (SETNX) instead of hasKey+set to prevent TOCTOU race condition:
        // two concurrent requests with the same nonce would both pass hasKey() check.
        // Storing nonce BEFORE signature validation also prevents an attacker from
        // "consuming" the nonce check with an invalid signature then replaying with a valid one.
        if (redisTemplate != null) {
            String nonceKey = NONCE_KEY_PREFIX + nonce;
            Boolean reserved = redisTemplate.opsForValue()
                    .setIfAbsent(nonceKey, "1", NONCE_TTL);
            if (!Boolean.TRUE.equals(reserved)) {
                LOG.warn("Replay attack detected for {} — nonce already used: {}", path, nonce);
                response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                        "Request has already been processed (nonce reused)");
                return;
            }
            LOG.debug("Nonce reserved in Redis: {}", nonce);
        } else {
            LOG.debug("Redis is not available — nonce replay check skipped for {}", path);
        }

        // Step 3: Read and cache the request body
        CachedBodyRequestWrapper cachedRequest = new CachedBodyRequestWrapper(request);
        String body = cachedRequest.getBody();

        // Step 4: Compute expected signature and compare
        String payload = body + timestamp + nonce;
        String expectedSignature;
        try {
            expectedSignature = computeHmac(payload, signSecret);
        } catch (Exception e) {
            LOG.error("HMAC computation failed for {}", path, e);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Signature verification failed");
            return;
        }

        if (!constantTimeEquals(signature, expectedSignature)) {
            LOG.warn("Invalid request signature for {} — signature mismatch (expected and received values redacted for security)", path);
            response.sendError(HttpServletResponse.SC_BAD_REQUEST,
                    "Invalid request signature");
            return;
        }

        // Nonce was already reserved atomically in Step 2 — no need to store again.

        LOG.debug("Request signature validated for {}", path);

        // Pass the cached request down the chain so downstream can read the body
        filterChain.doFilter(cachedRequest, response);
    }

    /**
     * Returns true if the given request path matches any protected path pattern
     * and does not match any excluded path pattern.
     */
    private boolean isProtectedPath(String path) {
        for (String excluded : EXCLUDED_PATH_PATTERNS) {
            if (pathMatcher.match(excluded, path)) {
                return false;
            }
        }
        for (String pattern : PROTECTED_PATH_PATTERNS) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Computes HMAC-SHA256 and returns the Base64-encoded result.
     */
    private String computeHmac(String data, String secret) throws NoSuchAlgorithmException, InvalidKeyException {
        Mac mac = Mac.getInstance(HMAC_ALGORITHM);
        SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
        mac.init(keySpec);
        byte[] hmacBytes = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(hmacBytes);
    }

    /**
     * Constant-time string comparison to prevent timing attacks on signature validation.
     */
    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] inputBytes = a.getBytes(StandardCharsets.UTF_8);
        byte[] signatureBytes = b.getBytes(StandardCharsets.UTF_8);
        if (inputBytes.length != signatureBytes.length) {
            return false;
        }
        int result = 0;
        for (int i = 0; i < inputBytes.length; i++) {
            result |= inputBytes[i] ^ signatureBytes[i];
        }
        return result == 0;
    }

    /**
     * A request wrapper that caches the request body so it can be read multiple times.
     * The body is read once from the original request's input stream and stored as bytes.
     * Subsequent calls to getInputStream() or getReader() return the cached body.
     *
     * <p>If the body cannot be read (IOException), the exception is propagated to the
     * caller rather than silently defaulting to an empty body. This prevents an attacker
     * from triggering a read failure to bypass signature validation (empty body would
     * produce a different HMAC than the actual request body).</p>
     */
    private static final class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

        private final byte[] cachedBody;
        private final String bodyString;

        CachedBodyRequestWrapper(HttpServletRequest request) throws IOException {
            super(request);
            this.cachedBody = request.getInputStream().readAllBytes();
            this.bodyString = new String(cachedBody, StandardCharsets.UTF_8);
        }

        String getBody() {
            return bodyString;
        }

        @Override
        public ServletInputStream getInputStream() {
            return new CachedBodyServletInputStream(cachedBody);
        }

        private static class CachedBodyServletInputStream extends ServletInputStream {
            private final ByteArrayInputStream byteArrayInputStream;

            CachedBodyServletInputStream(byte[] body) {
                this.byteArrayInputStream = new ByteArrayInputStream(body);
            }

            @Override
            public boolean isFinished() {
                return byteArrayInputStream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
            }

            @Override
            public int read() {
                return byteArrayInputStream.read();
            }
        }

        @Override
        public BufferedReader getReader() {
            ByteArrayInputStream byteArrayInputStream = new ByteArrayInputStream(cachedBody);
            return new BufferedReader(new InputStreamReader(byteArrayInputStream, StandardCharsets.UTF_8));
        }
    }
}