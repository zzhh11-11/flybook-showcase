package com.flight.service;

/**
 * Production-grade email service abstraction.
 * Supports multiple providers: SMTP, SendGrid, Aliyun DM.
 * Implementations are selected via the {@code email.provider} property.
 */
public interface EmailService {

    /**
     * Send a plain-text email.
     *
     * @param to      recipient email address
     * @param subject email subject line
     * @param content plain-text body
     * @return true if the message was accepted for delivery (not necessarily delivered yet for async)
     */
    boolean sendSimpleMail(String to, String subject, String content);

    /**
     * Send an HTML email.
     *
     * @param to          recipient email address
     * @param subject     email subject line
     * @param htmlContent HTML body
     * @return true if the message was accepted for delivery
     */
    boolean sendHtmlMail(String to, String subject, String htmlContent);

    /**
     * Send a verification code email with a pre-formatted HTML template.
     *
     * @param to   recipient email address
     * @param code the 6-digit verification code
     * @return true if the message was accepted for delivery
     */
    boolean sendVerificationCode(String to, String code);

    /**
     * @return a human-readable provider name for logging and diagnostics
     */
    String getProviderName();
}
