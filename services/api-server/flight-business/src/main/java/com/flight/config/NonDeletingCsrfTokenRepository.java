package com.flight.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;

/**
 * A decorating {@link CsrfTokenRepository} that suppresses token deletion.
 *
 * <p>Spring Security 6 (Spring Boot 3.2) uses <em>deferred</em> CSRF token
 * loading. Under {@code SessionCreationPolicy.STATELESS} +
 * {@link CookieCsrfTokenRepository}, resolving the deferred token during a
 * safe (GET) request triggers {@code saveToken(null, ...)} which emits
 * {@code Set-Cookie: XSRF-TOKEN=; Max-Age=0} and deletes the cookie. This
 * makes it impossible for the SPA to retain a CSRF token across page
 * navigation, causing all subsequent POST/PUT/DELETE requests to fail with
 * 403 (missing {@code X-XSRF-TOKEN} header).
 *
 * <p>This wrapper ignores {@code saveToken(null)} calls so the cookie is
 * never deleted by the framework. The cookie is instead managed exclusively
 * by {@link CsrfCookieFilter}, which generates a new token only when the
 * cookie is absent and re-issues the same value otherwise.
 *
 * <p>Security impact: the CSRF token is a random UUID that is not tied to
 * server-side session state, so retaining it across requests does not
 * weaken CSRF protection. The token remains unpredictable and must still
 * be echoed in the {@code X-XSRF-TOKEN} header for unsafe methods.</p>
 */
public class NonDeletingCsrfTokenRepository implements CsrfTokenRepository {

    private final CookieCsrfTokenRepository delegate;

    public NonDeletingCsrfTokenRepository(CookieCsrfTokenRepository delegate) {
        this.delegate = delegate;
    }

    /** Convenience factory matching the common {@code withHttpOnlyFalse()} usage. */
    public static NonDeletingCsrfTokenRepository withHttpOnlyFalse() {
        return new NonDeletingCsrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse());
    }

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return delegate.generateToken(request);
    }

    @Override
    public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        if (token == null) {
            // Suppress deletion. The cookie is managed by CsrfCookieFilter.
            return;
        }
        delegate.saveToken(token, request, response);
    }

    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
        return delegate.loadToken(request);
    }
}
