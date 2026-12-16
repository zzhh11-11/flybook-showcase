package com.flight.service;

import com.sendgrid.Method;
import com.sendgrid.Request;
import com.sendgrid.Response;
import com.sendgrid.SendGrid;
import com.sendgrid.helpers.mail.Mail;
import com.sendgrid.helpers.mail.objects.Content;
import com.sendgrid.helpers.mail.objects.Email;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * SendGrid-based email delivery via the SendGrid Java SDK.
 * Activated when {@code email.provider=sendgrid}.
 * Requires the {@code SENDGRID_API_KEY} environment variable.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "email.provider", havingValue = "sendgrid")
public class SendGridEmailService implements EmailService {

    private final SendGrid sendGrid;

    /** Minimum HTTP success status code. */
    private static final int HTTP_SUCCESS_MIN = 200;
    /** Maximum HTTP success status code (exclusive). */
    private static final int HTTP_SUCCESS_MAX = 300;

    @Value("${sendgrid.from.email:noreply@example.com}")
    private String fromEmail;

    @Value("${sendgrid.from.name:Flight Booking System}")
    private String fromName;

    public SendGridEmailService(@Value("${sendgrid.api.key}") String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("sendgrid.api.key must be configured when email.provider=sendgrid");
        }
        this.sendGrid = new SendGrid(apiKey);
    }

    @Override
    public boolean sendSimpleMail(String to, String subject, String content) {
        return send(to, subject, new Content("text/plain", content));
    }

    @Override
    public boolean sendHtmlMail(String to, String subject, String htmlContent) {
        return send(to, subject, new Content("text/html", htmlContent));
    }

    @Override
    public boolean sendVerificationCode(String to, String code) {
        String html = buildVerificationEmailHtml(code);
        return sendHtmlMail(to, "Flight Booking System - Verification Code", html);
    }

    @Override
    public String getProviderName() {
        return "SendGrid";
    }

    private boolean send(String to, String subject, Content content) {
        try {
            Email from = new Email(fromEmail, fromName);
            Email recipient = new Email(to);
            Mail mail = new Mail(from, subject, recipient, content);

            Request request = new Request();
            request.setMethod(Method.POST);
            request.setEndpoint("mail/send");
            request.setBody(mail.build());

            Response response = sendGrid.api(request);
            int statusCode = response.getStatusCode();

            if (statusCode >= HTTP_SUCCESS_MIN && statusCode < HTTP_SUCCESS_MAX) {
                log.info("SendGrid email sent to {}: status={}", to, statusCode);
                return true;
            } else {
                String errorBody = response.getBody();
                log.error("SendGrid returned non-2xx to {}: status={}, body={}", to, statusCode, errorBody);
                throw new RuntimeException("SendGrid HTTP " + statusCode + ": " + errorBody);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("SendGrid email failed to {}: {}", to, e.getMessage());
            throw new RuntimeException("SendGrid send failed", e);
        }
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