package com.flight.service.payment;

import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayConfig;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradePagePayModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.response.AlipayTradePagePayResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

/**
 * Alipay payment gateway with sandbox integration.
 *
 * <p>使用支付宝官方 SDK {@code com.alipay.sdk:alipay-sdk-java} 完成
 * 签名、调用与验签。当 enabled 且 app-id/private-key 配置完成时,
 * 通过 SDK 与支付宝网关通信(alipay.trade.page.pay / refund / query)。</p>
 *
 * <p>原有的手动 RSA2 签名 + RestTemplate 直调网关逻辑保留为
 * {@code @Deprecated} fallback,仅在 SDK 抛出 {@link AlipayApiException}
 * 的过渡期作为降级保险使用,SDK 稳定后移除。</p>
 *
 * <p>当 disabled 时返回错误,建议使用 SIMULATED 通道。</p>
 */
@Slf4j
@Component
public class AlipayGateway implements PaymentGateway {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String HEX_CHARS = "0123456789ABCDEF";
    // 4 hex chars is only 65,536 values per day, and transaction_no carries a UNIQUE
    // index (uk_payment_records_transaction_no, V48). At a few hundred payments a day the
    // birthday bound makes a duplicate transaction number likely, and the collision lands
    // as a DuplicateKeyException while inserting the payment record. 12 hex chars
    // (~2.8e14 per day) removes the hazard while keeping the id readable.
    private static final int TXN_HEX_LENGTH = 12;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final AlipayGatewayProperties properties;
    private final RestTemplate restTemplate;

    /** 保留用于 fallback 路径的快速短路判断(loadedPrivateKey != null 表示私钥可用) */
    private PrivateKey loadedPrivateKey;

    /** SDK 客户端,init() 时构造 */
    private AlipayClient alipayClient;

    private final Random random = new Random();

    /**
     * 当前 Spring profile,用于 notify_url 校验。
     * properties 不含此字段,故保留 @Value 注入。
     */
    @Value("${spring.profiles.active:dev}")
    private String activeProfile;

    public AlipayGateway(AlipayGatewayProperties properties, RestTemplate restTemplate) {
        this.properties = properties;
        this.restTemplate = restTemplate;
    }

    @PostConstruct
    public void init() {
        boolean enabled = properties.isEnabled();
        String appId = properties.getAppId();
        String privateKey = properties.getPrivateKey();
        String gatewayUrl = properties.getGatewayUrl();
        String notifyUrl = properties.getNotifyUrl();

        if (!enabled || appId == null || appId.isEmpty()) {
            log.info("Alipay sandbox not configured (enabled={}, appId={}), AlipayGateway disabled",
                    enabled, appId != null && !appId.isEmpty() ? "configured" : "empty");
            return;
        }
        if (privateKey == null || privateKey.isBlank()) {
            log.warn("Alipay enabled but private key is empty, AlipayGateway disabled");
            return;
        }

        // Guard against a production deployment pointed at the Alipay sandbox.
        // application.yml defaults the gateway URL to the sandbox host (ALIPAY_GATEWAY_URL
        // falls back to https://openapi-sandbox.dl.alipaydev.com/gateway.do), so enabling
        // Alipay without also setting that variable silently routes real orders to the
        // sandbox -- where a sandbox "payment succeeded" callback can flip a production
        // order to PAID without any money changing hands. Fail closed: refuse to
        // initialise, which makes isAvailable() false so the channel is neither advertised
        // nor routed to, and every callback is rejected.
        boolean sandboxUrl = gatewayUrl != null && gatewayUrl.contains("sandbox");
        // activeProfile is null when the object is built outside Spring (unit tests); treat
        // that as non-production rather than blocking those callers.
        boolean devProfile = activeProfile == null || activeProfile.toLowerCase(java.util.Locale.ROOT).contains("dev");
        if (sandboxUrl && !devProfile) {
            log.error("Alipay gateway URL looks like a SANDBOX ({}) but the active profile is '{}'. "
                            + "Refusing to initialise Alipay. Set ALIPAY_GATEWAY_URL to the production "
                            + "gateway before enabling this channel.",
                    gatewayUrl, activeProfile);
            return;
        }
        try {
            // Load private key from configured PEM/base64 value(PKCS#8 格式,直接使用配置值)
            byte[] keyBytes = Base64.getDecoder().decode(privateKey.replaceAll("\\s", ""));
            PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
            KeyFactory kf = KeyFactory.getInstance("RSA");
            loadedPrivateKey = kf.generatePrivate(spec);

            // 初始化 SDK AlipayClient
            this.alipayClient = buildAlipayClient();

            log.info("Alipay sandbox initialized: appId={}, gatewayUrl={}, privateKey loaded={}, alipayClient={}",
                    appId, gatewayUrl, loadedPrivateKey != null, alipayClient != null);
        } catch (IllegalArgumentException | NoSuchAlgorithmException
                 | InvalidKeySpecException e) {
            log.error("Alipay private key could not be loaded (check ALIPAY_PRIVATE_KEY is a "
                    + "base64 PKCS#8 RSA key). Alipay is now UNAVAILABLE: isAvailable() returns "
                    + "false, so the channel is neither advertised nor routed to and every "
                    + "callback is rejected.", e);
            loadedPrivateKey = null;
            alipayClient = null;
        } catch (AlipayApiException e) {
            log.error("Alipay client could not be built. Alipay is now UNAVAILABLE: isAvailable() "
                    + "returns false, so the channel is neither advertised nor routed to and every "
                    + "callback is rejected.", e);
            loadedPrivateKey = null;
            alipayClient = null;
        }

        // notify_url 生产环境校验
        if (notifyUrl != null) {
            boolean isLocalhost = notifyUrl.contains("localhost") || notifyUrl.contains("127.0.0.1");
            if (isLocalhost && !"dev".equalsIgnoreCase(activeProfile)) {
                throw new IllegalStateException(
                    "生产环境 payment.alipay.notify-url 不可使用 localhost,当前值: " + notifyUrl
                    + ",请通过 ALIPAY_NOTIFY_URL 环境变量配置公网可达回调地址");
            }
            if (isLocalhost) {
                log.warn("dev 环境使用 localhost notify-url,支付宝回调不可达: {}", notifyUrl);
            }
        }

        // return_url 同样必须公网可达:支付宝会把用户的浏览器重定向回这个地址,
        // localhost 在生产意味着用户付款后再也回不到结果页。
        String returnUrl = properties.getReturnUrl();
        if (returnUrl != null) {
            boolean returnIsLocalhost = returnUrl.contains("localhost") || returnUrl.contains("127.0.0.1");
            if (returnIsLocalhost && !"dev".equalsIgnoreCase(activeProfile)) {
                throw new IllegalStateException(
                    "生产环境 payment.alipay.return-url 不可使用 localhost,当前值: " + returnUrl
                    + ",请通过 ALIPAY_RETURN_URL 环境变量配置公网可达地址");
            }
        }
    }

    /**
     * 构造 SDK {@link AlipayClient}。
     *
     * <p>使用现代 {@link AlipayConfig} 模式,统一设置 serverUrl/appId/privateKey/
     * alipayPublicKey/format/charset/signType。protected 便于测试覆盖。</p>
     *
     * @return 已配置好的 AlipayClient
     * @throws AlipayApiException SDK 初始化异常
     */
    protected AlipayClient buildAlipayClient() throws AlipayApiException {
        AlipayConfig alipayConfig = new AlipayConfig();
        alipayConfig.setServerUrl(properties.getGatewayUrl());
        alipayConfig.setAppId(properties.getAppId());
        alipayConfig.setPrivateKey(properties.getPrivateKey());
        alipayConfig.setFormat("json");
        alipayConfig.setAlipayPublicKey(properties.getAlipayPublicKey());
        alipayConfig.setCharset("UTF-8");
        alipayConfig.setSignType("RSA2");
        return new DefaultAlipayClient(alipayConfig);
    }

    /**
     * Sign the bizContent with RSA256 using the loaded private key.
     *
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private String rsa256Sign(String content) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(loadedPrivateKey);
            sig.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (NoSuchAlgorithmException | InvalidKeyException | SignatureException e) {
            log.error("RSA256 sign failed", e);
            return "sign_error";
        }
    }

    /**
     * Build the sign content (sorted, raw values — no URL encoding) and return
     * the RSA2 signature. Used internally for signing and for queryPayment().
     *
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private String buildSignedQuery(Map<String, String> params) {
        // Sort params alphabetically
        String content = params.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
        // Sign
        String sign = rsa256Sign(content);
        return content + "&sign=" + sign;
    }

    @Override
    public String getChannel() {
        return "ALIPAY";
    }

    /**
     * Alipay is only offered when it is switched on AND the client was actually built.
     * Key loading failures are logged rather than thrown, so without this check a
     * misconfigured deployment would keep advertising Alipay while every callback was
     * rejected.
     */
    @Override
    public boolean isAvailable() {
        return properties.isEnabled() && alipayClient != null;
    }

    /**
     * Generate a realistic Alipay transaction number like ALI20260611A8F31C7D0E42.
     */
    private String generateTransactionNo() {
        String date = LocalDate.now().format(DATE_FMT);
        StringBuilder hex = new StringBuilder(TXN_HEX_LENGTH);
        for (int i = 0; i < TXN_HEX_LENGTH; i++) {
            hex.append(HEX_CHARS.charAt(random.nextInt(HEX_CHARS.length())));
        }
        return "ALI" + date + hex;
    }

    /**
     * Initiate an Alipay page pay (PC website payment).
     *
     * <p>使用 SDK {@link AlipayClient#pageExecute} 生成支付跳转 HTML 表单。
     * 前端渲染该表单并自动提交,跳转到支付宝完成支付。</p>
     *
     * <p>payForm 字段返回 HTML 表单字符串,redirectUrl 为 null(行为与原
     * buildPaymentUrl 一致——前端可渲染表单跳转)。</p>
     */
    @Override
    public PayResult pay(PayRequest request) {
        if (!properties.isEnabled() || alipayClient == null) {
            log.warn("Alipay disabled or not initialized. Use SIMULATED channel instead.");
            return PayResult.fail("Alipay is not configured. Use SIMULATED payment channel.");
        }

        String txnNo = generateTransactionNo();

        log.info("Alipay page pay initiated: orderNo={}, orderId={}, amount={}, txnNo={}",
                request.orderNo(), request.orderId(), request.amount(), txnNo);

        try {
            AlipayTradePagePayRequest alipayRequest = new AlipayTradePagePayRequest();
            alipayRequest.setNotifyUrl(properties.getNotifyUrl());
            alipayRequest.setReturnUrl(properties.getReturnUrl());

            AlipayTradePagePayModel model = new AlipayTradePagePayModel();
            model.setOutTradeNo(request.orderNo());
            model.setProductCode("FAST_INSTANT_TRADE_PAY");
            // Locale.ROOT: Alipay's protocol requires a '.' decimal separator. Without it
            // String.format uses the JVM default locale, so on a de_DE / fr_FR host the
            // amount would be serialised as "1234,50" -- an invalid amount that Alipay
            // rejects or misreads.
            model.setTotalAmount(String.format(java.util.Locale.ROOT, "%.2f", request.amount()));
            model.setSubject("Flight Ticket - " + request.orderNo());
            alipayRequest.setBizModel(model);

            // 页面跳转类 API 必须用 pageExecute(request, "POST"),严禁用 execute()
            AlipayTradePagePayResponse response = alipayClient.pageExecute(alipayRequest, "POST");
            String formBody = response.getBody();

            if (formBody == null || formBody.isBlank()) {
                log.error("Alipay pageExecute returned empty body: orderNo={}", request.orderNo());
                return PayResult.fail("ALIPAY_ERROR: empty page form");
            }

            log.info("Alipay page pay signed via SDK: txnNo={}, orderNo={}", txnNo, request.orderNo());
            // payForm 字段返回 HTML 表单字符串,redirectUrl 为 null
            return PayResult.pending(txnNo, formBody, null);
        } catch (AlipayApiException e) {
            log.error("Alipay page pay failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("ALIPAY_ERROR: " + e.getMessage());
        } catch (Exception e) {
            log.error("Alipay page pay failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("ALIPAY_ERROR: " + e.getMessage());
        }
    }

    /**
     * Process a refund via Alipay.
     *
     * <p>使用 SDK {@link AlipayClient#execute} 调用 alipay.trade.refund。
     * refund amount 不得超过原支付金额。使用稳定的 out_request_no
     * 保证幂等——重试不会产生重复退款。</p>
     *
     * <p>退款请求号优先取调用方给的 {@code refundNo}（拆分退款时每条腿一个，与该笔
     * 支付的可退流水对应，重试复用同一串）；没有则以 {@code "RF" + orderId} 兜底，
     * 保持老行为。只用 orderId 的问题是：同一订单先后两次部分退款会落到同一个请求号，
     * 支付宝把第二次当成第一次的重放，只退第一笔。</p>
     *
     * <p>SDK 抛 {@link AlipayApiException} 时降级到 {@link #refundViaFallback}
     * (过渡期保险)。</p>
     */
    @Override
    public PayResult refund(PayRequest request) {
        if (!properties.isEnabled() || alipayClient == null) {
            log.warn("Alipay disabled or not initialized. Cannot process refund.");
            return PayResult.fail("Alipay is not configured");
        }

        String refundTxnNo = request.refundNo() == null || request.refundNo().isBlank()
                ? generateTransactionNo()
                : request.refundNo();
        String outRequestNo = request.refundNo() == null || request.refundNo().isBlank()
                ? "RF" + request.orderId()
                : request.refundNo();

        log.info("Alipay refund initiated: orderNo={}, orderId={}, amount={}, refundTxnNo={}",
                request.orderNo(), request.orderId(), request.amount(), refundTxnNo);

        try {
            AlipayTradeRefundRequest alipayRequest = new AlipayTradeRefundRequest();
            AlipayTradeRefundModel model = new AlipayTradeRefundModel();
            model.setOutTradeNo(request.orderNo());
            // Locale.ROOT: see setTotalAmount above -- the wire format is always '.'.
            model.setRefundAmount(String.format(java.util.Locale.ROOT, "%.2f", request.amount()));
            model.setOutRequestNo(outRequestNo);  // 幂等保持
            alipayRequest.setBizModel(model);

            try {
                AlipayTradeRefundResponse response = alipayClient.execute(alipayRequest);
                if (response.isSuccess()) {
                    log.info("Alipay refund success: refundTxnNo={}, orderNo={}", refundTxnNo, request.orderNo());
                    return PayResult.success(refundTxnNo, "REFUND_SUCCESS");
                } else {
                    String subMsg = response.getSubMsg() != null ? response.getSubMsg() : response.getMsg();
                    log.warn("Alipay refund failed: code={}, sub_msg={}, orderNo={}",
                            response.getCode(), subMsg, request.orderNo());
                    return PayResult.fail(subMsg != null ? subMsg : "REFUND_FAILED");
                }
            } catch (AlipayApiException sdkEx) {
                log.warn("Alipay SDK refund failed, falling back to postToGateway: {}", sdkEx.getMessage());
                return refundViaFallback(request, refundTxnNo, outRequestNo);
            }
        } catch (Exception e) {
            log.error("Alipay refund failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("ALIPAY_REFUND_ERROR: " + e.getMessage());
        }
    }

    /**
     * 原手动签名 + RestTemplate 退款逻辑,SDK 异常时降级使用。
     *
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private PayResult refundViaFallback(PayRequest request, String refundTxnNo, String outRequestNo) {
        if (loadedPrivateKey == null) {
            log.warn("Alipay fallback refund skipped: loadedPrivateKey is null");
            return PayResult.fail("Alipay is not configured");
        }
        try {
            String timestamp = java.time.ZonedDateTime.now().format(TIMESTAMP_FMT);

            Map<String, Object> bizMap = new LinkedHashMap<>();
            bizMap.put("out_trade_no", request.orderNo());
            bizMap.put("refund_amount",
                    String.format(java.util.Locale.ROOT, "%.2f", request.amount()));
            bizMap.put("out_request_no", outRequestNo);
            String bizContent = OBJECT_MAPPER.writeValueAsString(bizMap);

            Map<String, String> params = new LinkedHashMap<>();
            params.put("app_id", properties.getAppId());
            params.put("method", "alipay.trade.refund");
            params.put("charset", "utf-8");
            params.put("sign_type", "RSA2");
            params.put("timestamp", timestamp);
            params.put("version", "1.0");
            params.put("biz_content", bizContent);

            // Build signed query (computes RSA2 sign over sorted raw values)
            String signedQuery = buildSignedQuery(params);
            String sign = signedQuery.substring(signedQuery.lastIndexOf("&sign=") + "&sign=".length());
            Map<String, String> signedParams = new LinkedHashMap<>(params);
            signedParams.put("sign", sign);

            String response = postToGateway(signedParams);
            Map<String, String> result = parseAlipayResponse(response, "alipay.trade.refund");
            if (!responseBelongsToOrder(result, request.orderNo(), "alipay.trade.refund")) {
                return PayResult.fail("ALIPAY_REFUND_ERROR: response does not belong to order " + request.orderNo());
            }

            String code = result.get("code");
            if ("10000".equals(code)) {
                log.info("Alipay refund success (fallback): refundTxnNo={}, orderNo={}", refundTxnNo, request.orderNo());
                return PayResult.success(refundTxnNo, "REFUND_SUCCESS");
            } else {
                String subMsg = result.get("sub_msg");
                if (subMsg == null || subMsg.isEmpty()) {
                    subMsg = result.get("msg");
                }
                log.warn("Alipay refund failed (fallback): code={}, sub_msg={}, orderNo={}", code, subMsg, request.orderNo());
                return PayResult.fail(subMsg != null ? subMsg : "REFUND_FAILED");
            }
        } catch (JsonProcessingException | RuntimeException e) {
            log.error("Alipay fallback refund failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("ALIPAY_REFUND_ERROR: " + e.getMessage());
        }
    }

    /**
     * Verify the authenticity of an Alipay callback (notify) request.
     *
     * <p>使用 SDK {@link AlipaySignature#rsaCheckV1} 完成 RSA2 验签,
     * 字符集 UTF-8,签名类型 RSA2。</p>
     *
     * @param params the parameters from the callback POST
     * @return true if the signature is valid
     */
    @Override
    public boolean verifyCallback(Map<String, String> params) {
        if (!properties.isEnabled() || alipayClient == null) {
            log.warn("Alipay not configured — rejecting callback (payment.alipay.enabled=false)");
            return false;
        }
        try {
            // AlipaySignature.rsaCheckV1 接受 Map<String,String>,内部处理 sign 提取与排序
            boolean verified = AlipaySignature.rsaCheckV1(
                    params,
                    properties.getAlipayPublicKey(),
                    "UTF-8",
                    "RSA2"
            );
            log.info("Alipay callback verified={}, trade_no={}", verified, params.get("trade_no"));
            return verified;
        } catch (AlipayApiException e) {
            log.error("Alipay callback verification error", e);
            return false;
        }
    }

    /**
     * Actively query the payment status from Alipay via {@code alipay.trade.query}.
     *
     * <p>对账机制——异步 notify 丢失(网络分区、回调超时、服务重启)时,
     * 系统可主动调用此接口获取支付宝侧真实支付状态。</p>
     *
     * <p>使用 SDK {@link AlipayClient#execute} 调用,从
     * {@link AlipayTradeQueryResponse#getTradeNo()} 提取 trade_no,
     * <b>填入 PayResult.success(trade_no, trade_status)</b>,使对账 SUCCESS 时
     * gatewayTxnId 可回填(关键修复)。</p>
     *
     * @param outTradeNo the merchant order number (same as {@code orderNo})
     * @return a {@link PayResult} with status SUCCESS / FAILED / PROCESSING
     */
    @Override
    public PayResult queryPayment(String outTradeNo) {
        if (!properties.isEnabled() || alipayClient == null) {
            return PayResult.fail("Alipay is not configured");
        }
        try {
            AlipayTradeQueryRequest alipayRequest = new AlipayTradeQueryRequest();
            AlipayTradeQueryModel model = new AlipayTradeQueryModel();
            model.setOutTradeNo(outTradeNo);
            alipayRequest.setBizModel(model);

            try {
                AlipayTradeQueryResponse response = alipayClient.execute(alipayRequest);
                if (!response.isSuccess()) {
                    String msg = response.getMsg();
                    log.warn("Alipay trade.query not successful: code={}, subCode={}, msg={}, outTradeNo={}",
                            response.getCode(), response.getSubCode(), msg, outTradeNo);
                    // Only ACQ.TRADE_NOT_EXIST is a real answer -- it means Alipay has no such
                    // trade, i.e. the customer never got as far as creating one.
                    // Every other non-10000 code (20000 service busy, 40002 rate limited or bad
                    // parameters, 40004 ambiguous business failure) tells us NOTHING about
                    // whether the customer paid. Reporting FAILED for those let the reconciler
                    // write a permanent verdict to payment_records from a transient condition,
                    // which then removed the order from the timeout-cancellation exemption.
                    if ("ACQ.TRADE_NOT_EXIST".equals(response.getSubCode())) {
                        return PayResult.fail(msg != null ? msg : "TRADE_NOT_EXIST");
                    }
                    return PayResult.processing(null, "QUERY_UNRESOLVED: "
                            + (msg != null ? msg : String.valueOf(response.getCode())));
                }
                String tradeStatus = response.getTradeStatus();
                String tradeNo = response.getTradeNo();  // 关键:从响应提取 trade_no
                log.info("Alipay trade.query result: outTradeNo={}, trade_status={}, trade_no={}",
                        outTradeNo, tradeStatus, tradeNo);
                if (tradeStatus == null) {
                    return PayResult.processing(null, "NO_TRADE_STATUS");
                }
                switch (tradeStatus) {
                    case "TRADE_SUCCESS":
                    case "TRADE_FINISHED":
                        // 关键修复:用 trade_no 作为 transactionNo 返回,使对账可回填 gatewayTxnId
                        return PayResult.success(tradeNo, tradeStatus);
                    case "TRADE_CLOSED":
                        return PayResult.fail("TRADE_CLOSED: " + (response.getSubMsg() != null ? response.getSubMsg() : ""));
                    case "WAIT_BUYER_PAY":
                        return PayResult.processing(null, "WAIT_BUYER_PAY");
                    default:
                        return PayResult.processing(null, tradeStatus);
                }
            } catch (AlipayApiException sdkEx) {
                log.warn("Alipay SDK query failed, falling back to postToGateway: {}", sdkEx.getMessage());
                return queryPaymentViaFallback(outTradeNo);
            }
        } catch (Exception e) {
            // A transport or parse failure says nothing about the payment outcome. Returning
            // FAILED here meant a single network blip could permanently mark a paid record as
            // failed. Report unknown (PROCESSING) instead: the reconciler retries, and if it
            // never resolves the record is dead-lettered for a human.
            log.warn("Alipay trade.query could not be completed (treated as unknown, not failed): "
                    + "outTradeNo={}, error={}", outTradeNo, e.getMessage());
            return PayResult.processing(null, "QUERY_UNAVAILABLE: " + e.getMessage());
        }
    }

    /**
     * 原手动签名 + RestTemplate 查询逻辑,SDK 异常时降级使用。
     *
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private PayResult queryPaymentViaFallback(String outTradeNo) {
        if (loadedPrivateKey == null) {
            log.warn("Alipay fallback query skipped: loadedPrivateKey is null");
            return PayResult.fail("Alipay is not configured");
        }
        try {
            String timestamp = java.time.ZonedDateTime.now().format(TIMESTAMP_FMT);

            Map<String, Object> bizMap = new LinkedHashMap<>();
            bizMap.put("out_trade_no", outTradeNo);
            String bizContent = OBJECT_MAPPER.writeValueAsString(bizMap);

            Map<String, String> params = new LinkedHashMap<>();
            params.put("app_id", properties.getAppId());
            params.put("method", "alipay.trade.query");
            params.put("charset", "utf-8");
            params.put("sign_type", "RSA2");
            params.put("timestamp", timestamp);
            params.put("version", "1.0");
            params.put("biz_content", bizContent);

            // Build signed query (computes RSA2 sign over sorted raw values)
            String signedQuery = buildSignedQuery(params);
            String sign = signedQuery.substring(signedQuery.lastIndexOf("&sign=") + "&sign=".length());
            Map<String, String> signedParams = new LinkedHashMap<>(params);
            signedParams.put("sign", sign);

            String response = postToGateway(signedParams);
            Map<String, String> result = parseAlipayResponse(response, "alipay.trade.query");
            if (!responseBelongsToOrder(result, outTradeNo, "alipay.trade.query")) {
                // Must stay PROCESSING: a mismatched body is missing information, not proof of non-payment.
                return PayResult.processing(null, "QUERY_UNRESOLVED: response does not belong to out_trade_no " + outTradeNo);
            }

            String code = result.get("code");
            if (!"10000".equals(code)) {
                String msg = result.get("msg");
                String subCode = result.get("sub_code");
                log.warn("Alipay trade.query not successful (fallback): code={}, subCode={}, msg={}, outTradeNo={}",
                        code, subCode, msg, outTradeNo);
                // Same rule as the SDK path: only a missing trade is a definitive answer.
                if ("ACQ.TRADE_NOT_EXIST".equals(subCode)) {
                    return PayResult.fail(msg != null ? msg : "TRADE_NOT_EXIST");
                }
                return PayResult.processing(null, "QUERY_UNRESOLVED: "
                        + (msg != null ? msg : String.valueOf(code)));
            }

            String tradeStatus = result.get("trade_status");
            String tradeNo = result.get("trade_no");
            String subMsg = result.get("sub_msg");
            log.info("Alipay trade.query result (fallback): outTradeNo={}, trade_status={}, trade_no={}",
                    outTradeNo, tradeStatus, tradeNo);

            if (tradeStatus == null) {
                return PayResult.processing(null, "NO_TRADE_STATUS");
            }
            switch (tradeStatus) {
                case "TRADE_SUCCESS":
                case "TRADE_FINISHED":
                    // fallback 路径同样回填 trade_no
                    return PayResult.success(tradeNo, tradeStatus);
                case "TRADE_CLOSED":
                    return PayResult.fail("TRADE_CLOSED: " + (subMsg != null ? subMsg : ""));
                case "WAIT_BUYER_PAY":
                    return PayResult.processing(null, "WAIT_BUYER_PAY");
                default:
                    return PayResult.processing(null, tradeStatus);
            }
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Alipay fallback query could not be completed (treated as unknown, not failed): "
                    + "outTradeNo={}, error={}", outTradeNo, e.getMessage());
            return PayResult.processing(null, "QUERY_UNAVAILABLE: " + e.getMessage());
        }
    }

    /**
     * POST the signed parameters to the Alipay gateway as form-urlencoded data.
     *
     * <p>The sign value (computed by {@link #buildSignedQuery}) is included in
     * the form body. RestTemplate's {@link LinkedMultiValueMap} form encoder
     * handles URL-encoding of each value automatically.</p>
     *
     * @param signedParams the full parameter map including the {@code sign} entry
     * @return the raw response body string, or {@code null} if an HTTP error occurred
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private String postToGateway(Map<String, String> signedParams) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            signedParams.forEach(form::add);
            HttpEntity<MultiValueMap<String, String>> entity = new HttpEntity<>(form, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(
                    properties.getGatewayUrl(), entity, String.class);
            return response.getBody();
        } catch (HttpStatusCodeException e) {
            log.error("Alipay gateway HTTP error: status={}, body={}",
                    e.getStatusCode(), e.getResponseBodyAsString());
            return null;
        } catch (ResourceAccessException e) {
            log.error("Alipay gateway access error: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Check that a verified gateway response actually answers the request we sent.
     *
     * <p>Signature verification proves the payload was produced by Alipay; it does
     * <em>not</em> prove the payload belongs to this order. Without the binding check
     * an attacker -- or a misconfigured gateway URL -- could replay a previously
     * signed success response for a different order and have it accepted as a
     * refund or a payment of the current one. {@link #parseAlipayResponse} already
     * refuses unsigned bodies; this is the second half of the same guard.</p>
     *
     * <p>Bodies without an {@code out_trade_no} stay tolerated: some historic
     * responses omit it, and rejecting them would turn a working integration into
     * a failing one for reasons unrelated to this defect.</p>
     *
     * <p>An empty {@code result} is also left to the caller: that means no verified
     * body arrived at all (gateway unreachable, unsigned, bad signature), and the
     * existing {@code code} checks already reject it. Reporting it as a binding
     * failure here would disguise "we got nothing" as "we got someone else's
     * order", which sends whoever debugs the incident down the wrong path.</p>
     *
     * @param result          parsed response node, never {@code null}
     * @param expectedOrderNo order number this request was made for
     * @param method          Alipay method, used for logging only
     * @return {@code true} when the response may be trusted for {@code expectedOrderNo}
     */
    private static boolean responseBelongsToOrder(Map<String, String> result, String expectedOrderNo, String method) {
        if (result.isEmpty()) {
            // No verified body at all: not a binding problem, the caller's own checks reject it.
            return true;
        }
        String echoedOrderNo = result.get("out_trade_no");
        if (echoedOrderNo == null || echoedOrderNo.isBlank()) {
            return true;
        }
        if (expectedOrderNo != null && expectedOrderNo.equals(echoedOrderNo)) {
            return true;
        }
        log.error("{} response out_trade_no={} does not match requested order={}; refusing to trust it",
                method, echoedOrderNo, expectedOrderNo);
        return false;
    }

    /**
     * Parse an Alipay gateway response into a flat {@code Map<String,String>}.
     *
     * <p>The traditional Alipay gateway returns a form-urlencoded outer body such as:
     * <pre>
     *   alipay_trade_refund_response={"code":"10000",...}&amp;sign=xxx
     * </pre>
     * This method first splits the outer form, extracts the inner JSON node
     * named after the method (e.g. {@code alipay_trade_refund_response}),
     * URL-decodes it, and parses it into a map. Fields like {@code code},
     * {@code msg}, {@code sub_code}, {@code sub_msg}, {@code trade_status},
     * and {@code trade_no} become map entries.</p>
     *
     * @param responseBody the raw response body, or {@code null}
     * @param method       the Alipay API method (e.g. {@code alipay.trade.refund})
     * @return a map of the inner response node; empty map on parse failure
     * @deprecated SDK 稳定后移除,仅作为过渡期 fallback 使用。
     */
    @Deprecated
    private Map<String, String> parseAlipayResponse(String responseBody, String method) {
        if (responseBody == null || responseBody.isBlank()) {
            return new LinkedHashMap<>();
        }
        String nodeKey = method.replace(".", "_") + "_response";
        try {
            // Parse the outer form-urlencoded body, keeping the signed node and its signature
            String innerJson = null;
            String sign = null;
            for (String pair : responseBody.split("&")) {
                int idx = pair.indexOf('=');
                if (idx > 0) {
                    String key = pair.substring(0, idx);
                    String value = idx + 1 < pair.length()
                            ? URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
                            : "";
                    if (nodeKey.equals(key)) {
                        innerJson = value;
                    } else if ("sign".equals(key)) {
                        sign = value;
                    }
                }
            }

            // SECURITY: this fallback parses whatever the gateway returned, and it is reached
            // from a catch block -- including the catch for AlipayApiException raised by the
            // SDK's own CHECK_SIGN_ERROR. Verifying nothing here meant a forged response could
            // report a successful refund, or a TRADE_SUCCESS payment for money never received,
            // simply by making the SDK call fail first. Every response must now carry a valid
            // RSA2 signature over the signed node before any of it is trusted.
            if (innerJson == null) {
                log.error("Alipay response contains no {} node; refusing unverified response", nodeKey);
                return new LinkedHashMap<>();
            }
            if (sign == null || sign.isBlank()) {
                log.error("Alipay response is missing 'sign'; refusing unverified response for {}", method);
                return new LinkedHashMap<>();
            }
            String publicKey = properties.getAlipayPublicKey();
            if (publicKey == null || publicKey.isBlank()) {
                log.error("Alipay public key is not configured; refusing unverified response for {}", method);
                return new LinkedHashMap<>();
            }
            if (!AlipaySignature.rsaCheck(innerJson, sign, publicKey,
                    StandardCharsets.UTF_8.name(), "RSA2")) {
                log.error("Alipay response signature verification FAILED for {}; refusing response", method);
                return new LinkedHashMap<>();
            }

            return OBJECT_MAPPER.readValue(innerJson, new TypeReference<Map<String, String>>() {});
        } catch (Exception e) {
            log.error("Failed to parse Alipay response: {}", e.getMessage(), e);
            return new LinkedHashMap<>();
        }
    }
}
