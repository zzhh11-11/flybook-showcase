package com.flight.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 短信宝（smsbao.com）短信服务实现。
 *
 * <p>当 {@code sms.provider=duanxinbao} 时激活，通过短信宝 HTTP API 发送验证码短信。
 * 凭证通过 {@code sms.duanxinbao.username} 与 {@code sms.duanxinbao.password} 注入，
 * 签名与验证码有效时间通过 {@code sms.duanxinbao.sign-name} 与
 * {@code sms.duanxinbao.template-valid-minutes} 配置。</p>
 *
 * <p>安全说明：密码不会被打印到日志；发送日志仅记录手机号与业务结果，不记录验证码。</p>
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "sms.provider", havingValue = "duanxinbao")
public class DuanxinbaoSmsService implements SmsService {

    /** 短信宝短信发送接口地址。 */
    private static final String API_URL = "https://api.smsbao.com/sms";
    /** 短信宝接口返回的成功码。 */
    private static final String SUCCESS_CODE = "0";
    /** 默认验证码有效分钟数。 */
    private static final int DEFAULT_VALID_MINUTES = 5;
    /** 默认连接超时（毫秒）。 */
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;
    /** 默认读取超时（毫秒）。 */
    private static final int DEFAULT_READ_TIMEOUT_MS = 30000;

    @Value("${sms.duanxinbao.username:}")
    private String username;

    @Value("${sms.duanxinbao.password:}")
    private String password;

    @Value("${sms.duanxinbao.sign-name:}")
    private String signName;

    @Value("${sms.duanxinbao.template-valid-minutes:5}")
    private int templateValidMinutes;

    /** 短信宝专用 RestTemplate。 */
    private RestTemplate restTemplate;

    /**
     * 启动时校验必要凭证，fail-closed 防止凭证缺失导致短信静默失败。
     *
     * <p>username、password 或 sign-name 为空时直接抛出异常阻止应用启动。</p>
     */
    @PostConstruct
    void init() {
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("sms.duanxinbao.username 未配置，无法初始化短信宝短信服务（fail-closed）");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("sms.duanxinbao.password 未配置，无法初始化短信宝短信服务（fail-closed）");
        }
        if (signName == null || signName.isBlank()) {
            throw new IllegalStateException("sms.duanxinbao.sign-name 未配置，无法初始化短信宝短信服务（fail-closed）");
        }
        if (templateValidMinutes <= 0) {
            templateValidMinutes = DEFAULT_VALID_MINUTES;
        }

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(DEFAULT_READ_TIMEOUT_MS);
        this.restTemplate = new RestTemplate(factory);

        log.info("短信宝短信服务初始化完成，用户名={}，签名={}，有效分钟={}", username, signName, templateValidMinutes);
    }

    @Override
    public boolean send(String phone, String code) {
        if (phone == null || phone.isBlank()) {
            throw new SmsSendException("手机号为空，无法发送短信");
        }
        if (code == null || code.isBlank()) {
            throw new SmsSendException("验证码为空，无法发送短信");
        }

        String content = buildContent(code);
        String url = UriComponentsBuilder.fromHttpUrl(API_URL)
                .queryParam("u", username)
                .queryParam("p", md5(password))
                .queryParam("m", phone)
                .queryParam("c", content)
                .toUriString();

        try {
            String response = restTemplate.getForObject(url, String.class);
            if (response == null) {
                throw new SmsSendException("短信宝接口返回为空");
            }

            if (SUCCESS_CODE.equals(response.trim())) {
                log.info("短信宝短信发送成功：to={} result={}", phone, response);
                return true;
            }

            String errorMessage = resolveErrorMessage(response.trim());
            log.error("短信宝短信发送失败：to={} result={} error={}", phone, response, errorMessage);
            throw new SmsSendException("短信宝短信发送失败：" + response + " " + errorMessage);
        } catch (SmsSendException e) {
            throw e;
        } catch (RestClientResponseException e) {
            log.error("短信宝短信发送 HTTP 失败：to={} status={} body={}", phone, e.getStatusCode().value(), e.getResponseBodyAsString());
            throw new SmsSendException("短信宝短信发送 HTTP 失败：" + e.getStatusText(), e);
        } catch (Exception e) {
            log.error("短信宝短信发送异常：to={} 原因={}", phone, e.getMessage());
            throw new SmsSendException("短信宝短信发送异常：" + e.getMessage(), e);
        }
    }

    @Override
    public String getProviderName() {
        return "duanxinbao";
    }

    /**
     * 构造短信正文。
     *
     * <p>格式：【{sign}】您的验证码是{code}，{min}分钟内有效。</p>
     */
    private String buildContent(String code) {
        return "【" + signName + "】您的验证码是" + code + "，" + templateValidMinutes + "分钟内有效。";
    }

    /**
     * 对字符串进行 MD5 摘要（小写 32 位）。
     */
    private String md5(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return String.format("%032x", new BigInteger(1, digest));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 算法不可用", e);
        }
    }

    /**
     * 将短信宝常见错误码转换为可读错误信息。
     */
    private String resolveErrorMessage(String code) {
        return switch (code) {
            case "30" -> "密码错误";
            case "40" -> "账号不存在";
            case "41" -> "余额不足";
            case "43" -> "IP 地址限制";
            case "50" -> "内容含有敏感词";
            case "51" -> "手机号码不正确";
            case "-1" -> "参数不全";
            default -> "未知错误";
        };
    }
}
