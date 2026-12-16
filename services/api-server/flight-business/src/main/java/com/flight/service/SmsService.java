package com.flight.service;

/**
 * 短信发送服务抽象层。
 *
 * <p>支持多种服务商实现（如控制台日志、阿里云等），具体实现通过 Spring Profile
 * 与 {@code sms.provider} 配置项进行选择。</p>
 *
 * <p>典型用途：发送手机验证码短信。</p>
 */
public interface SmsService {

    /**
     * 发送短信验证码到指定手机号。
     *
     * @param phone 目标手机号（E.164 格式或国内手机号，由实现决定格式要求）
     * @param code  验证码内容（如 6 位数字）
     * @return true 表示短信已被服务商接受（异步投递场景下不代表最终送达）
     */
    boolean send(String phone, String code);

    /**
     * 获取当前短信服务商名称，用于日志记录与诊断。
     *
     * @return 服务商名称（如 "console"、"aliyun"）
     */
    String getProviderName();
}
