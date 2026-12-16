package com.flight.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Unified ID card / certificate number validation logic.
 *
 * Validation rules differ by ticketType:
 * - ADULT: 15-digit or 18-digit Chinese ID card number
 * - CHILD/INFANT: generic certificate number (6-20 alphanumeric chars),
 *   supports birth certificate, household register, etc.
 */
public final class IdCardValidator {

    private IdCardValidator() {
    }

    /** 18-digit Chinese ID card: region(6) + year(4, 19xx/20xx) + month(2) + day(2) + seq(3) + check(1, digit or X) */
    private static final Pattern ADULT_ID_CARD_18 = Pattern.compile(
        "^[1-9]\\d{5}(19|20)\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx]$");

    /** 15-digit legacy Chinese ID card: region(6) + year(2) + month(2) + day(2) + seq(3) */
    private static final Pattern ADULT_ID_CARD_15 = Pattern.compile(
        "^[1-9]\\d{7}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}$");

    /** Generic certificate number for CHILD/INFANT: 6-20 alphanumeric chars (birth cert, household register, etc.) */
    private static final Pattern CHILD_INFANT_CERT = Pattern.compile(
        "^[A-Za-z0-9]{6,20}$");

    /** Offset of the birth-date segment in both card formats (region digits come first). */
    private static final int BIRTH_DATE_OFFSET = 6;

    /** Year segment length: 4 digits on 18-digit cards, 2 digits on 15-digit cards. */
    private static final int YEAR_LEN_18 = 4;
    private static final int YEAR_LEN_15 = 2;

    /** Century implied by 15-digit cards, which only carry a 2-digit year. */
    private static final int LEGACY_CENTURY = 1900;

    private static final int MONTH_LEN = 2;
    private static final int DAY_LEN = 2;

    private static final int MIN_MONTH = 1;
    private static final int MAX_MONTH = 12;
    private static final int FEBRUARY = 2;

    /** Days in each month of a non-leap year, indexed by month - 1. */
    private static final int[] DAYS_IN_MONTH = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
    private static final int FEBRUARY_LEAP_DAYS = 29;
    private static final int LEAP_CYCLE = 4;
    private static final int CENTURY = 100;
    private static final int LEAP_CYCLE_CENTURY = 400;

    /**
     * Validate idCard against the rule matching the given ticketType.
     * @param idCard the ID card / certificate number to validate
     * @param ticketType "ADULT", "CHILD", or "INFANT"; null defaults to "ADULT"
     * @return true if valid
     */
    public static boolean validate(String idCard, String ticketType) {
        if (idCard == null || idCard.isBlank()) {
            return false;
        }
        String type = (ticketType == null) ? "ADULT" : ticketType.toUpperCase(Locale.ROOT);
        switch (type) {
            case "CHILD":
            case "INFANT":
                return CHILD_INFANT_CERT.matcher(idCard).matches();
            case "ADULT":
            default:
                if (ADULT_ID_CARD_18.matcher(idCard).matches()) {
                    return hasRealBirthDate(idCard, YEAR_LEN_18);
                }
                if (ADULT_ID_CARD_15.matcher(idCard).matches()) {
                    return hasRealBirthDate(idCard, YEAR_LEN_15);
                }
                return false;
        }
    }

    /**
     * The patterns above bound the day to 01-31, which still admits dates that
     * never existed (Feb 30, Apr 31, Feb 29 in a non-leap year). Such a birth
     * date cannot belong to a real person, so the number is a typo.
     *
     * @param idCard  the ID card number, already matched against a length pattern
     * @param yearLen 4 for 18-digit cards, 2 for 15-digit cards (century implied)
     */
    private static boolean hasRealBirthDate(String idCard, int yearLen) {
        int yearEnd = BIRTH_DATE_OFFSET + yearLen;
        int year = Integer.parseInt(idCard.substring(BIRTH_DATE_OFFSET, yearEnd));
        if (yearLen == YEAR_LEN_15) {
            year += LEGACY_CENTURY;
        }
        int monthEnd = yearEnd + MONTH_LEN;
        int dayEnd = monthEnd + DAY_LEN;
        int month = Integer.parseInt(idCard.substring(yearEnd, monthEnd));
        int day = Integer.parseInt(idCard.substring(monthEnd, dayEnd));
        if (month < MIN_MONTH || month > MAX_MONTH || day < 1) {
            return false;
        }
        boolean leap = (year % LEAP_CYCLE == 0 && year % CENTURY != 0) || year % LEAP_CYCLE_CENTURY == 0;
        int maxDay = (month == FEBRUARY && leap) ? FEBRUARY_LEAP_DAYS : DAYS_IN_MONTH[month - 1];
        return day <= maxDay;
    }

    /**
     * Get the error message for a failed validation.
     * @param ticketType "ADULT", "CHILD", or "INFANT"; null defaults to "ADULT"
     * @return human-readable error message in Chinese
     */
    public static String getErrorMessage(String ticketType) {
        String type = (ticketType == null) ? "ADULT" : ticketType.toUpperCase(Locale.ROOT);
        switch (type) {
            case "CHILD":
            case "INFANT":
                return "证件号格式不正确，请输入6-20位字母或数字";
            case "ADULT":
            default:
                return "身份证号格式不正确";
        }
    }
}
