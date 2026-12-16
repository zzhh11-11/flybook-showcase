package com.flight.dto.request;

import com.flight.dto.validator.AtLeastOneContact;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 用户注册请求 DTO。
 *
 * <p>支持两种注册方式：</p>
 * <ul>
 *     <li>邮箱注册：提供 {@code email} + {@code verifyCode}（邮箱验证码）</li>
 *     <li>手机号注册：提供 {@code phone} + {@code phoneVerifyCode}（短信验证码）</li>
 * </ul>
 *
 * <p>邮箱和手机号至少需要填写一项，由类级校验注解 {@link AtLeastOneContact} 强制保证。</p>
 */
@Data
@AtLeastOneContact
public class RegisterRequest {

    /**
     * 用户名。
     */
    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 50, message = "用户名长度3-50位")
    @Pattern(regexp = "^[a-zA-Z0-9_]{3,50}$", message = "用户名只能包含字母、数字、下划线，长度3-50字符")
    private String username;

    /**
     * 密码。
     */
    @NotBlank(message = "密码不能为空")
    @Size(min = 8, max = 100, message = "密码长度8-100位")
    private String password;

    /**
     * 真实姓名（可选）。
     */
    private String realName;

    /**
     * 手机号（与 email 至少一项非空）。
     * 若填写，必须为 11 位中国大陆手机号。
     */
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    /**
     * 邮箱（与 phone 至少一项非空）。
     * 若填写，必须符合邮箱格式。
     */
    @Email(message = "邮箱格式不正确")
    private String email;

    /**
     * 身份证号（可选）。
     */
    private String idCard;

    /**
     * 邮箱验证码（邮箱注册时使用，校验逻辑在 service 层完成）。
     * 与 {@link #phoneVerifyCode} 二选一，由 service 层根据注册方式校验必填性。
     */
    private String verifyCode;

    /**
     * 手机短信验证码（手机号注册时使用，可选字段，校验逻辑在 service 层完成）。
     */
    private String phoneVerifyCode;
}
