package com.flight.service;

import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.dysmsapi20170525.models.SendSmsResponse;
import com.aliyun.teaopenapi.models.Config;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * 阿里云短信服务实现（基于新版 dysmsapi20170525 SDK）。
 *
 * <p>仅在非 dev Profile 下激活，且当 {@code sms.provider} 缺省或为 {@code aliyun} 时作为默认实现。
 * 凭证通过 {@code sms.aliyun.access-key-id} 与 {@code sms.aliyun.access-key-secret} 注入，
 * 短信签名与模板通过 {@code sms.aliyun.sign-name} 与 {@code sms.aliyun.template-code} 配置。</p>
 *
 * <p>模板变量约定为 {@code code}（即模板中占位符为 ${code}）。</p>
 *
 * <p>安全说明：AccessKey 内容不会被打印到日志；仅在 dev 模式下才打印验证码本身。
 * 启动时若凭证缺失将以 fail-closed 方式抛出 {@link IllegalStateException} 阻止启动。</p>
 */
@Service
@Slf4j
@Profile("!dev")
@ConditionalOnProperty(name = "sms.provider", havingValue = "aliyun", matchIfMissing = true)
public class AliyunSmsService implements SmsService {

    /** 阿里云短信服务接入点域名。 */
    private static final String ENDPOINT = "dysmsapi.aliyuncs.com";
    /** 阿里云短信调用成功时返回的业务码。 */
    private static final String SUCCESS_CODE = "OK";

    @Value("${sms.aliyun.access-key-id:}")
    private String accessKeyId;

    @Value("${sms.aliyun.access-key-secret:}")
    private String accessKeySecret;

    @Value("${sms.aliyun.sign-name:}")
    private String signName;

    @Value("${sms.aliyun.template-code:}")
    private String templateCode;

    /** 阿里云短信客户端，在 {@link #init()} 中完成初始化。 */
    private Client client;

    /**
     * 启动时校验必要凭证，fail-closed 防止凭证缺失导致短信静默失败。
     *
     * <p>access-key-id 或 access-key-secret 为空时直接抛出异常阻止应用启动。</p>
     */
    @PostConstruct
    void init() {
        if (accessKeyId == null || accessKeyId.isBlank()) {
            throw new IllegalStateException("sms.aliyun.access-key-id 未配置，无法初始化阿里云短信服务（fail-closed）");
        }
        if (accessKeySecret == null || accessKeySecret.isBlank()) {
            throw new IllegalStateException("sms.aliyun.access-key-secret 未配置，无法初始化阿里云短信服务（fail-closed）");
        }
        if (signName == null || signName.isBlank()) {
            throw new IllegalStateException("sms.aliyun.sign-name 未配置，无法初始化阿里云短信服务（fail-closed）");
        }
        if (templateCode == null || templateCode.isBlank()) {
            throw new IllegalStateException("sms.aliyun.template-code 未配置，无法初始化阿里云短信服务（fail-closed）");
        }

        try {
            Config config = new Config()
                    .setAccessKeyId(accessKeyId)
                    .setAccessKeySecret(accessKeySecret)
                    .setEndpoint(ENDPOINT);
            this.client = new Client(config);
            log.info("阿里云短信服务初始化完成，签名={}，模板={}", signName, templateCode);
        } catch (Exception e) {
            throw new IllegalStateException("阿里云短信客户端初始化失败：" + e.getMessage(), e);
        }
    }

    @Override
    public boolean send(String phone, String code) {
        if (phone == null || phone.isBlank()) {
            throw new SmsSendException("手机号为空，无法发送短信");
        }
        if (code == null || code.isBlank()) {
            throw new SmsSendException("验证码为空，无法发送短信");
        }

        // 模板变量名约定为 code，对应模板中的 ${code}
        String templateParam = "{\"code\":\"" + escapeJson(code) + "\"}";

        SendSmsRequest request = new SendSmsRequest()
                .setPhoneNumbers(phone)
                .setSignName(signName)
                .setTemplateCode(templateCode)
                .setTemplateParam(templateParam);

        try {
            SendSmsResponse response = client.sendSms(request);
            String bizCode = response.getBody() == null ? null : response.getBody().getCode();
            String bizMsg = response.getBody() == null ? null : response.getBody().getMessage();

            if (SUCCESS_CODE.equals(bizCode)) {
                // 仅记录手机号与业务码，不记录验证码本身（生产环境）
                log.info("阿里云短信发送成功：to={} bizCode={}", phone, bizCode);
                return true;
            }
            // 业务失败：记录手机号与业务码，抛出异常
            log.error("阿里云短信发送业务失败：to={} bizCode={} bizMsg={}", phone, bizCode, bizMsg);
            throw new SmsSendException("阿里云短信发送失败：" + bizCode + " " + bizMsg);
        } catch (SmsSendException e) {
            throw e;
        } catch (Exception e) {
            log.error("阿里云短信发送异常：to={} 原因={}", phone, e.getMessage());
            throw new SmsSendException("阿里云短信发送异常：" + e.getMessage(), e);
        }
    }

    @Override
    public String getProviderName() {
        return "aliyun";
    }

    /**
     * 简单转义验证码中的特殊字符，避免破坏 JSON 模板变量。
     */
    private String escapeJson(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
