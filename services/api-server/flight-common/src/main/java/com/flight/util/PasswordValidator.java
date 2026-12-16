package com.flight.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public final class PasswordValidator {

    private static final int MIN_LENGTH = 8;
    private static final int BONUS_LENGTH_MEDIUM = 12;
    private static final int BONUS_LENGTH_LONG = 16;
    private static final int SCORE_PER_RULE = 20;
    private static final int BONUS_SCORE = 10;
    private static final int MAX_SCORE = 100;
    private static final int MIN_SCORE = 0;
    private static final int WEAK_THRESHOLD = 30;
    private static final int MEDIUM_THRESHOLD = 60;
    private static final int STRONG_THRESHOLD = 80;
    private static final Pattern UPPERCASE_PATTERN = Pattern.compile("[A-Z]");
    private static final Pattern LOWERCASE_PATTERN = Pattern.compile("[a-z]");
    private static final Pattern DIGIT_PATTERN = Pattern.compile("[0-9]");
    private static final Pattern SPECIAL_CHAR_PATTERN = Pattern.compile("[!@#$%^&*()_+\\-=\\[\\]{};':\"\\\\|,.<>\\/?]");

    private PasswordValidator() {
    }

    public static ValidationResult validate(String password) {
        List<String> errors = new ArrayList<>();
        int score = 0;

        if (password == null || password.isEmpty()) {
            errors.add("密码不能为空");
            return new ValidationResult(false, 0, "WEAK", errors);
        }

        if (password.length() < MIN_LENGTH) {
            errors.add("密码至少需要 " + MIN_LENGTH + " 个字符");
        } else {
            score += SCORE_PER_RULE;
        }

        if (!UPPERCASE_PATTERN.matcher(password).find()) {
            errors.add("密码需要包含至少一个大写字母");
        } else {
            score += SCORE_PER_RULE;
        }

        if (!LOWERCASE_PATTERN.matcher(password).find()) {
            errors.add("密码需要包含至少一个小写字母");
        } else {
            score += SCORE_PER_RULE;
        }

        if (!DIGIT_PATTERN.matcher(password).find()) {
            errors.add("密码需要包含至少一个数字");
        } else {
            score += SCORE_PER_RULE;
        }

        if (!SPECIAL_CHAR_PATTERN.matcher(password).find()) {
            errors.add("密码需要包含至少一个特殊字符 (!@#$%^&* 等)");
        } else {
            score += SCORE_PER_RULE;
        }

        if (password.length() > BONUS_LENGTH_MEDIUM) {
            score += BONUS_SCORE;
        }

        if (password.length() > BONUS_LENGTH_LONG) {
            score += BONUS_SCORE;
        }

        score = Math.min(MAX_SCORE, Math.max(MIN_SCORE, score));

        String strength = determineStrength(score);
        boolean valid = errors.isEmpty();

        return new ValidationResult(valid, score, strength, errors);
    }

    private static String determineStrength(int score) {
        if (score <= WEAK_THRESHOLD) {
            return "WEAK";
        } else if (score <= MEDIUM_THRESHOLD) {
            return "MEDIUM";
        } else if (score <= STRONG_THRESHOLD) {
            return "STRONG";
        } else {
            return "VERY_STRONG";
        }
    }

    public static class ValidationResult {
        private final boolean valid;
        private final int score;
        private final String strength;
        private final List<String> errors;

        public ValidationResult(boolean valid, int score, String strength, List<String> errors) {
            this.valid = valid;
            this.score = score;
            this.strength = strength;
            this.errors = errors != null ? new ArrayList<>(errors) : new ArrayList<>();
        }

        public boolean isValid() {
            return valid;
        }

        public int getScore() {
            return score;
        }

        public String getStrength() {
            return strength;
        }

        public List<String> getErrors() {
            return Collections.unmodifiableList(errors);
        }
    }
}