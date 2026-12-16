package com.flight.util;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SecurityException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.Set;
import java.util.UUID;

@Component
public class JwtUtil {

    private static final Logger LOG = LoggerFactory.getLogger(JwtUtil.class);

    /** Bits per byte for secret key length calculation. */
    private static final int BITS_PER_BYTE = 8;

    /** Minimum secret key length in bits for HS256. */
    private static final int MIN_SECRET_BITS = 256;

    /** Expected JWT issuer claim value. */
    private static final String ISSUER = "flight-booking-system";

    /** Expected JWT audience claim value. */
    private static final String AUDIENCE = "flight-booking-api";

    /**
     * Well-known dev-only JWT secret that lives in {@code application-dev.yml}
     * and {@code .env.example}. Hard-fail startup if it ever reaches a
     * non-dev profile to prevent signature forgery.
     */
    static final String DEV_DEFAULT_SECRET =
            "devSecretKeyForLocalDevelopmentOnlyMin256Bits!";

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expiration}")
    private long expiration;

    @Value("${jwt.refresh-expiration:604800000}")  // 默认 7 天
    private long refreshExpiration;

    private final Environment environment;

    public JwtUtil(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void init() {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT secret is not configured. Set JWT_SECRET environment variable "
                    + "to a random string of at least 32 characters. "
                    + "Generate: openssl rand -base64 32");
        }
        if (DEV_DEFAULT_SECRET.equals(secret) && !isDevProfileActive()) {
            throw new IllegalStateException(
                    "JWT_SECRET is set to the well-known development default "
                    + "(\"devSecretKeyForLocalDevelopmentOnlyMin256Bits!\"). "
                    + "This default is PUBLIC and would let anyone forge tokens. "
                    + "Set JWT_SECRET to a unique random value before starting the service. "
                    + "Generate: openssl rand -base64 32");
        }
        int secretBits = secret.getBytes(StandardCharsets.UTF_8).length * BITS_PER_BYTE;
        if (secretBits < MIN_SECRET_BITS) {
            throw new IllegalStateException(
                    "JWT secret key is too short: " + secretBits
                    + " bits. HS256 requires at least 256 bits (32 ASCII characters). "
                    + "Current length: " + secret.length() + " characters.");
        }
        LOG.info("JWT secret key validated ({} bits)", secretBits);
    }

    private boolean isDevProfileActive() {
        return Arrays.asList(environment.getActiveProfiles()).contains("dev");
    }

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    public String generateToken(String publicId, String username, String tokenVersion) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + expiration);

        return Jwts.builder()
                .subject(publicId)
                .claim("type", "access")
                .claim("username", username)
                .claim("ver", tokenVersion)
                .issuer(ISSUER)
                .audience().add(AUDIENCE).and()
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey())
                .compact();
    }

    public String generateRefreshToken(String publicId) {
        return generateRefreshToken(publicId, UUID.randomUUID().toString());
    }

    public String generateRefreshToken(String publicId, String refreshVer) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + refreshExpiration);
        return Jwts.builder()
                .subject(publicId)
                .claim("type", "refresh")
                .claim("refreshVer", refreshVer)
                .issuer(ISSUER)
                .audience().add(AUDIENCE).and()
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey())
                .compact();
    }

    // 验证 Refresh Token（仅接受 type=refresh 的 token）
    public boolean validateRefreshToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            // Validate issuer and audience to prevent token confusion attacks
            if (!ISSUER.equals(claims.getIssuer())) {
                LOG.warn("Refresh token issuer mismatch — expected={}, actual={}", ISSUER, claims.getIssuer());
                return false;
            }
            Set<String> audience = claims.getAudience();
            if (audience == null || !audience.contains(AUDIENCE)) {
                LOG.warn("Refresh token audience mismatch — expected to contain={}", AUDIENCE);
                return false;
            }

            // Only accept refresh tokens — reject access tokens
            return "refresh".equals(claims.get("type", String.class));
        } catch (ExpiredJwtException e) {
            LOG.warn("JWT refresh token expired: {}", e.getMessage());
            return false;
        } catch (MalformedJwtException e) {
            LOG.warn("JWT refresh token malformed: {}", e.getMessage());
            return false;
        } catch (SecurityException e) {
            LOG.warn("JWT refresh token signature verification failed: {}", e.getMessage());
            return false;
        } catch (Exception e) {
            LOG.warn("JWT refresh token validation failed: {}", e.getMessage());
            return false;
        }
    }

    public boolean validateToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            // Reject refresh tokens — only access tokens are valid for API authentication
            String type = claims.get("type", String.class);
            if ("refresh".equals(type)) {
                LOG.warn("Refresh token used as access token — rejected");
                return false;
            }

            // Validate issuer and audience to prevent token confusion attacks
            if (!ISSUER.equals(claims.getIssuer())) {
                LOG.warn("JWT issuer mismatch — expected={}, actual={}", ISSUER, claims.getIssuer());
                return false;
            }
            Set<String> audience = claims.getAudience();
            if (audience == null || !audience.contains(AUDIENCE)) {
                LOG.warn("JWT audience mismatch — expected to contain={}", AUDIENCE);
                return false;
            }

            return true;
        } catch (ExpiredJwtException e) {
            LOG.warn("JWT token expired: {}", e.getMessage());
            return false;
        } catch (MalformedJwtException e) {
            LOG.warn("JWT token malformed: {}", e.getMessage());
            return false;
        } catch (SecurityException e) {
            LOG.warn("JWT signature verification failed (tampered token): {}", e.getMessage());
            return false;
        } catch (Exception e) {
            LOG.warn("JWT validation failed: {}", e.getMessage());
            return false;
        }
    }

    public String getPublicIdFromToken(String token) {
        Claims claims = parseClaims(token);
        return claims.getSubject();
    }

    public String getTokenVersionFromToken(String token) {
        Claims claims = parseClaims(token);
        return claims.get("ver", String.class);
    }

    public String getRefreshTokenVersionFromToken(String token) {
        Claims claims = parseClaims(token);
        return claims.get("refreshVer", String.class);
    }

    public String getUsernameFromToken(String token) {
        Claims claims = parseClaims(token);
        return claims.get("username", String.class);
    }

    /**
     * Get remaining TTL of a refresh token in milliseconds.
     * Used for setting the blacklist TTL when rotating tokens,
     * so the blacklist entry auto-expires when the original token would have.
     */
    public long getRefreshTokenRemainingTtl(String token) {
        Claims claims = parseClaims(token);
        Date expiration = claims.getExpiration();
        return Math.max(0, expiration.getTime() - System.currentTimeMillis());
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
