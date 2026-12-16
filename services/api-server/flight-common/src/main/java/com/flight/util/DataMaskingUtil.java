package com.flight.util;

/**
 * 数据脱敏工具类
 * 身份证/手机号/邮箱等敏感信息在日志和 API 返回中脱敏
 */
public final class DataMaskingUtil {

    private static final int PHONE_MIN_LENGTH = 7;
    private static final int ID_CARD_MIN_LENGTH = 10;
    private static final int PHONE_PREFIX_LENGTH = 3;
    private static final int PHONE_SUFFIX_LENGTH = 4;
    private static final int ID_CARD_PREFIX_LENGTH = 6;
    private static final int ID_CARD_SUFFIX_LENGTH = 4;
    private static final int EMAIL_PREFIX_MIN_LENGTH = 1;
    private static final String MASK_ASTERISKS = "****";

    private DataMaskingUtil() {
    }

    /**
     * 手机号脱敏: 138****1234
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < PHONE_MIN_LENGTH) {
            return phone;
        }
        return phone.substring(0, PHONE_PREFIX_LENGTH) + MASK_ASTERISKS
                + phone.substring(phone.length() - PHONE_SUFFIX_LENGTH);
    }

    /**
     * 身份证脱敏: 110101****1234
     */
    public static String maskIdCard(String idCard) {
        if (idCard == null || idCard.length() < ID_CARD_MIN_LENGTH) {
            return idCard;
        }
        return idCard.substring(0, ID_CARD_PREFIX_LENGTH) + MASK_ASTERISKS
                + idCard.substring(idCard.length() - ID_CARD_SUFFIX_LENGTH);
    }

    /**
     * 邮箱脱敏: t***@example.com
     */
    public static String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return email;
        }
        int atIndex = email.indexOf("@");
        String prefix = email.substring(0, atIndex);
        if (prefix.length() <= EMAIL_PREFIX_MIN_LENGTH) {
            return email;
        }
        return prefix.charAt(0) + MASK_ASTERISKS + email.substring(atIndex);
    }

    /**
     * 姓名脱敏: 张*
     */
    public static String maskName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        if (name.length() == 1) {
            return name;
        }
        return name.charAt(0) + "*".repeat(name.length() - 1);
    }
}
