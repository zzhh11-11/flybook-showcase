package com.flight.service.payment;

import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 支付宝网关配置属性。
 *
 * <p>对应 {@code application.yml} 中的 {@code payment.alipay.*} 配置项,
 * Java 字段使用 camelCase(如 {@code appId}),Spring Boot 自动映射
 * kebab-case 配置 key(如 {@code app-id})。</p>
 *
 * <p>项目 flight-app 模块的 FlightApplication 未启用
 * {@code @EnableConfigurationProperties},故此类同时标注 {@code @Component}
 * 以便被组件扫描注册。</p>
 */
@Data
@NoArgsConstructor
@Component
@ConfigurationProperties(prefix = "payment.alipay")
public class AlipayGatewayProperties {

    /** 是否启用支付宝网关,默认关闭(走 SIMULATED 通道) */
    private boolean enabled;

    /** 支付宝应用 appId */
    private String appId = "";

    /** 应用私钥(PKCS#8 格式,Java 直接使用,无需格式转换) */
    private String privateKey = "";

    /** 支付宝公钥(用于验签回调) */
    private String alipayPublicKey = "";

    /** 支付宝网关地址,默认沙箱地址 */
    private String gatewayUrl = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    /** 异步通知地址(必须公网可达) */
    private String notifyUrl = "http://localhost:8080/api/payment/alipay/notify";

    /** 同步跳转返回地址 */
    private String returnUrl = "http://localhost:3000/payment/result";
}
