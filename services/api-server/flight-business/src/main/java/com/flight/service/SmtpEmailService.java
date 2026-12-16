package com.flight.service;

import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * SMTP-based email delivery using Spring's JavaMailSender.
 * Activated when {@code email.provider=smtp} or when the property is absent (default).
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "email.provider", havingValue = "smtp", matchIfMissing = true)
public class SmtpEmailService implements EmailService {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username}")
    private String fromEmail;

    public SmtpEmailService(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Override
    public boolean sendSimpleMail(String to, String subject, String content) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromEmail);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(content, false);
            mailSender.send(message);
            log.info("SMTP plain email sent to {}", to);
            return true;
        } catch (Exception e) {
            log.error("SMTP plain email failed to {}: {}", to, e.getMessage());
            throw new RuntimeException("SMTP send failed", e);
        }
    }

    @Override
    public boolean sendHtmlMail(String to, String subject, String htmlContent) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromEmail);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(htmlContent, true);
            mailSender.send(message);
            log.info("SMTP HTML email sent to {}", to);
            return true;
        } catch (Exception e) {
            log.error("SMTP HTML email failed to {}: {}", to, e.getMessage());
            throw new RuntimeException("SMTP send failed", e);
        }
    }

    @Override
    public boolean sendVerificationCode(String to, String code) {
        String html = buildVerificationEmailHtml(code);
        return sendHtmlMail(to, "Flight Booking System - Verification Code", html);
    }

    @Override
    public String getProviderName() {
        return "SMTP";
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
