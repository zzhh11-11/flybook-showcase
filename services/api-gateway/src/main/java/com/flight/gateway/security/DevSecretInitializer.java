package com.flight.gateway.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Dev-profile-only initializer for the API gateway. Mirrors
 * {@code com.flight.security.DevSecretInitializer} on the api-server
 * side so the gateway and the backend agree on the same JWT signing
 * secret in local dev.
 *
 * <p>See the api-server-side class for the full rationale. The class
 * is intentionally duplicated rather than extracted to a shared module
 * to keep the gateway's dependency graph minimal (it does not currently
 * depend on {@code flight-security}).</p>
 *
 * <p>Registered via
 * {@code META-INF/spring/org.springframework.boot.env.EnvironmentPostProcessor.imports}
 * so it runs before {@code @Value} resolution.</p>
 */
public class DevSecretInitializer implements EnvironmentPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(DevSecretInitializer.class);

    static final String DEFAULT_SECRET_FILE_PATH =
            System.getProperty("user.home") + "/.flight-booking/dev-jwt-secret";

    static final String DEV_PROFILE = "dev";
    static final int MIN_SECRET_LENGTH = 32;
    static final int SECRET_BYTES = 32; // 256 bits

    private static final Set<PosixFilePermission> OWNER_ONLY_PERMS =
            PosixFilePermissions.fromString("rw-------");

    /**
     * Override hook for tests. See the api-server version for rationale.
     */
    static volatile String secretFileOverride = null;

    static String resolveSecretFile() {
        return secretFileOverride != null
                ? secretFileOverride
                : DEFAULT_SECRET_FILE_PATH;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
        if (!isDevProfileActive(env)) {
            return;
        }
        if (hasExplicitSecret(env)) {
            return;
        }

        try {
            String secret = readOrGenerateSecret();
            Map<String, Object> map = new HashMap<>();
            map.put("jwt.secret", secret);
            env.getPropertySources().addFirst(
                    new MapPropertySource("dev-jwt-secret", map));
            log.warn("[DEV ONLY] Gateway JWT secret auto-generated and stored at {} "
                    + "(set GATEWAY_JWT_SECRET / JWT_SECRET env var to override).",
                    resolveSecretFile());
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to set up dev JWT secret at " + resolveSecretFile()
                            + ". Set GATEWAY_JWT_SECRET manually or fix the file system permissions.",
                    e);
        }
    }

    String readOrGenerateSecret() throws java.io.IOException {
        Path path = Paths.get(resolveSecretFile());
        if (Files.exists(path)) {
            String existing = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (existing.length() >= MIN_SECRET_LENGTH) {
                return existing;
            }
            log.warn("Existing dev JWT secret file is too short ({} chars); "
                    + "regenerating.", existing.length());
        }

        byte[] randomBytes = new byte[SECRET_BYTES];
        new SecureRandom().nextBytes(randomBytes);
        String secret = Base64.getEncoder().encodeToString(randomBytes);

        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, secret, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        tryRestrictPermissions(path);
        log.warn("[DEV ONLY] New JWT secret generated and persisted to {}. "
                + "Do NOT log the secret value in production.", resolveSecretFile());
        return secret;
    }

    private static void tryRestrictPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_ONLY_PERMS);
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Windows or filesystem without POSIX permission support.
        }
    }

    private static boolean isDevProfileActive(ConfigurableEnvironment env) {
        for (String profile : env.getActiveProfiles()) {
            if (DEV_PROFILE.equalsIgnoreCase(profile.trim())) {
                return true;
            }
        }
        String prop = env.getProperty("spring.profiles.active");
        if (prop != null) {
            for (String p : prop.split(",")) {
                if (DEV_PROFILE.equalsIgnoreCase(p.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasExplicitSecret(ConfigurableEnvironment env) {
        // Either GATEWAY_JWT_SECRET (preferred on the gateway) or the
        // generic JWT_SECRET is honored as an explicit override.
        if (System.getenv("GATEWAY_JWT_SECRET") != null
                && !System.getenv("GATEWAY_JWT_SECRET").isEmpty()) {
            return true;
        }
        if (System.getenv("JWT_SECRET") != null
                && !System.getenv("JWT_SECRET").isEmpty()) {
            return true;
        }
        if (System.getProperty("jwt.secret") != null
                && !System.getProperty("jwt.secret").isEmpty()) {
            return true;
        }
        return env.getProperty("jwt.secret") != null;
    }
}