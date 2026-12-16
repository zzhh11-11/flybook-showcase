package com.flight.service;

import com.aliyun.dypnsapi20170525.Client;
import com.aliyun.dypnsapi20170525.models.SendSmsVerifyCodeRequest;
import com.aliyun.dypnsapi20170525.models.SendSmsVerifyCodeResponse;
import com.aliyun.teaopenapi.models.Config;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 阿里云号码认证（PNVS）短信服务实现 — 面向个人开发者。
 *
 * <p>基于 dypnsapi20170525 SDK，无需企业认证即可发送短信验证码。
 * 当 {@code sms.provider=pnvs} 时激活。</p>
 *
 * <p>模板变量约定为 {@code code}（即模板中占位符为 ${code}）。</p>
 *
 * <p>安全说明：AccessKey 内容不会被打印到日志；启动时若凭证缺失将以
 * fail-closed 方式抛出 {@link IllegalStateException} 阻止启动。</p>
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "sms.provider", havingValue = "pnvs")
public class PnvSmsService implements SmsService {

    /** 号码认证服务接入点域名。 */
    private static final String ENDPOINT = "dypnsapi.aliyuncs.com";
    /** 调用成功时返回的业务码。 */
    private static final String SUCCESS_CODE = "OK";
    /** 验证码有效时间（分钟），与 SmsCodeService 中 CODE_EXPIRE_MINUTES 保持一致。 */
    private static final long VALID_MINUTES = 5L;

    @Value("${sms.pnvs.access-key-id:}")
    private String accessKeyId;

    @Value("${sms.pnvs.access-key-secret:}")
    private String accessKeySecret;

    @Value("${sms.pnvs.sign-name:}")
    private String signName;

    @Value("${sms.pnvs.template-code:}")
    private String templateCode;

    @Value("${sms.pnvs.scheme-name:}")
    private String schemeName;

    private Client client;

    @PostConstruct
    void init() {
        if (accessKeyId == null || accessKeyId.isBlank()) {
            throw new IllegalStateException("sms.pnvs.access-key-id 未配置，无法初始化号码认证短信服务（fail-closed）");
        }
        if (accessKeySecret == null || accessKeySecret.isBlank()) {
            throw new IllegalStateException("sms.pnvs.access-key-secret 未配置，无法初始化号码认证短信服务（fail-closed）");
        }
        if (signName == null || signName.isBlank()) {
            throw new IllegalStateException("sms.pnvs.sign-name 未配置，无法初始化号码认证短信服务（fail-closed）");
        }
        if (templateCode == null || templateCode.isBlank()) {
            throw new IllegalStateException("sms.pnvs.template-code 未配置，无法初始化号码认证短信服务（fail-closed）");
        }
        if (schemeName == null || schemeName.isBlank()) {
            throw new IllegalStateException("sms.pnvs.scheme-name 未配置，无法初始化号码认证短信服务（fail-closed）");
        }

        try {
            Config config = new Config()
                    .setAccessKeyId(accessKeyId)
                    .setAccessKeySecret(accessKeySecret)
                    .setEndpoint(ENDPOINT);
            this.client = new Client(config);
            log.info("号码认证短信服务初始化完成，签名={}，模板={}，方案={}", signName, templateCode, schemeName);
        } catch (Exception e) {
            throw new IllegalStateException("号码认证短信客户端初始化失败：" + e.getMessage(), e);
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

        String templateParam = "{\"code\":\"" + escapeJson(code) + "\",\"min\":\"" + VALID_MINUTES + "\"}";

        SendSmsVerifyCodeRequest request = new SendSmsVerifyCodeRequest()
                .setPhoneNumber(phone)
                .setSignName(signName)
                .setTemplateCode(templateCode)
                .setTemplateParam(templateParam)
                .setSchemeName(schemeName)
                .setCodeType(1L)
                .setValidTime(VALID_MINUTES);

        try {
            SendSmsVerifyCodeResponse response = client.sendSmsVerifyCode(request);
            String bizCode = response.getBody() == null ? null : response.getBody().getCode();
            String bizMsg = response.getBody() == null ? null : response.getBody().getMessage();

            if (SUCCESS_CODE.equals(bizCode)) {
                log.info("号码认证短信发送成功：to={} bizCode={}", phone, bizCode);
                return true;
            }
            log.error("号码认证短信发送业务失败：to={} bizCode={} bizMsg={}", phone, bizCode, bizMsg);
            throw new SmsSendException("号码认证短信发送失败：" + bizCode + " " + bizMsg);
        } catch (SmsSendException e) {
            throw e;
        } catch (Exception e) {
            log.error("号码认证短信发送异常：to={} 原因={}", phone, e.getMessage());
            throw new SmsSendException("号码认证短信发送异常：" + e.getMessage(), e);
        }
    }

    @Override
    public String getProviderName() {
        return "pnvs";
    }

    private String escapeJson(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}