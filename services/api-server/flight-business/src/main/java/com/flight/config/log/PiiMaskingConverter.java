package com.flight.config.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;
import com.flight.util.PiiMasker;

/**
 * Logback Converter that automatically masks PII in log messages.
 *
 * Usage in logback.xml:
 * <pre>
 * &lt;converter class="com.flight.config.log.PiiMaskingConverter"/&gt;
 * </pre>
 *
 * Then use in pattern:
 * <pre>
 * %pii(%msg)
 * </pre>
 *
 * Supported PII types:
 * - Chinese ID card numbers
 * - Phone numbers
 * - Email addresses
 * - Credit card numbers
 * - Passport numbers
 * - IP addresses
 * - Passwords/tokens
 *
 * @author Flight Booking System Security Team
 * @version V8.9
 */
public class PiiMaskingConverter extends CompositeConverter<ILoggingEvent> {

    @Override
    protected String transform(ILoggingEvent event, String in) {
        if (in == null || in.isEmpty()) {
            return in;
        }

        // Apply PII masking
        String masked = PiiMasker.mask(in);

        // Additional context-aware masking for common log patterns
        masked = maskStackTrace(masked);
        masked = maskSqlStatements(masked);

        return masked;
    }

    /**
     * Mask sensitive data in stack traces
     */
    private String maskStackTrace(String input) {
        // Remove file paths that might contain sensitive info
        String result = input;

        // Mask file paths with user info (e.g., /home/user/... -> /home/***/...)
        result = result.replaceAll("/home/[^/]+/", "/home/***/");
        result = result.replaceAll("C:\\\\Users\\\\[^\\\\]+", "C:\\\\Users\\\\***");
        result = result.replaceAll("/Users/[^/]+/", "/Users/***/");

        // Mask database connection strings
        result = result.replaceAll("jdbc:[^@]+@[^:]+:[^/]+", "jdbc:***@***");
        result = result.replaceAll("password=[^;\\s]+", "password=***");

        return result;
    }

    /**
     * Mask sensitive data in SQL statements
     */
    private String maskSqlStatements(String input) {
        // Mask SQL parameter values
        String result = input;

        // Mask values after WHERE clause
        result = result.replaceAll(
                "(?i)(WHERE|AND|OR)\\s+\\w+\\s*=\\s*'[^']+'",
                "$1 ***='***'"
        );

        // Mask INSERT VALUES
        result = result.replaceAll(
                "(?i)VALUES\\s*\\([^)]+\\)",
                "VALUES (***)"
        );

        // Mask password in SQL
        result = result.replaceAll(
                "(?i)password['\"\\s]*=['\"\\s]*[^'\"\\s,;)]+",
                "password=***"
        );

        return result;
    }
}
