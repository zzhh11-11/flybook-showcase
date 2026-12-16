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

/**
 * Security configuration for the local DEVELOPMENT profile.
 *
 * <p>Dev-specific relaxations vs. the production config:</p>
 * <ul>
 *   <li>The interactive Swagger UI ({@code /swagger-ui/**}, {@code /swagger-ui.html})
 *       requires authentication in dev too, so anonymous users cannot browse and
 *       exercise the whole API even when the backend port (8082) is reachable.
 *       The raw OpenAPI JSON spec ({@code /v3/api-docs/**}) stays permitAll — it is
 *       schema-only metadata needed by the contract test and frontend codegen.</li>
 * </ul>
 *
 * <p>All other rules (auth endpoints, flight data, payments, admin, etc.)
 * are identical to the production config. To avoid duplication the common
 * rule definitions are factored out into {@link SecurityConfigShared}.</p>
 *
 * @see SecurityConfigProd
 */
@Configuration
@EnableWebSecurity
@Profile("dev")
public class SecurityConfigDev {

    private final UserService userService;
    private final RequestSignatureFilter requestSignatureFilter;
    private final CorsConfigurationSource corsConfigurationSource;
    private final AuthCookieHelper authCookieHelper;

    @Value("${spring.security.oauth2.client.registration.github.client-id:}")
    private String githubClientId;

    @Value("${app.base-url:http://localhost:3000}")
    private String appBaseUrl;

    public SecurityConfigDev(@Lazy UserService userService,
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
                    "/api/payment/simulated/notify",
                    "/oauth/**",
                    "/actuator/**",
                    "/api/user/avatar"
                )
            )
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .headers(headers -> headers.frameOptions(HeadersConfigurer.FrameOptionsConfig::deny))
            .authorizeHttpRequests(auth -> auth
                // Current user info requires authentication; must be listed before the
                // broader /api/auth/** permitAll rule below.
                .requestMatchers("/api/auth/me").authenticated()
                // Public auth endpoints
                .requestMatchers("/api/auth/**").permitAll()
                // Public flight data
                .requestMatchers("/api/flights/search").permitAll()
                .requestMatchers("/api/flights/airports").permitAll()
                .requestMatchers("/api/flights/destinations").permitAll()
                .requestMatchers("/api/flights/deals").permitAll()
                .requestMatchers("/api/flights/detail/**").permitAll()
                .requestMatchers("/api/flights/track/**").permitAll()
                .requestMatchers("/api/flights/search-itinerary").authenticated()
                .requestMatchers("/api/flights/search-auto-transit").permitAll()
                .requestMatchers("/api/flights/search-transit-v2").permitAll()
                .requestMatchers("/api/flights/price-calendar").permitAll()
                .requestMatchers("/api/chat", "/api/chat/stream").permitAll()
                // Search
                .requestMatchers("/api/search/popular").permitAll()
                .requestMatchers("/api/search/top-routes").permitAll()
                .requestMatchers("/api/search/**").authenticated()
                // Payment
                .requestMatchers("/api/pay/**").authenticated()
                .requestMatchers("/api/payment/alipay/notify").permitAll()
                .requestMatchers("/api/payment/alipay/return").permitAll()
                .requestMatchers("/api/payment/wechat/notify").permitAll()
                .requestMatchers("/api/payment/simulated/notify").permitAll()
                // Payment status query by out_trade_no: permitAll for frontend polling after
                // Alipay return_url redirect (browser may not have a valid session cookie).
                // Must be listed BEFORE the broader /api/payment/status/** rule below.
                .requestMatchers("/api/payment/status/by-out-trade-no/**").permitAll()
                .requestMatchers("/api/payment/status/**").authenticated()
                // Actuator
                .requestMatchers("/actuator/health/**").permitAll()
                .requestMatchers("/actuator/info").permitAll()
                .requestMatchers("/actuator/prometheus").permitAll()
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                // Swagger UI — require authentication in dev too (see class Javadoc).
                // The interactive UI is the real exposure (anonymous users could browse
                // and exercise the whole API). The raw OpenAPI JSON spec (/v3/api-docs/**)
                // is schema-only metadata and is needed by OpenApiContractTest + frontend
                // codegen, so it stays permitAll. To fully lock it down, add
                // spring-security-test and authenticate the contract test's spec fetch.
                .requestMatchers("/swagger-ui/**", "/swagger-ui.html").authenticated()
                .requestMatchers("/v3/api-docs/**").permitAll()
                // Server time — public health/readiness signal
                .requestMatchers("/api/time/current").permitAll()
                // OAuth2
                .requestMatchers("/oauth/**").permitAll()
                // Static resources
                .requestMatchers("/error", "/favicon.ico", "/static/**", "/public/**").permitAll()
                // Admin-only AI/ML tooling that does NOT live under /api/admin/**
                // (mirrors SecurityConfig; see MethodSecurityConfig for rationale)
                .requestMatchers("/api/optimize/**", "/api/system/**").hasRole("ADMIN")
                // Admin
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // Default
                .requestMatchers("/api/**").authenticated()
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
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
    // Do NOT define it as an explicit @Bean — see SecurityConfig.

    @Bean
    public JwtAuthFilter jwtAuthFilter(JwtUtil jwtUtil) {
        return new JwtAuthFilter(jwtUtil, userService);
    }
}
