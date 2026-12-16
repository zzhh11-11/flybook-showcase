package com.flight.config;

import com.flight.dto.response.LoginResponse;
import com.flight.service.UserService;
import com.flight.util.AuthCookieHelper;
import com.flight.util.JwtUtil;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableWebSecurity
@Profile("!dev")
public class SecurityConfig {

    private final UserService userService;
    private final RequestSignatureFilter requestSignatureFilter;
    private final CorsConfigurationSource corsConfigurationSource;
    private final AuthCookieHelper authCookieHelper;

    @Value("${spring.security.oauth2.client.registration.github.client-id:}")
    private String githubClientId;

    @Value("${app.base-url:http://localhost:3000}")
    private String appBaseUrl;

    public SecurityConfig(@Lazy UserService userService,
                          @Lazy RequestSignatureFilter requestSignatureFilter,
                          CorsConfigurationSource corsConfigurationSource,
                          AuthCookieHelper authCookieHelper) {
        this.userService = userService;
        this.requestSignatureFilter = requestSignatureFilter;
        this.corsConfigurationSource = corsConfigurationSource;
        this.authCookieHelper = authCookieHelper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthFilter jwtAuthFilter) throws Exception {
        http
            .csrf(csrf -> csrf
                .csrfTokenRepository(NonDeletingCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers(
                    "/api/auth/**",
                    "/api/payment/alipay/notify",
                    "/api/payment/alipay/return",
                    "/api/payment/wechat/notify",
                    "/oauth/**"
                )
            )
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::deny))
            .authorizeHttpRequests(auth -> auth
                // Current user info requires authentication; must be listed before the
                // broader /api/auth/** permitAll rule below.
                .requestMatchers("/api/auth/me").authenticated()
                // Public auth endpoints (login, register, refresh token)
                .requestMatchers("/api/auth/**").permitAll()
                // Public flight data — search + basic info (no auth needed for browsing)
                .requestMatchers("/api/flights/search").permitAll()
                .requestMatchers("/api/flights/airports").permitAll()
                .requestMatchers("/api/flights/destinations").permitAll()
                .requestMatchers("/api/flights/deals").permitAll()
                // Flight detail / seats / cabins / tracking are public browsing
                // data — unauthenticated users can view flight info, seat maps,
                // and track flights (same as on public travel sites).
                .requestMatchers("/api/flights/detail/**").permitAll()
                .requestMatchers("/api/flights/track/**").permitAll()
                // Itinerary search requires auth (involves user-specific preferences)
                .requestMatchers("/api/flights/search-itinerary").authenticated()
                .requestMatchers("/api/flights/search-auto-transit").permitAll()
                .requestMatchers("/api/flights/search-transit-v2").permitAll()
                .requestMatchers("/api/flights/price-calendar").permitAll()
                // AI chat — public customer-service bot for browsing users.
                // Input is validated and length-capped in ChatController to
                // prevent token-exhaustion attacks.
                .requestMatchers("/api/chat", "/api/chat/stream").permitAll()
                // Search: popular/top-routes public, history requires auth
                .requestMatchers("/api/search/popular").permitAll()
                .requestMatchers("/api/search/top-routes").permitAll()
                .requestMatchers("/api/search/**").authenticated()
                // Payment endpoints: pay + channels require auth
                .requestMatchers("/api/pay/**").authenticated()
                // External payment gateway callbacks (Alipay, WeChat)
                .requestMatchers("/api/payment/alipay/notify").permitAll()
                .requestMatchers("/api/payment/alipay/return").permitAll()
                .requestMatchers("/api/payment/wechat/notify").permitAll()
                // NOTE: /api/payment/simulated/notify is intentionally NOT permitAll
                // in production. It is registered only in dev profile (see PaymentNotifyController
                // and SecurityConfigDev) for the SimulatedPaymentGateway testing flow.
                // Payment status query by out_trade_no: permitAll for frontend polling after
                // Alipay return_url redirect (browser may not have a valid session cookie).
                // Must be listed BEFORE the broader /api/payment/status/** rule below.
                .requestMatchers("/api/payment/status/by-out-trade-no/**").permitAll()
                // Payment status query: explicitly authenticated (must NOT fall into a permitAll block)
                .requestMatchers("/api/payment/status/**").authenticated()
                // Actuator health and info (needed for readiness/liveness probes)
                .requestMatchers("/actuator/health/**").permitAll()
                .requestMatchers("/actuator/info").permitAll()
                // Other actuator endpoints (metrics, prometheus, circuitbreakers etc.)
                // are restricted to ADMIN role to prevent information disclosure.
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                // Swagger UI: require authentication (defense in depth). The interactive
                // UI is the real exposure — it lets anonymous users browse and exercise
                // the entire API. The raw OpenAPI JSON spec (/v3/api-docs/**) contains
                // only schema/endpoint metadata (no secrets) and is legitimately needed
                // by the contract test (OpenApiContractTest) and frontend codegen, so it
                // stays permitAll. To fully lock it down, add spring-security-test and
                // authenticate the contract test's spec fetch.
                .requestMatchers("/swagger-ui/**", "/swagger-ui.html").authenticated()
                .requestMatchers("/v3/api-docs/**").permitAll()
                // Server time — public health/readiness signal
                .requestMatchers("/api/time/current").permitAll()
                // OAuth2 redirect endpoints
                .requestMatchers("/oauth/**").permitAll()
                // Static resources and error page
                .requestMatchers("/error", "/favicon.ico", "/static/**", "/public/**").permitAll()
                // Admin-only AI/ML tooling that does NOT live under /api/admin/**.
                // These prefixes are repeated as path rules (in addition to the
                // controllers' own @PreAuthorize annotations, now enforced by
                // MethodSecurityConfig) so that a controller which forgets its
                // annotation is still protected.
                .requestMatchers("/api/optimize/**", "/api/system/**").hasRole("ADMIN")
                // Admin endpoints (ADMIN role only)
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // All other API endpoints require authentication
                .requestMatchers("/api/**").authenticated()
                // Default-deny: any unmatched request requires authentication
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
            // Request signature validation runs AFTER authentication
            // so the security context is established before checking signatures.
            .addFilterAfter(requestSignatureFilter, JwtAuthFilter.class)
            .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
            // Return 401 JSON for unauthenticated requests to protected endpoints
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) -> {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"code\":401,\"message\":\"未登录或登录已过期\"}");
                })
            );

        if (githubClientId != null && !githubClientId.isBlank()) {
            http.oauth2Login(oauth2 -> oauth2
                .successHandler((request, response, authentication) -> {
                    var oauthUser = (org.springframework.security.oauth2.core.user.OAuth2User) authentication.getPrincipal();
                    Object idAttr = oauthUser.getAttribute("id");
                    // 防御：GitHub 必须返回稳定的用户 id，缺失则拒绝登录，避免以 null
                    // provider id 创建/查找账号（修复：此前未校验，可能 NPE 或产生脏账号）。
                    String githubId = idAttr != null ? idAttr.toString() : null;
                    if (githubId == null || githubId.isBlank()) {
                        response.sendRedirect(appBaseUrl + "/login?error=oauth_failed");
                        return;
                    }
                    String email = oauthUser.getAttribute("email");
                    String name = oauthUser.getAttribute("login");
                    if (name == null || name.isBlank()) {
                        name = "GitHub User";
                    }

                    LoginResponse tokens = userService.loginOrCreateOAuthUser("github", githubId, email, name);
                    authCookieHelper.writeAuthCookies(response, tokens.getToken(), tokens.getRefreshToken());
                    // Redirect to the frontend OAuth callback page. Tokens are no longer
                    // placed in the URL fragment; they are delivered via HttpOnly cookies.
                    response.sendRedirect(appBaseUrl + "/oauth/callback");
                })
            );
        }
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // NOTE: AuthenticationManager is auto-configured by Spring Boot.
    // Do NOT define it as an explicit @Bean — doing so wraps it in a
    // second AOP proxy which causes authenticate() → StackOverflowError
    // during OAuth2 login flows.

    @Bean
    public JwtAuthFilter jwtAuthFilter(JwtUtil jwtUtil) {
        return new JwtAuthFilter(jwtUtil, userService);
    }
}
