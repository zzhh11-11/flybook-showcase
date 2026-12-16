package com.flight.security;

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
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Dev-profile-only initializer that auto-generates a JWT signing secret
 * when no explicit value is configured.
 *
 * <p>Why this exists: the previous dev default
 * ({@code devSecretKeyForLocalDevelopmentOnlyMin256Bits!}) is a PUBLIC
 * string committed in version control, which means any environment
 * that accidentally inherits it (e.g. an operator who forgets to set
 * the secret in a non-dev profile) is forgeable. This initializer
 * replaces that with a random secret that is:</p>
 *
 * <ul>
 *   <li>Generated with {@link SecureRandom} (32 bytes → 256 bits after
 *       base64 encoding, satisfying the HS256 minimum)</li>
 *   <li>Persisted to {@code ${user.home}/.flight-booking/dev-jwt-secret}
 *       so the same secret is reused across the api-gateway and the
 *       api-server in a typical local dev setup</li>
 *   <li>Owner-readable / owner-writable on POSIX file systems
 *       (Windows ignores POSIX perms — the file ends up under the
 *       user's profile, which is already account-isolated)</li>
 * </ul>
 *
 * <p>The initializer is a no-op in non-dev profiles and when an
 * explicit {@code JWT_SECRET} / {@code jwt.secret} property is
 * already present, so production deploys are unaffected.</p>
 *
 * <p>Registered via
 * {@code META-INF/spring/org.springframework.boot.env.EnvironmentPostProcessor.imports}
 * so it runs before {@code @Value} resolution.</p>
 */
public class DevSecretInitializer implements EnvironmentPostProcessor {

    private static final Logger LOG = LoggerFactory.getLogger(DevSecretInitializer.class);

    private static final Set<PosixFilePermission> OWNER_ONLY_PERMS =
            PosixFilePermissions.fromString("rw-------");

    private static final SecureRandom SECURE_RANDOM;

    static {
        SecureRandom sr;
        try {
            sr = SecureRandom.getInstanceStrong();
        } catch (NoSuchAlgorithmException e) {
            sr = new SecureRandom();
        }
        SECURE_RANDOM = sr;
    }

    static final String DEFAULT_SECRET_FILE_PATH =
            System.getProperty("user.home") + "/.flight-booking/dev-jwt-secret";

    static final String DEV_PROFILE = "dev";

    static final int MIN_SECRET_LENGTH = 32;

    static final int SECRET_BYTES = 32; // 256 bits

    /** Override hook for tests. The static {@link #DEFAULT_SECRET_FILE_PATH} */
    static volatile String secretFileOverride;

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
            // addFirst: this property source wins over the .yml files so
            // application.yml's ${JWT_SECRET:} default can never override
            // the auto-generated value in dev.
            env.getPropertySources().addFirst(
                    new MapPropertySource("dev-jwt-secret", map));
            LOG.warn("[DEV ONLY] JWT secret auto-generated and stored at {} "
                    + "(set JWT_SECRET env var to override).", resolveSecretFile());
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to set up dev JWT secret at " + resolveSecretFile()
                            + ". Set JWT_SECRET manually or fix the file system permissions.",
                    e);
        }
    }

    /**
     * Read existing secret from the file or generate a new one. Visible
     * for testing.
     */
    String readOrGenerateSecret() throws java.io.IOException {
        Path path = Paths.get(resolveSecretFile());
        if (Files.exists(path)) {
            String existing = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (existing.length() >= MIN_SECRET_LENGTH) {
                return existing;
            }
            LOG.warn("Existing dev JWT secret file is too short ({} chars); "
                    + "regenerating.", existing.length());
        }

        byte[] randomBytes = new byte[SECRET_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);
        String secret = Base64.getEncoder().encodeToString(randomBytes);

        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, secret, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        tryRestrictPermissions(path);
        LOG.warn("[DEV ONLY] New JWT secret generated and persisted to {}. "
                + "Do NOT log the secret value in production.", resolveSecretFile());
        return secret;
    }

    static String resolveSecretFile() {
        return secretFileOverride != null
                ? secretFileOverride
                : DEFAULT_SECRET_FILE_PATH;
    }

    private static void tryRestrictPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_ONLY_PERMS);
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Windows or filesystem without POSIX permission support.
            // The file still lives under the user's home/profile, which
            // is account-isolated on those platforms.
        }
    }

    private static boolean isDevProfileActive(ConfigurableEnvironment env) {
        for (String profile : env.getActiveProfiles()) {
            if (DEV_PROFILE.equalsIgnoreCase(profile.trim())) {
                return true;
            }
        }
        // Also check the spring.profiles.active property, which is set
        // before EnvironmentPostProcessor runs (e.g. via -Dspring.profiles.active=dev).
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
        // Treat an explicitly set env var or property as "operator chose this".
        // Env-var lookup goes first because Spring binds JWT_SECRET → jwt.secret
        // only after property resolution, which happens after we run.
        if (System.getenv("JWT_SECRET") != null && !System.getenv("JWT_SECRET").isEmpty()) {
            return true;
        }
        if (System.getProperty("jwt.secret") != null
                && !System.getProperty("jwt.secret").isEmpty()) {
            return true;
        }
        return env.getProperty("jwt.secret") != null;
    }
}