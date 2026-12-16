package com.flight.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PII (Personally Identifiable Information) Masking Utility
 *
 * Provides comprehensive data masking for sensitive information in:
 * - Log messages
 * - JSON responses
 * - Audit logs
 * - Error messages
 *
 * Supported PII types:
 * - Chinese ID card numbers (18-digit)
 * - Phone numbers (Chinese mobile: 1[3-9]xxxxxxxxx)
 * - Email addresses
 * - Credit card numbers
 * - Passport numbers
 * - IP addresses
 * - Real names
 * - Passwords/tokens/secrets
 * - Bank account numbers
 * - Physical addresses
 *
 * @author Flight Booking System Security Team
 * @version V8.9
 */
public final class PiiMasker {

    private static final Logger LOG = LoggerFactory.getLogger(PiiMasker.class);

    // ==================== Magic Numbers ====================
    private static final int CARD_MIN_LENGTH = 13;
    private static final int CARD_MAX_LENGTH = 19;
    private static final int EMAIL_PREFIX_MIN_LENGTH = 2;
    private static final int COMPACT_MASK_PREFIX_LENGTH = 3;
    private static final int COMPACT_MASK_SUFFIX_LENGTH = 4;
    private static final int COMPACT_MASK_CARD_PREFIX_LENGTH = 4;
    private static final int COMPACT_MASK_CARD_SUFFIX_LENGTH = 4;
    private static final int COMPACT_MASK_PASSPORT_PREFIX_LENGTH = 1;
    private static final int COMPACT_MASK_PASSPORT_SUFFIX_LENGTH = 1;
    private static final int MAX_MESSAGE_LENGTH = 200;

    // ==================== Regex Patterns ====================

    /** Chinese ID card: 18 digits (15 digits for older IDs) */
    private static final Pattern ID_CARD_PATTERN =
            Pattern.compile("\\b[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx]\\b");

    private static final Pattern ID_CARD_15_PATTERN =
            Pattern.compile("\\b[1-9]\\d{5}\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}\\b");

    /** Chinese mobile phone: 11 digits starting with 1[3-9] */
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("\\b1[3-9]\\d{9}\\b");

    /** Email address */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");

    /** Credit/debit card numbers (16-19 digits) */
    private static final Pattern CREDIT_CARD_PATTERN =
            Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");

    /** Chinese passport: E or G followed by 7-8 digits */
    private static final Pattern PASSPORT_PATTERN =
            Pattern.compile("\\b[EG]\\d{7,8}\\b");

    /** IPv4 address */
    private static final Pattern IPV4_PATTERN =
            Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    /** IPv6 address (simplified) */
    private static final Pattern IPV6_PATTERN =
            Pattern.compile("\\b(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}\\b");

    /** Bank account numbers (16-19 digits) */
    private static final Pattern BANK_ACCOUNT_PATTERN =
            Pattern.compile("\\b\\d{16,19}\\b");

    /** Password field patterns */
    private static final Pattern PASSWORD_KEY_VALUE_PATTERN =
            Pattern.compile("(?i)(\"(?:password|passwd|pwd|secret|token|apiKey|apikey|auth|credential)\"\\s*:\\s*\")[^\"]+\"");

    private static final Pattern PASSWORD_URL_PATTERN =
            Pattern.compile("(?i)(password|passwd|pwd|secret|token)=[^&\\s,]+");

    // ==================== Masking Constants ====================

    private static final String MASK_ID_CARD = "[ID_CARD_REDACTED]";
    private static final String MASK_PHONE = "[PHONE_REDACTED]";
    private static final String MASK_EMAIL = "[EMAIL_REDACTED]";
    private static final String MASK_CARD = "[CARD_REDACTED]";
    private static final String MASK_PASSPORT = "[PASSPORT_REDACTED]";
    private static final String MASK_IP = "[IP_REDACTED]";
    private static final String MASK_BANK_ACCOUNT = "[ACCOUNT_REDACTED]";
    private static final String MASK_PASSWORD = "$1\"***\"";

    private PiiMasker() {
        // Utility class, prevent instantiation
    }

    // ==================== Core Masking Methods ====================

    /**
     * Mask all PII in a string.
     * Order: ID Card > Phone > Email > Card > Passport > IP > Bank Account
     */
    public static String mask(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }

        String result = input;

        // Apply masking in order of priority (most specific first)
        result = maskIdCards(result);
        result = maskPhones(result);
        result = maskEmails(result);
        result = maskCreditCards(result);
        result = maskPassports(result);
        result = maskIps(result);
        result = maskBankAccounts(result);
        result = maskPasswords(result);

        return result;
    }

    /**
     * Mask PII in a string, preserving original length markers
     */
    public static String maskCompact(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }

        String result = input;
        result = maskIdCardsCompact(result);
        result = maskPhonesCompact(result);
        result = maskEmailsCompact(result);
        result = maskCreditCardsCompact(result);
        result = maskPassportsCompact(result);

        return result;
    }

    // ==================== Individual Masking Methods ====================

    /**
     * Mask Chinese ID card numbers (18-digit and 15-digit)
     */
    public static String maskIdCards(String input) {
        if (input == null) {
            return null;
        }
        String result = ID_CARD_PATTERN.matcher(input).replaceAll(MASK_ID_CARD);
        return ID_CARD_15_PATTERN.matcher(result).replaceAll(MASK_ID_CARD);
    }

    /**
     * Mask Chinese ID card, keeping first 3 and last 4 digits
     */
    public static String maskIdCardsCompact(String input) {
        if (input == null) {
            return null;
        }
        return ID_CARD_PATTERN.matcher(input).replaceAll(match ->
                compactMask(match.group(), COMPACT_MASK_PREFIX_LENGTH, COMPACT_MASK_SUFFIX_LENGTH, MASK_ID_CARD));
    }

    /**
     * Mask phone numbers
     */
    public static String maskPhones(String input) {
        if (input == null) {
            return null;
        }
        return PHONE_PATTERN.matcher(input).replaceAll(MASK_PHONE);
    }

    /**
     * Mask phone numbers, keeping first 3 and last 4 digits
     */
    public static String maskPhonesCompact(String input) {
        if (input == null) {
            return null;
        }
        return PHONE_PATTERN.matcher(input).replaceAll(match ->
                compactMask(match.group(), COMPACT_MASK_PREFIX_LENGTH, COMPACT_MASK_SUFFIX_LENGTH, MASK_PHONE));
    }

    /**
     * Mask email addresses
     */
    public static String maskEmails(String input) {
        if (input == null) {
            return null;
        }
        return EMAIL_PATTERN.matcher(input).replaceAll(MASK_EMAIL);
    }

    /**
     * Mask email, keeping first 2 characters and domain
     */
    public static String maskEmailsCompact(String input) {
        if (input == null) {
            return null;
        }
        return EMAIL_PATTERN.matcher(input).replaceAll(match -> {
            String email = match.group();
            int atIndex = email.indexOf('@');
            if (atIndex > EMAIL_PREFIX_MIN_LENGTH) {
                return email.substring(0, EMAIL_PREFIX_MIN_LENGTH) + "***" + email.substring(atIndex);
            }
            return MASK_EMAIL;
        });
    }

    /**
     * Mask credit/debit card numbers
     */
    public static String maskCreditCards(String input) {
        if (input == null) {
            return null;
        }
        return CREDIT_CARD_PATTERN.matcher(input).replaceAll(match -> {
            String card = match.group().replaceAll("[ -]", "");
            if (card.length() >= CARD_MIN_LENGTH && card.length() <= CARD_MAX_LENGTH && card.matches("\\d+")) {
                return MASK_CARD;
            }
            return match.group();
        });
    }

    /**
     * Mask credit card, keeping first 4 and last 4 digits
     */
    public static String maskCreditCardsCompact(String input) {
        if (input == null) {
            return null;
        }
        return CREDIT_CARD_PATTERN.matcher(input).replaceAll(match -> {
            String card = match.group().replaceAll("[ -]", "");
            if (card.length() >= CARD_MIN_LENGTH && card.length() <= CARD_MAX_LENGTH && card.matches("\\d+")) {
                return compactMask(card, COMPACT_MASK_CARD_PREFIX_LENGTH, COMPACT_MASK_CARD_SUFFIX_LENGTH, MASK_CARD);
            }
            return match.group();
        });
    }

    /**
     * Mask passport numbers
     */
    public static String maskPassports(String input) {
        if (input == null) {
            return null;
        }
        return PASSPORT_PATTERN.matcher(input).replaceAll(MASK_PASSPORT);
    }

    /**
     * Mask passport, keeping first and last digit
     */
    public static String maskPassportsCompact(String input) {
        if (input == null) {
            return null;
        }
        return PASSPORT_PATTERN.matcher(input).replaceAll(match ->
                compactMask(match.group(), COMPACT_MASK_PASSPORT_PREFIX_LENGTH,
                        COMPACT_MASK_PASSPORT_SUFFIX_LENGTH, MASK_PASSPORT));
    }

    /**
     * Mask IP addresses (v4 and v6)
     */
    public static String maskIps(String input) {
        if (input == null) {
            return null;
        }
        String result = IPV6_PATTERN.matcher(input).replaceAll(MASK_IP);
        return IPV4_PATTERN.matcher(result).replaceAll(MASK_IP);
    }

    /**
     * Mask bank account numbers
     */
    public static String maskBankAccounts(String input) {
        if (input == null) {
            return null;
        }
        return BANK_ACCOUNT_PATTERN.matcher(input).replaceAll(MASK_BANK_ACCOUNT);
    }

    /**
     * Mask bank account, keeping first 4 and last 4 digits
     */
    public static String maskBankAccountsCompact(String input) {
        if (input == null) {
            return null;
        }
        return BANK_ACCOUNT_PATTERN.matcher(input).replaceAll(match ->
                compactMask(match.group(), COMPACT_MASK_CARD_PREFIX_LENGTH,
                        COMPACT_MASK_CARD_SUFFIX_LENGTH, MASK_BANK_ACCOUNT));
    }

    /**
     * Mask password/key-value pairs in JSON or plain text
     */
    public static String maskPasswords(String input) {
        if (input == null) {
            return null;
        }
        String result = PASSWORD_KEY_VALUE_PATTERN.matcher(input).replaceAll(MASK_PASSWORD);
        return PASSWORD_URL_PATTERN.matcher(result).replaceAll("$1=***");
    }

    // ==================== User/Passenger Specific Masking ====================

    /**
     * Mask user object fields for logging
     */
    public static String maskUserForLog(Object user) {
        if (user == null) {
            return null;
        }
        try {
            ObjectMapper mapper = new ObjectMapper();
            mapper.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);
            String json = mapper.writeValueAsString(user);
            return mask(maskPasswords(json));
        } catch (Exception e) {
            LOG.warn("Failed to mask user object: {}", e.getMessage());
            return "[USER_OBJECT]";
        }
    }

    /**
     * Mask a map containing user data
     */
    public static Map<String, Object> maskUserData(Map<String, Object> data) {
        if (data == null) {
            return null;
        }

        Map<String, Object> masked = new HashMap<>(data);
        Set<String> piiFields = Set.of(
                "realName", "name", "idCard", "id_card", "phone", "email",
                "idCardNumber", "passport", "address", "bankAccount"
        );

        for (String field : piiFields) {
            if (masked.containsKey(field) && masked.get(field) != null) {
                Object value = masked.get(field);
                masked.put(field, mask(String.valueOf(value)));
            }
        }

        // Always mask password
        masked.put("password", "***");
        masked.put("passwordHash", "***");
        masked.put("token", "***");

        return masked;
    }

    /**
     * Mask passenger information for logging
     */
    public static Map<String, Object> maskPassengerForLog(Map<String, Object> passenger) {
        if (passenger == null) {
            return null;
        }

        Map<String, Object> masked = new HashMap<>(passenger);

        // Mask sensitive fields
        if (masked.containsKey("name")) {
            masked.put("name", maskRealName(String.valueOf(masked.get("name"))));
        }
        if (masked.containsKey("idCard")) {
            masked.put("idCard", maskIdCards(String.valueOf(masked.get("idCard"))));
        }
        if (masked.containsKey("phone")) {
            masked.put("phone", maskPhones(String.valueOf(masked.get("phone"))));
        }

        return masked;
    }

    /**
     * Mask real name, keeping first character
     */
    public static String maskRealName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        if (name.length() == 1) {
            return name;
        }
        return name.charAt(0) + "***";
    }

    // ==================== Audit Log Specific Masking ====================

    /**
     * Mask audit log detail field
     */
    public static String maskAuditDetail(String detail) {
        if (detail == null) {
            return null;
        }
        String masked = mask(detail);
        // Additional audit-specific patterns
        masked = maskAuditAction(masked);
        return masked;
    }

    /**
     * Mask action descriptions in audit logs
     */
    private static String maskAuditAction(String input) {
        // Mask user identifiers in action descriptions
        String result = input;
        // Mask @username patterns
        result = result.replaceAll("@\\w+", "@***");
        // Mask user ID references like "userId: 12345"
        result = result.replaceAll("(?i)(userid|uid|user_id)\\s*:\\s*\\d+", "$1: ***");
        return result;
    }

    /**
     * Mask before/after values in audit logs
     */
    public static String maskAuditChange(String change) {
        if (change == null) {
            return null;
        }
        return maskCompact(change);
    }

    // ==================== Request/Response Masking ====================

    /**
     * Mask sensitive fields in request/response bodies
     */
    public static String maskRequestBody(String body) {
        if (body == null) {
            return null;
        }
        String masked = maskPasswords(body);
        masked = maskIdCards(masked);
        masked = maskPhones(masked);
        masked = maskEmails(masked);
        return masked;
    }

    /**
     * Mask HTTP headers
     */
    public static Map<String, String> maskHeaders(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }

        Map<String, String> masked = new HashMap<>(headers);
        Set<String> sensitiveHeaders = Set.of(
                "Authorization", "X-API-Key", "Cookie", "Set-Cookie",
                "X-Auth-Token", "X-CSRF-Token", "Proxy-Authorization"
        );

        for (String header : sensitiveHeaders) {
            if (masked.containsKey(header)) {
                masked.put(header, "***");
            }
        }

        return masked;
    }

    // ==================== Helper Methods ====================

    /**
     * Create a compact mask preserving some characters
     */
    private static String compactMask(String value, int prefixLen, int suffixLen, String defaultMask) {
        if (value == null || value.length() <= prefixLen + suffixLen) {
            return defaultMask;
        }
        int actualPrefixLen = Math.min(prefixLen, value.length() / 2);
        int actualSuffixLen = Math.min(suffixLen, value.length() / 2);
        return value.substring(0, actualPrefixLen)
                + "***"
                + value.substring(value.length() - actualSuffixLen);
    }

    /**
     * Check if a string contains potential PII
     */
    public static boolean containsPii(String input) {
        if (input == null) {
            return false;
        }
        return ID_CARD_PATTERN.matcher(input).find()
                || PHONE_PATTERN.matcher(input).find()
                || EMAIL_PATTERN.matcher(input).find()
                || CREDIT_CARD_PATTERN.matcher(input).find();
    }

    /**
     * Detect types of PII in a string
     */
    public static Set<String> detectPiiTypes(String input) {
        Set<String> types = new HashSet<>();
        if (input == null) {
            return types;
        }

        if (ID_CARD_PATTERN.matcher(input).find()) {
            types.add("ID_CARD");
        }
        if (PHONE_PATTERN.matcher(input).find()) {
            types.add("PHONE");
        }
        if (EMAIL_PATTERN.matcher(input).find()) {
            types.add("EMAIL");
        }
        if (CREDIT_CARD_PATTERN.matcher(input).find()) {
            types.add("CREDIT_CARD");
        }
        if (PASSPORT_PATTERN.matcher(input).find()) {
            types.add("PASSPORT");
        }
        if (IPV4_PATTERN.matcher(input).find() || IPV6_PATTERN.matcher(input).find()) {
            types.add("IP");
        }

        return types;
    }
}