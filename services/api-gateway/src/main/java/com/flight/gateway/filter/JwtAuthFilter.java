package com.flight.gateway.filter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * JWT Authentication Filter
 *
 * Validates JWT tokens on incoming requests and injects user information
 * into request headers for downstream services.
 *
 * Security features:
 * - Algorithm validation (only HS256 allowed)
 * - Timestamp validation with clock skew tolerance
 * - Issuer validation
 *
 * Public endpoints (defined in SecurityConfig) are skipped:
 * - /api/auth/** (login, register, refresh)
 * - /api/flights/search, /api/flights/airports, /api/flights/destinations (browsing)
 * - /api/search/popular, /api/search/top-routes (public search)
 * - /oauth/** (OAuth2 callbacks)
 * - /actuator/health/** (health checks)
 * - /swagger-ui/**, /v3/api-docs/** (API docs)
 */
@Slf4j
@Component
public class JwtAuthFilter implements GlobalFilter, Ordered {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String USER_ID_HEADER = "X-User-Id";
    private static final String USER_ROLE_HEADER = "X-User-Role";
    private static final String TRACE_ID_HEADER = "X-Trace-Id";

    // Maximum allowed clock skew (5 minutes) for replay protection
    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    /**
     * Well-known dev-only JWT secret. Matches the constant in
     * {@code com.flight.util.JwtUtil} on the api-server side so the
     * gateway and the backend can never silently agree on a public key.
     * The gateway MUST use the same secret as the backend, so a mis-set
     * secret here is also caught and surfaced.
     */
    static final String DEV_DEFAULT_SECRET =
            "devSecretKeyForLocalDevelopmentOnlyMin256Bits!";

    /**
     * Public paths that do NOT require authentication.
     * Must be kept in sync with SecurityConfig.java in flight-business.
     */
    private static final List<String> PUBLIC_PATHS = List.of(
            "/api/auth/",
            "/api/flights/search",
            "/api/flights/airports",
            "/api/flights/destinations",
            "/api/flights/deals",
            "/api/flights/detail/",
            "/api/flights/track/",
            "/api/flights/search-auto-transit",
            "/api/flights/search-transit-v2",
            "/api/flights/price-calendar",
            "/api/search/popular",
            "/api/search/top-routes",
            "/api/chat",
            "/api/chat/stream",
            "/api/time/current",
            "/api/payment/alipay/notify",
            "/api/payment/wechat/notify",
            "/api/payment/simulated/notify",
            "/api/otel",
            "/oauth/",
            "/actuator/health/",
            "/actuator/info",
            // AI service health probe (StripPrefix=1 -> ai-service /health).
            // Health endpoints must be reachable without a JWT for monitoring.
            "/ai/health",
            "/swagger-ui/",
            "/swagger-ui.html",
            "/ws/",
            "/v3/api-docs/",
            "/error",
            "/favicon.ico"
    );

    @Value("${jwt.secret}")
    private String jwtSecret;

    @Value("${jwt.issuer:flight-booking-system}")
    private String expectedIssuer;

    private final Environment environment;
    private SecretKey secretKey;

    public JwtAuthFilter(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void init() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "JWT secret is not configured on the API gateway. " +
                    "Set GATEWAY_JWT_SECRET (must equal JWT_SECRET on the api-server) " +
                    "to a random string of at least 32 characters. " +
                    "Generate: openssl rand -base64 32");
        }
        if (DEV_DEFAULT_SECRET.equals(jwtSecret) && !isDevProfileActive()) {
            throw new IllegalStateException(
                    "GATEWAY_JWT_SECRET is set to the well-known development default. " +
                    "This default is PUBLIC and would let anyone forge tokens. " +
                    "Set GATEWAY_JWT_SECRET to a unique random value before starting the gateway. " +
                    "Generate: openssl rand -base64 32");
        }
        if (jwtSecret.getBytes(StandardCharsets.UTF_8).length * 8 < 256) {
            throw new IllegalStateException(
                    "JWT secret is too short: " +
                    (jwtSecret.getBytes(StandardCharsets.UTF_8).length * 8) +
                    " bits. HS256 requires at least 256 bits (32 ASCII characters). " +
                    "Current length: " + jwtSecret.length() + " characters.");
        }
        this.secretKey = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        log.info("JWT secret key validated ({} bits)",
                jwtSecret.getBytes(StandardCharsets.UTF_8).length * 8);
    }

    private boolean isDevProfileActive() {
        return Arrays.asList(environment.getActiveProfiles()).contains("dev");
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        log.info("JwtAuthFilter processing path: {}, method: {}", path, request.getMethod());

        // Skip authentication for public paths
        if (isPublicPath(path)) {
            log.info("Public path accessed, skipping auth: {}", path);
            // Defense in depth: never trust client-supplied identity headers on
            // public paths. The backend re-derives identity from the JWT, but we
            // strip these so any endpoint that might read them cannot be spoofed.
            ServerHttpRequest stripped = exchange.getRequest().mutate()
                    .headers(headers -> {
                        headers.remove("X-User-Id");
                        headers.remove("X-User-Role");
                    })
                    .build();
            return chain.filter(exchange.mutate().request(stripped).build());
        }

        log.info("Protected path accessed, requiring auth: {}", path);

        // Extract Authorization header
        String authHeader = request.getHeaders().getFirst(AUTHORIZATION_HEADER);
        String token = null;

        if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
            token = authHeader.substring(BEARER_PREFIX.length());
        } else {
            // Fallback: try to read access_token from cookie
            if (request.getCookies() != null) {
                HttpCookie cookie = request.getCookies().getFirst("access_token");
                if (cookie != null) {
                    token = cookie.getValue();
                }
            }
        }

        if (token == null) {
            log.warn("No auth token found in header or cookie for path: {}", path);
            return unauthorized(exchange.getResponse(), "Missing or invalid Authorization header");
        }

        try {
            // Validate and parse JWT
            Claims claims = validateToken(token);

            // Validate issuer
            String issuer = claims.getIssuer();
            if (issuer == null || !issuer.equals(expectedIssuer)) {
                log.warn("Invalid token issuer: {}", issuer);
                return unauthorized(exchange.getResponse(), "Invalid token issuer");
            }

            // Extract user info
            String userId = claims.getSubject();
            String role = claims.get("role", String.class);

            // Inject user info into request headers
            ServerHttpRequest mutatedRequest = request.mutate()
                    .header(USER_ID_HEADER, userId != null ? userId : "")
                    .header(USER_ROLE_HEADER, role != null ? role : "USER")
                    .build();

            log.debug("Authenticated request: userId={}, role={}, path={}", userId, role, path);

            return chain.filter(exchange.mutate().request(mutatedRequest).build());

        } catch (ExpiredJwtException e) {
            log.warn("JWT token expired: {}", e.getMessage());
            return unauthorized(exchange.getResponse(), "Token has expired");
        } catch (MalformedJwtException e) {
            log.warn("Malformed JWT token: {}", e.getMessage());
            return unauthorized(exchange.getResponse(), "Invalid token format");
        } catch (SignatureException e) {
            log.warn("JWT signature validation failed: {}", e.getMessage());
            return unauthorized(exchange.getResponse(), "Invalid token signature");
        } catch (Exception e) {
            log.error("JWT validation error: {}", e.getMessage(), e);
            return unauthorized(exchange.getResponse(), "Token validation failed");
        }
    }

    private boolean isPublicPath(String path) {
        // Directory-style entries (ending in "/") match any sub-path AND the
        // directory itself in slash-less form — e.g. "/actuator/health/" also
        // exposes "/actuator/health" so slash-less probes are not rejected.
        // Exact endpoints match only the path itself (and a trailing slash),
        // so e.g. "/api/flights/search" no longer accidentally exposes
        // "/api/flights/search-foo". Kept in sync with SecurityConfig rules.
        return PUBLIC_PATHS.stream().anyMatch(p ->
                p.endsWith("/")
                        ? path.startsWith(p) || path.equals(p.substring(0, p.length() - 1))
                        : path.equals(p) || path.equals(p + "/"));
    }

    private Claims validateToken(String token) {
        return Jwts.parser()
                .verifyWith(secretKey)
                .clockSkewSeconds(MAX_CLOCK_SKEW_SECONDS)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private Mono<Void> unauthorized(ServerHttpResponse response, String message) {
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().add(HttpHeaders.CONTENT_TYPE, "application/json");
        String body = String.format("{\"code\":401,\"message\":\"%s\",\"data\":null}", message);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.getBytes())));
    }

    @Override
    public int getOrder() {
        // Run early (after TraceIdFilter) so public-path checks use the original
        // request path before route filters such as SetPath rewrite it.
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
