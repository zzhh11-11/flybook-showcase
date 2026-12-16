package com.flight.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 控制台短信服务实现。
 *
 * <p>按 {@code sms.provider=console} 配置激活，将短信内容输出到日志而非真实发送。
 * 用于本地开发与测试，避免产生真实短信费用及凭证依赖。</p>
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "sms.provider", havingValue = "console")
public class ConsoleSmsService implements SmsService {

    @Override
    public boolean send(String phone, String code) {
        // dev 模式下打印验证码本身便于本地调试
        log.info("[SMS-CONSOLE] to={} code={}", phone, code);
        return true;
    }

    @Override
    public String getProviderName() {
        return "console";
    }
}
