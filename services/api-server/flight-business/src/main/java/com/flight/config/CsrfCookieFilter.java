package com.flight.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;

/**
 * Ensures the {@code XSRF-TOKEN} cookie is present on every response so the
 * SPA has a token to echo back on subsequent POST/PUT/DELETE requests.
 *
 * <p>Spring Security 6 (Spring Boot 3.2) uses <em>deferred</em> CSRF token
 * loading. Under {@code SessionCreationPolicy.STATELESS} + {@link CookieCsrfTokenRepository},
 * resolving the deferred token during a safe GET request triggers
 * {@code saveToken(null, ...)} which emits {@code Set-Cookie: XSRF-TOKEN=; Max-Age=0}
 * and <b>deletes</b> the cookie. This is suppressed by
 * {@link NonDeletingCsrfTokenRepository}, so this filter only needs to
 * <b>create</b> the cookie when it is absent.
 *
 * <p>This filter runs AFTER {@link org.springframework.security.web.csrf.CsrfFilter}
 * (registered via {@code addFilterAfter}) and uses its own
 * {@link CookieCsrfTokenRepository} instance to generate and save the token.
 * For POST/PUT/DELETE requests the {@code CsrfFilter} has already validated
 * the token from the request cookie before this filter runs.</p>
 */
public class CsrfCookieFilter extends OncePerRequestFilter {

    private final CookieCsrfTokenRepository tokenRepository;

    public CsrfCookieFilter() {
        this.tokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        // Only generate a token when the cookie is absent. Existing cookies
        // are preserved by NonDeletingCsrfTokenRepository (which ignores
        // saveToken(null) deletions from the deferred CSRF mechanism), so
        // there is no need to re-issue the cookie here.
        Cookie existingCookie = WebUtils.getCookie(request, "XSRF-TOKEN");
        if (existingCookie == null || existingCookie.getValue() == null
                || existingCookie.getValue().isEmpty()) {
            CsrfToken newToken = tokenRepository.generateToken(request);
            tokenRepository.saveToken(newToken, request, response);
        }
        filterChain.doFilter(request, response);
    }
}