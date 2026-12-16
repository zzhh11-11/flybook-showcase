package com.flight.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/**
 * 发送邮箱验证码请求。
 */
public record SendCodeRequest(
        @NotBlank @Email String email
) {
}
