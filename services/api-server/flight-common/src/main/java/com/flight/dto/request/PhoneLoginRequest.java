package com.flight.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 手机号 + 短信验证码登录请求 DTO。
 *
 * <p>用于「手机号验证码登录」接口的请求参数校验。</p>
 */
@Data
public class PhoneLoginRequest {

    /**
     * 手机号，必须为 11 位中国大陆手机号。
     */
    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    /**
     * 短信验证码。
     */
    @NotBlank(message = "验证码不能为空")
    private String code;
}
