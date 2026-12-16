package com.flight.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 控制台邮件服务实现。
 *
 * <p>按 {@code email.provider=console} 配置激活，将邮件正文（含验证码）输出到日志而非真实发送。
 * 用于本地开发与测试，避免产生真实邮件费用及 SMTP 凭证依赖。</p>
 *
 * <p>与 {@link ConsoleSmsService} 保持对称：README 中 {@code EMAIL_PROVIDER} 一直声明支持
 * {@code console}，但此前缺少该实现，导致 dev 环境没有可用的验证码投递通道（F-08）。</p>
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "email.provider", havingValue = "console")
public class ConsoleEmailService implements EmailService {

    private static final String SEPARATOR = "------------------------------------------------------------";

    @Override
    public boolean sendSimpleMail(String to, String subject, String content) {
        log.info("[EMAIL-CONSOLE] plain mail to={} subject={}", to, subject);
        log.info("[EMAIL-CONSOLE] body:\n{}\n{}\n{}", SEPARATOR, content, SEPARATOR);
        return true;
    }

    @Override
    public boolean sendHtmlMail(String to, String subject, String htmlContent) {
        log.info("[EMAIL-CONSOLE] html mail to={} subject={}", to, subject);
        log.info("[EMAIL-CONSOLE] body:\n{}\n{}\n{}", SEPARATOR, htmlContent, SEPARATOR);
        return true;
    }

    @Override
    public boolean sendVerificationCode(String to, String code) {
        // dev 模式下打印验证码本身便于本地调试
        log.info("[EMAIL-CONSOLE] to={} code={}", to, code);
        return true;
    }

    @Override
    public String getProviderName() {
        return "console";
    }
}
