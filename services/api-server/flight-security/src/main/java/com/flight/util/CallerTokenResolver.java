package com.flight.util;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Extracts the caller's raw access token from an inbound request.
 *
 * <p>The token arrives either as an {@code Authorization: Bearer} header (API
 * clients, tests) or as the {@code access_token} HttpOnly cookie (the browser).
 * The header wins when both are present.</p>
 *
 * <p>This lives here so that {@code JwtAuthFilter} and any controller that has
 * to re-present the caller's identity to a downstream service (e.g.
 * {@code ChatController} proxying to the AI service) share one implementation
 * instead of each growing its own copy.</p>
 */
public final class CallerTokenResolver {

    /** Name of the HttpOnly cookie carrying the access token. */
    public static final String ACCESS_TOKEN_COOKIE = "access_token";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final int BEARER_PREFIX_LENGTH = BEARER_PREFIX.length();

    private CallerTokenResolver() {
    }

    /**
     * Resolve the raw JWT from the request.
     *
     * @param request inbound request; may be {@code null}
     * @return the token, or {@code null} when the caller presented none
     */
    public static String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }

        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
            String token = authHeader.substring(BEARER_PREFIX_LENGTH).trim();
            if (!token.isEmpty()) {
                return token;
            }
        }

        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (ACCESS_TOKEN_COOKIE.equals(cookie.getName())) {
                    String value = cookie.getValue();
                    if (value != null && !value.isBlank()) {
                        return value;
                    }
                }
            }
        }

        return null;
    }

    /**
     * Build the {@code Authorization} header value for a downstream call.
     *
     * @return {@code "Bearer <token>"}, or {@code null} when there is no token
     */
    public static String authorizationHeader(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return BEARER_PREFIX + token;
    }
}
