package com.flight.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 发送短信验证码请求 DTO。
 *
 * <p>用于「发送短信验证码」接口的请求参数校验。</p>
 *
 * <p>{@code scene} 字段为枚举类型 {@link SmsScene}，可选值：</p>
 * <ul>
 *     <li>{@code LOGIN} — 登录场景（默认）</li>
 *     <li>{@code REGISTER} — 注册场景</li>
 *     <li>{@code RESET} — 重置密码场景</li>
 * </ul>
 */
@Data
public class SendSmsCodeRequest {

    /**
     * 手机号，必须为 11 位中国大陆手机号。
     */
    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    /**
     * 短信场景，枚举类型 {@link SmsScene}，默认 LOGIN。
     */
    @NotNull(message = "场景不能为空")
    private SmsScene scene = SmsScene.LOGIN;
}
