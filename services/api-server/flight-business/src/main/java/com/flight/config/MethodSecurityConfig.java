package com.flight.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

/**
 * Enables Spring Security method-level authorization
 * ({@code @PreAuthorize}, {@code @PostAuthorize}, {@code @PreFilter}, {@code @PostFilter}).
 *
 * <p><strong>Why this class exists.</strong> Spring Security 6 does <em>not</em> enable
 * method security automatically. Without {@code @EnableMethodSecurity} every
 * {@code @PreAuthorize} annotation in the codebase is silently ignored: it compiles,
 * it ships, and it does nothing at runtime. This project carried 13 such annotations
 * with no enabler anywhere in the repository, so endpoints whose Javadoc promised
 * "All endpoints require ADMIN role" — for example {@code /api/optimize/**}
 * ({@link com.flight.controller.DemandForecastController}) and
 * {@code /api/system/ai-key-status} ({@link com.flight.controller.SystemController}) —
 * were in fact reachable by <em>any</em> authenticated user, because the only rule
 * that actually matched them was {@code /api/** -> authenticated()}.
 *
 * <p>It is declared here, in a configuration class carrying no {@code @Profile},
 * rather than on {@link SecurityConfig} ({@code @Profile("!dev")}) or
 * {@link SecurityConfigDev} ({@code @Profile("dev")}). That way it is contributed
 * exactly once in every profile and cannot be silently dropped when a new profile
 * is introduced.
 *
 * <p>Annotation-based rules are deliberately treated as a <em>second</em> line of
 * defence. {@link SecurityConfig} and {@link SecurityConfigDev} also declare
 * path-based rules for the same prefixes, so a future controller that forgets its
 * annotation is still protected.
 */
@Configuration
@EnableMethodSecurity
public class MethodSecurityConfig {
}
