package com.flight.dto.request;

/**
 * 短信验证码场景类型。
 *
 * <p>用于「发送短信验证码」接口中 {@code scene} 字段，约束合法场景取值。</p>
 */
public enum SmsScene {
    /** 登录 */
    LOGIN,
    /** 注册 */
    REGISTER,
    /** 重置密码 */
    RESET
}
