package com.flight.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.SimpleTimeZone;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Alibaba Cloud Direct Mail (DM) email delivery via HTTP API with HMAC-SHA1 signing.
 * Activated when {@code email.provider=aliyun}.
 * Requires {@code ALIYUN_DM_ACCESS_KEY}, {@code ALIYUN_DM_ACCESS_SECRET},
 * and {@code ALIYUN_DM_ACCOUNT_NAME} environment variables.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "email.provider", havingValue = "aliyun")
public class AliyunDmEmailService implements EmailService {

    private static final String API_ENDPOINT = "https://dm.aliyuncs.com";
    private static final String API_VERSION = "2015-11-23";
    private static final String SIGNATURE_METHOD = "HMAC-SHA1";
    private static final String SIGNATURE_VERSION = "1.0";
    private static final String FORMAT = "JSON";
    /** HTTP connection timeout in milliseconds. */
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    /** HTTP read timeout in milliseconds. */
    private static final int READ_TIMEOUT_MS = 10_000;
    /** Minimum HTTP success status code. */
    private static final int HTTP_SUCCESS_MIN = 200;
    /** Maximum HTTP success status code (exclusive). */
    private static final int HTTP_SUCCESS_MAX = 300;

    private final String accessKeyId;
    private final String accessKeySecret;
    private final String accountName;

    @Value("${aliyun.dm.reply-to-address:true}")
    private boolean replyToAddress;

    @Value("${aliyun.dm.address-type:1}")
    private int addressType;

    public AliyunDmEmailService(
            @Value("${aliyun.dm.access.key}") String accessKeyId,
            @Value("${aliyun.dm.access.secret}") String accessKeySecret,
            @Value("${aliyun.dm.account.name}") String accountName) {
        if (accessKeyId == null || accessKeyId.isBlank()) {
            throw new IllegalStateException("aliyun.dm.access.key must be configured when email.provider=aliyun");
        }
        if (accessKeySecret == null || accessKeySecret.isBlank()) {
            throw new IllegalStateException("aliyun.dm.access.secret must be configured when email.provider=aliyun");
        }
        if (accountName == null || accountName.isBlank()) {
            throw new IllegalStateException("aliyun.dm.account.name must be configured when email.provider=aliyun");
        }
        this.accessKeyId = accessKeyId;
        this.accessKeySecret = accessKeySecret;
        this.accountName = accountName;
    }

    @Override
    public boolean sendSimpleMail(String to, String subject, String content) {
        return sendWithApi("SingleSendMail", to, subject, content, false);
    }

    @Override
    public boolean sendHtmlMail(String to, String subject, String htmlContent) {
        return sendWithApi("SingleSendMail", to, subject, htmlContent, true);
    }

    @Override
    public boolean sendVerificationCode(String to, String code) {
        String html = buildVerificationEmailHtml(code);
        return sendHtmlMail(to, "Flight Booking System - Verification Code", html);
    }

    @Override
    public String getProviderName() {
        return "AliyunDM";
    }

    private boolean sendWithApi(String action, String to, String subject, String body, boolean isHtml) {
        try {
            Map<String, String> params = new TreeMap<>();
            params.put("Action", action);
            params.put("Version", API_VERSION);
            params.put("Format", FORMAT);
            params.put("SignatureMethod", SIGNATURE_METHOD);
            params.put("SignatureVersion", SIGNATURE_VERSION);
            params.put("SignatureNonce", UUID.randomUUID().toString());
            params.put("Timestamp", formatTimestamp(new Date()));
            params.put("AccessKeyId", accessKeyId);

            params.put("AccountName", accountName);
            params.put("ReplyToAddress", String.valueOf(replyToAddress));
            params.put("AddressType", String.valueOf(addressType));
            params.put("ToAddress", to);
            params.put("Subject", subject);
            params.put("HtmlBody", isHtml ? body : "");
            params.put("TextBody", isHtml ? "" : body);

            String signature = computeSignature(params);
            params.put("Signature", signature);

            String queryString = buildQueryString(params);
            String fullUrl = API_ENDPOINT + "/?" + queryString;

            HttpURLConnection conn = (HttpURLConnection) URI.create(fullUrl).toURL().openConnection();
            try {
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);

                int statusCode = conn.getResponseCode();
                if (statusCode >= HTTP_SUCCESS_MIN && statusCode < HTTP_SUCCESS_MAX) {
                    log.info("Aliyun DM email sent to {}: status={}", to, statusCode);
                    return true;
                } else {
                    java.io.InputStream errorStream = conn.getErrorStream();
                    byte[] errorBytes = errorStream != null ? errorStream.readAllBytes() : new byte[0];
                    String errorBody = new String(errorBytes, StandardCharsets.UTF_8);
                    log.error("Aliyun DM returned non-2xx to {}: status={}, body={}", to, statusCode, errorBody);
                    throw new RuntimeException("Aliyun DM HTTP " + statusCode + ": " + errorBody);
                }
            } finally {
                conn.disconnect();
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("Aliyun DM email failed to {}: {}", to, e.getMessage());
            throw new RuntimeException("Aliyun DM send failed", e);
        }
    }

    private String computeSignature(Map<String, String> params) throws Exception {
        String canonicalizedQueryString = buildCanonicalizedQueryString(params);
        String stringToSign = "GET&" + percentEncode("/") + "&" + percentEncode(canonicalizedQueryString);
        byte[] keyBytes = (accessKeySecret + "&").getBytes(StandardCharsets.UTF_8);
        SecretKeySpec signingKey = new SecretKeySpec(keyBytes, "HmacSHA1");
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(signingKey);
        byte[] rawHmac = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(rawHmac);
    }

    private String buildCanonicalizedQueryString(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append("&");
            }
            sb.append(percentEncode(entry.getKey()));
            sb.append("=");
            sb.append(percentEncode(entry.getValue()));
        }
        return sb.toString();
    }

    private String buildQueryString(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append("&");
            }
            sb.append(percentEncode(entry.getKey()));
            sb.append("=");
            sb.append(percentEncode(entry.getValue()));
        }
        return sb.toString();
    }

    private String percentEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8)
                    .replace("+", "%20")
                    .replace("*", "%2A")
                    .replace("%7E", "~");
        } catch (Exception e) {
            throw new RuntimeException("URL encoding failed", e);
        }
    }

    private String formatTimestamp(Date date) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'");
        sdf.setTimeZone(new SimpleTimeZone(0, "GMT"));
        return sdf.format(date);
    }

    private String buildVerificationEmailHtml(String code) {
        return "<div style='max-width:480px;margin:0 auto;padding:32px 24px;font-family:sans-serif'>"
                + "<h2 style='color:#1677ff'>Flight Booking System</h2>"
                + "<p>Your verification code is:</p>"
                + "<div style='font-size:36px;font-weight:700;color:#1677ff;letter-spacing:8px;text-align:center;"
                + "padding:24px;background:#f0f5ff;border-radius:8px;margin:16px 0'>"
                + code + "</div>"
                + "<p style='color:#999'>This code expires in 5 minutes. Do not share it with anyone.</p>"
                + "<hr style='border:none;border-top:1px solid #eee'>"
                + "<p style='color:#999;font-size:12px'>This is an automated message; please do not reply.</p>"
                + "</div>";
    }
}
