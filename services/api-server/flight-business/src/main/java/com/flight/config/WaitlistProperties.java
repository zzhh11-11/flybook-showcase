package com.flight.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 候补功能可调参数。
 *
 * <p>对应 application.yml 中 {@code waitlist.*} 配置段。</p>
 *
 * <p>项目 flight-app 模块的 FlightApplication 未启用
 * {@code @EnableConfigurationProperties}，故此类同时标注 {@code @Component}
 * 以便被组件扫描注册。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "waitlist")
public class WaitlistProperties {

    /** 默认候补通知确认窗口（分钟），用户未自定义时使用此值 */
    private int defaultTimeoutMinutes = 30;

    /** 单航班候补队列最大人数 */
    private int maxQueueSize = 50;

    /** 过期候补记录清理 cron 表达式（默认每分钟执行） */
    private String cleanupCron = "0 * * * * *";
}
