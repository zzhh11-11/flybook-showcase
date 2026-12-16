package com.flight.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 忘记密码 — 发送验证码请求 DTO。
 *
 * <p>邮箱与手机号至少填写一项。controller 层做兜底校验。</p>
 */
@Data
public class ForgotPasswordRequest {

    @Email(message = "邮箱格式不正确")
    private String email;

    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;
}
