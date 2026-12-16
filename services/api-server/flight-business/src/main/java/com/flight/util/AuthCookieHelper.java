package com.flight.util;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;

/**
 * Helper for writing and clearing authentication cookies.
 *
 * <p>Access and refresh tokens are sent as HttpOnly cookies so that JavaScript
 * cannot read them. Cookie flags are profile-aware: Secure is disabled in dev
 * (where HTTPS is not available) and enabled in production.</p>
 */
@Component
public class AuthCookieHelper {

    public static final String ACCESS_TOKEN_COOKIE = "access_token";
    public static final String REFRESH_TOKEN_COOKIE = "refresh_token";

    @Value("${jwt.expiration}")
    private long accessTokenExpiration;

    @Value("${jwt.refresh-expiration}")
    private long refreshTokenExpiration;

    @Value("${auth.cookie.secure:false}")
    private boolean secureCookie;

    @Autowired
    private Environment environment;

    /**
     * Cookies are Secure in any non-dev (production-like) environment so the
     * HttpOnly access/refresh tokens can never be sent over plaintext HTTP.
     * In dev (no HTTPS) we honor the configured flag (default false).
     */
    private boolean isSecureCookie() {
        boolean dev = environment != null
                && Arrays.asList(environment.getActiveProfiles()).contains("dev");
        return dev ? secureCookie : true;
    }

    /**
     * Writes access and refresh token cookies to the response.
     */
    public void writeAuthCookies(HttpServletResponse response, String accessToken, String refreshToken) {
        ResponseCookie accessCookie = ResponseCookie.from(ACCESS_TOKEN_COOKIE, accessToken)
                .httpOnly(true)
                .secure(isSecureCookie())
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ofMillis(accessTokenExpiration))
                .build();

        ResponseCookie refreshCookie = ResponseCookie.from(REFRESH_TOKEN_COOKIE, refreshToken)
                .httpOnly(true)
                .secure(isSecureCookie())
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ofMillis(refreshTokenExpiration))
                .build();

        response.addHeader("Set-Cookie", accessCookie.toString());
        response.addHeader("Set-Cookie", refreshCookie.toString());
    }

    /**
     * Clears authentication cookies by setting Max-Age=0.
     */
    public void clearAuthCookies(HttpServletResponse response) {
        ResponseCookie accessCookie = ResponseCookie.from(ACCESS_TOKEN_COOKIE, "")
                .httpOnly(true)
                .secure(isSecureCookie())
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();

        ResponseCookie refreshCookie = ResponseCookie.from(REFRESH_TOKEN_COOKIE, "")
                .httpOnly(true)
                .secure(isSecureCookie())
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();

        response.addHeader("Set-Cookie", accessCookie.toString());
        response.addHeader("Set-Cookie", refreshCookie.toString());
    }
}
