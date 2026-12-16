package com.flight.config;

import com.flight.exception.ForbiddenException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Runtime gate for endpoints that were intended to be development-only.
 *
 * <p><strong>Why this exists.</strong> {@code @Profile} is only honoured on bean definitions
 * ({@code @Component}, {@code @Configuration}, {@code @Bean}). Several request-mapping methods
 * in this codebase carried {@code @Profile("dev")} anyway, where it silently does nothing —
 * so endpoints documented as "仅开发环境" stayed live in production. One of them
 * ({@code POST /api/auth/setup-admin}) creates the administrator account, and it is reachable
 * anonymously because {@code /api/auth/**} is {@code permitAll}.</p>
 *
 * <p>Rather than moving each method into its own dev-only controller, callers ask this guard,
 * which reads the active profiles at request time — an annotation cannot be forgotten the way
 * a check inside the method body can be omitted.</p>
 *
 * <p><strong>Fails closed.</strong> If the {@link Environment} is unavailable we cannot prove
 * that the dev profile is active, so the operation is refused. A guard that defaulted to
 * "allowed" would reintroduce exactly the problem it exists to prevent.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DevOnlyGuard {

    private final Environment environment;

    /** @return {@code true} only when the {@code dev} profile is active. */
    public boolean isDevProfile() {
        return environment != null && environment.acceptsProfiles(Profiles.of("dev"));
    }

    /**
     * Refuse the call unless the {@code dev} profile is active.
     *
     * @param operation human-readable name of the operation, used in the log and the error
     * @throws ForbiddenException (HTTP 403) when the profile is not {@code dev}
     */
    public void requireDevProfile(String operation) {
        if (!isDevProfile()) {
            log.warn("Rejected dev-only operation outside the dev profile: {}", operation);
            throw new ForbiddenException(operation + " 仅在开发环境可用");
        }
    }
}