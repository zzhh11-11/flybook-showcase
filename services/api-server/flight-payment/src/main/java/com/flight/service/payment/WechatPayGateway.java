package com.flight.service.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;

/**
 * WeChat Pay API v3 gateway — real implementation.
 *
 * Communicates directly with the WeChat Pay API v3 endpoints using
 * java.net.http.HttpClient and manual WECHATPAY2-SHA256-RSA2048 signing.
 * No external SDK runtime required (the wechatpay-java dependency in pom.xml
 * is available for future SDK-based refactoring without code changes).
 *
 * Supported operations:
 *   - Native payment (QR code): POST /v3/pay/transactions/native
 *   - Domestic refund:          POST /v3/refund/domestic/refunds
 *   - Callback verification:    signature check + AES-256-GCM decryption
 *
 * When disabled (payment.wechat.enabled=false or missing credentials),
 * returns a clear error suggesting the SIMULATED channel.
 *
 * References:
 *   - https://pay.weixin.qq.com/doc/v3/merchant/4012791856 (Native 支付)
 *   - https://pay.weixin.qq.com/doc/v3/merchant/4012791861 (退款)
 *   - https://pay.weixin.qq.com/doc/v3/merchant/4013053298 (回调通知)
 */
@Slf4j
@Component
public class WechatPayGateway implements PaymentGateway {

    // -----------------------------------------------------------------------
    // Configuration (injected via @Value with env-var fallbacks)
    // -----------------------------------------------------------------------

    @Value("${payment.wechat.enabled:false}")
    private boolean enabled;

    @Value("${payment.wechat.app-id:${WECHAT_APP_ID:}}")
    private String appId;

    @Value("${payment.wechat.mch-id:${WECHAT_MCH_ID:}}")
    private String mchId;

    @Value("${payment.wechat.api-v3-key:${WECHAT_API_V3_KEY:}}")
    private String apiV3Key;

    @Value("${payment.wechat.private-key:${WECHAT_PRIVATE_KEY:}}")
    private String privateKeyPem;

    @Value("${payment.wechat.serial-no:${WECHAT_SERIAL_NO:}}")
    private String serialNo;

    @Value("${payment.wechat.wechat-public-key:${WECHAT_PUBLIC_KEY:}}")
    private String wechatPublicKeyPem;

    @Value("${payment.wechat.notify-url:${WECHAT_NOTIFY_URL:http://localhost:8080/api/payment/wechat/notify}}")
    private String notifyUrl;

    /**
     * WeChat Pay API v3 base URL. Production default.
     * <p>
     * WeChat Pay v3 does NOT provide a public sandbox environment like Alipay does.
     * To test WeChat Pay integration you must either:
     * <ul>
     *   <li>Apply for a WeChat merchant account (requires business qualification) and
     *       use the production endpoint with low-amount test transactions, or</li>
     *   <li>Apply for a WeChat Pay sandbox account separately by contacting
     *       WeChat Pay technical support (需联系微信支付技术支持单独申请沙箱).</li>
     * </ul>
     * If you have obtained sandbox credentials, set {@code payment.wechat.sandbox=true}
     * and configure {@code payment.wechat.sandbox-api-base-url} with your sandbox endpoint.
     * Otherwise, use the SIMULATED or MOCK payment channel for development/testing.
     */
    @Value("${payment.wechat.api-base-url:https://api.mch.weixin.qq.com}")
    private String apiBaseUrl;

    /** Whether to use WeChat Pay sandbox/test environment (requires separate application). */
    @Value("${payment.wechat.sandbox:false}")
    private boolean sandbox;

    /**
     * Sandbox API base URL. Only used when {@link #sandbox} is true and this value is non-empty.
     * If sandbox mode is enabled but no sandbox URL is configured, a warning is logged and
     * the production URL ({@link #apiBaseUrl}) is used as fallback.
     */
    @Value("${payment.wechat.sandbox-api-base-url:}")
    private String sandboxApiBaseUrl;

    // -----------------------------------------------------------------------
    // Runtime state
    // -----------------------------------------------------------------------

    private PrivateKey loadedPrivateKey;
    private PublicKey loadedWechatPublicKey;
    private boolean ready;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String HEX_CHARS = "0123456789ABCDEF";
    private static final String SIGN_ALGORITHM_HEADER = "WECHATPAY2-SHA256-RSA2048";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int TXN_HEX_LENGTH = 4;
    private static final int NONCE_LENGTH = 32;
    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int REQUEST_TIMEOUT_SECONDS = 30;
    private static final int HTTP_OK_MIN = 200;
    private static final int HTTP_OK_MAX = 300;
    private static final int GCM_AUTH_TAG_LENGTH_BITS = 128;
    private final SecureRandom secureRandom = new SecureRandom();

    /** HTTP client with sensible timeouts for payment API calls. */
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .build();

    // -----------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------

    @PostConstruct
    public void init() {
        // Resolve sandbox API base URL if sandbox mode is enabled
        if (sandbox) {
            if (sandboxApiBaseUrl != null && !sandboxApiBaseUrl.isBlank()) {
                log.info("WeChat Pay sandbox mode enabled — overriding apiBaseUrl: {} -> {}",
                        apiBaseUrl, sandboxApiBaseUrl);
                apiBaseUrl = sandboxApiBaseUrl;
            } else {
                log.warn("WeChat Pay sandbox mode enabled but no sandbox-api-base-url configured. "
                        + "Using production URL ({}). "
                        + "WeChat Pay v3 sandbox requires separate application — contact WeChat Pay support. "
                        + "For local testing prefer the SIMULATED or MOCK payment channel.",
                        apiBaseUrl);
            }
        }

        if (!enabled || appId == null || appId.isEmpty() || mchId == null || mchId.isEmpty()) {
            log.info("WeChat Pay not configured (enabled={}, appId={}, mchId={}, sandbox={}), "
                    + "WechatPayGateway disabled. Use SIMULATED channel for testing.",
                    enabled,
                    appId != null && !appId.isEmpty() ? "configured" : "empty",
                    mchId != null && !mchId.isEmpty() ? "configured" : "empty",
                    sandbox);
            ready = false;
            return;
        }

        if (sandbox) {
            log.info("WeChat Pay running in SANDBOX mode — test credentials only, no real transactions.");
        }

        try {
            // Load merchant private key (PKCS#8 PEM)
            loadedPrivateKey = loadPrivateKey(privateKeyPem);
            log.info("WeChat Pay merchant private key loaded: serialNo={}", serialNo);

            // Load WeChat platform public key (for callback verification)
            if (wechatPublicKeyPem != null && !wechatPublicKeyPem.isBlank()) {
                loadedWechatPublicKey = loadPublicKey(wechatPublicKeyPem);
                log.info("WeChat Pay platform public key loaded");
            } else {
                log.warn("WeChat platform public key not configured — callback verification will be skipped. "
                        + "Set payment.wechat.wechat-public-key or WECHAT_PUBLIC_KEY env var.");
            }

            ready = true;
            log.info("WeChat Pay gateway initialized: mchId={}, serialNo={}, apiBaseUrl={}, sandbox={}",
                    mchId, serialNo, apiBaseUrl, sandbox);
        } catch (Exception e) {
            log.error("Failed to initialize WeChat Pay gateway", e);
            ready = false;
        }
    }

    // -----------------------------------------------------------------------
    // PaymentGateway contract
    // -----------------------------------------------------------------------

    @Override
    public String getChannel() {
        return "WECHAT";
    }

    /** WeChat Pay is only offered once configuration and key exchange succeeded. */
    @Override
    public boolean isAvailable() {
        return ready;
    }

    /**
     * Initiate a WeChat Pay Native payment (QR code).
     *
     * Calls POST /v3/pay/transactions/native and returns a {@code code_url}
     * that the frontend renders as a QR code. The user scans this with WeChat
     * to complete payment.
     *
     * @return PayResult with codeUrl in {@code payForm} field and status PROCESSING.
     */
    @Override
    public PayResult pay(PayRequest request) {
        if (!ready) {
            log.warn("WeChat Pay disabled or not initialized. Use SIMULATED channel instead.");
            return PayResult.fail("WeChat Pay is not configured. Use SIMULATED payment channel.");
        }

        String txnNo = generateTransactionNo();

        log.info("WeChat Native payment initiated: orderNo={}, orderId={}, amount={}, txnNo={}",
                request.orderNo(), request.orderId(), request.amount(), txnNo);

        try {
            // WeChat Pay amounts are in fen (分), i.e. RMB * 100
            long amountInFen = request.amount().movePointRight(2).longValueExact();

            // Build request body per WeChat Pay API v3 spec
            String body = String.format(
                    "{"
                    + "\"appid\":\"%s\","
                    + "\"mchid\":\"%s\","
                    + "\"description\":\"Flight Booking - %s\","
                    + "\"out_trade_no\":\"%s\","
                    + "\"notify_url\":\"%s\","
                    + "\"amount\":{"
                    +   "\"total\":%d,"
                    +   "\"currency\":\"CNY\""
                    + "}"
                    + "}",
                    escapeJson(appId),
                    escapeJson(mchId),
                    escapeJson(request.orderNo()),
                    escapeJson(request.orderNo()),
                    escapeJson(notifyUrl),
                    amountInFen
            );

            String urlPath = "/v3/pay/transactions/native";
            String responseBody = sendApiRequest("POST", urlPath, body);

            // Parse code_url from response
            JsonNode root = OBJECT_MAPPER.readTree(responseBody);
            String codeUrl = root.has("code_url") ? root.get("code_url").asText() : null;

            if (codeUrl == null || codeUrl.isEmpty()) {
                log.error("WeChat Native payment response missing code_url: {}", responseBody);
                return PayResult.fail("WECHAT_ERROR: No code_url in response");
            }

            log.info("WeChat Native payment succeeded: txnNo={}, codeUrl={}", txnNo, codeUrl);
            return PayResult.pending(txnNo, codeUrl, null);

        } catch (Exception e) {
            log.error("WeChat Native payment failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("WECHAT_PAY_ERROR: " + e.getMessage());
        }
    }

    /**
     * Process a refund via WeChat Pay.
     *
     * Calls POST /v3/refund/domestic/refunds. The refund amount must not
     * exceed the original payment amount.
     *
     * <p>Two fields are easy to get wrong here and both cost real money:</p>
     * <ul>
     *   <li>{@code amount.total} is 原支付交易的订单总金额, not the amount refunded by this
     *       call. Refunding a leg of a split refund (see {@code PaymentService}'s change-chain
     *       split) sends the per-leg amount; reporting that as {@code total} understates the
     *       order and makes the gateway reject later legs as "超过原订单支付金额".</li>
     *   <li>{@code out_refund_no} must be reused when retrying: 同一退款单号多次请求只退一笔.
     *       Minting a fresh number per attempt turns a timeout retry into a second refund.</li>
     * </ul>
     */
    @Override
    public PayResult refund(PayRequest request) {
        if (!ready) {
            log.warn("WeChat Pay disabled or not initialized. Cannot process refund.");
            return PayResult.fail("WeChat Pay is not configured");
        }

        String refundTxnNo = request.refundNo() == null || request.refundNo().isBlank()
                ? generateTransactionNo()
                : request.refundNo();

        log.info("WeChat refund initiated: orderNo={}, orderId={}, amount={}, refundTxnNo={}",
                request.orderNo(), request.orderId(), request.amount(), refundTxnNo);

        try {
            long amountInFen = request.amount().movePointRight(2).longValueExact();
            BigDecimal originalAmount = request.originalAmount() == null
                    ? request.amount()
                    : request.originalAmount();
            long totalInFen = originalAmount.movePointRight(2).longValueExact();

            String body = String.format(
                    "{"
                    + "\"out_trade_no\":\"%s\","
                    + "\"out_refund_no\":\"%s\","
                    + "\"amount\":{"
                    +   "\"refund\":%d,"
                    +   "\"total\":%d,"
                    +   "\"currency\":\"CNY\""
                    + "}"
                    + "}",
                    escapeJson(request.orderNo()),
                    escapeJson(refundTxnNo),
                    amountInFen,
                    totalInFen
            );

            String urlPath = "/v3/refund/domestic/refunds";
            String responseBody = sendApiRequest("POST", urlPath, body);

            // Parse status from response
            JsonNode root = OBJECT_MAPPER.readTree(responseBody);
            String status = root.has("status") ? root.get("status").asText() : "UNKNOWN";

            log.info("WeChat refund response: refundTxnNo={}, status={}", refundTxnNo, status);

            if ("SUCCESS".equals(status)) {
                return PayResult.success(refundTxnNo, "REFUND_SUCCESS");
            } else if ("PROCESSING".equals(status)) {
                return PayResult.pending(refundTxnNo, null, null);
            } else {
                return PayResult.fail("WECHAT_REFUND_FAILED: " + status);
            }

        } catch (Exception e) {
            log.error("WeChat refund failed for orderNo={}: {}", request.orderNo(), e.getMessage(), e);
            return PayResult.fail("WECHAT_REFUND_ERROR: " + e.getMessage());
        }
    }

    /**
     * Verify the authenticity of a WeChat Pay callback.
     *
     * Expects these special keys in the params map (populated by the controller):
     *   _wechat_body      — raw JSON body from the callback POST (required)
     *   _wechat_timestamp — Wechatpay-Timestamp header (required)
     *   _wechat_nonce     — Wechatpay-Nonce header (required)
     *   _wechat_signature — Wechatpay-Signature header (required)
     *   _wechat_serial    — Wechatpay-Serial header (optional, logged for auditing)
     *
     * On success, the following normalized keys are put back into the same map
     * for downstream processing by PaymentService.handlePaymentNotify():
     *   out_trade_no   — merchant order number
     *   trade_status   — WeChat trade_state mapped to our status
     *   trade_no       — WeChat transaction_id
     *   buyer_id       — payer's openid
     *
     * @param params mutable map; header/body keys consumed and result keys added
     * @return true if the callback is authentic and was successfully decrypted
     */
    @Override
    public boolean verifyCallback(Map<String, String> params) {
        if (!ready) {
            log.warn("WeChat Pay not configured — rejecting callback (payment.wechat.enabled=false or credentials missing)");
            return false;
        }

        // Extract special keys set by the controller
        String body         = params.remove("_wechat_body");
        String timestamp    = params.remove("_wechat_timestamp");
        String nonce        = params.remove("_wechat_nonce");
        String signature    = params.remove("_wechat_signature");
        String serial       = params.remove("_wechat_serial");

        if (body == null || body.isEmpty() || timestamp == null || nonce == null || signature == null) {
            log.error("WeChat callback missing required verification fields: "
                    + "body={}, timestamp={}, nonce={}, signature={}",
                    body != null, timestamp != null, nonce != null, signature != null);
            return false;
        }

        try {
            // Step 1: Verify the HTTP signature using WeChat platform public key
            String canonical = timestamp + "\n" + nonce + "\n" + body + "\n";

            if (loadedWechatPublicKey != null) {
                Signature sig = Signature.getInstance("SHA256withRSA");
                sig.initVerify(loadedWechatPublicKey);
                sig.update(canonical.getBytes(StandardCharsets.UTF_8));
                boolean verified = sig.verify(Base64.getDecoder().decode(signature));

                if (!verified) {
                    log.error("WeChat callback signature verification FAILED: serial={}", serial);
                    return false;
                }
                log.info("WeChat callback signature verified: serial={}", serial);
            } else {
                log.warn("WeChat platform public key not configured — skipping signature verification. "
                        + "Set WECHAT_PUBLIC_KEY to enable callback security.");
            }

            // Step 2: Parse the callback JSON to extract the encrypted resource
            JsonNode root = OBJECT_MAPPER.readTree(body);
            JsonNode resource = root.get("resource");
            if (resource == null) {
                log.error("WeChat callback missing 'resource' field: {}", body);
                return false;
            }

            String algorithm    = resource.has("algorithm")    ? resource.get("algorithm").asText()    : "AEAD_AES_256_GCM";
            String ciphertext   = resource.has("ciphertext")   ? resource.get("ciphertext").asText()   : null;
            String resNonce     = resource.has("nonce")        ? resource.get("nonce").asText()        : "";
            String assocData    = resource.has("associated_data") ? resource.get("associated_data").asText() : "";

            if (ciphertext == null || ciphertext.isEmpty()) {
                log.error("WeChat callback resource missing ciphertext");
                return false;
            }

            // Step 3: Decrypt the resource using AES-256-GCM with API v3 key
            if (apiV3Key == null || apiV3Key.isEmpty()) {
                log.error("WeChat API v3 key not configured, cannot decrypt callback resource");
                return false;
            }

            if (!"AEAD_AES_256_GCM".equals(algorithm)) {
                log.warn("WeChat callback uses unexpected algorithm: {}, attempting AES-256-GCM anyway",
                        algorithm);
            }

            String decrypted = decryptAes256Gcm(ciphertext, resNonce, assocData, apiV3Key);

            // Step 4: Extract normalized payment fields from the decrypted JSON
            JsonNode orderInfo = OBJECT_MAPPER.readTree(decrypted);
            extractPaymentFields(orderInfo, params);

            return true;

        } catch (NoSuchAlgorithmException | InvalidKeyException | SignatureException
                 | IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException
                 | NoSuchPaddingException | InvalidAlgorithmParameterException
                 | IllegalBlockSizeException | BadPaddingException e) {
            log.error("WeChat callback verification error", e);
            return false;
        }
    }

    /**
     * Extract normalized payment fields from the decrypted callback JSON
     * and populate them into the params map.
     */
    private void extractPaymentFields(JsonNode orderInfo, Map<String, String> params) {
        String outTradeNo  = orderInfo.has("out_trade_no")  ? orderInfo.get("out_trade_no").asText()  : null;
        String tradeState  = orderInfo.has("trade_state")   ? orderInfo.get("trade_state").asText()   : null;
        String transactionId = orderInfo.has("transaction_id") ? orderInfo.get("transaction_id").asText() : null;

        if (outTradeNo != null) {
            params.put("out_trade_no", outTradeNo);
        }
        if (tradeState != null) {
            params.put("trade_status", tradeState);
        }
        if (transactionId != null) {
            params.put("trade_no", transactionId);
        }
        // Extract payer openid if available
        if (orderInfo.has("payer") && orderInfo.get("payer").has("openid")) {
            params.put("buyer_id", orderInfo.get("payer").get("openid").asText());
        }

        log.info("WeChat callback decrypted: out_trade_no={}, trade_state={}, transaction_id={}",
                outTradeNo, tradeState, transactionId);
    }

    // -----------------------------------------------------------------------
    // Internal: HTTP signing + API call
    // -----------------------------------------------------------------------

    /**
     * Send a signed request to the WeChat Pay API v3 endpoint.
     *
     * Constructs the WECHATPAY2-SHA256-RSA2048 Authorization header,
     * performs the HTTP call, checks status codes, and returns the
     * response body as a UTF-8 string.
     */
    private String sendApiRequest(String method, String urlPath, String body) throws Exception {
        long timestamp = System.currentTimeMillis() / 1000;
        String nonce = generateNonce(NONCE_LENGTH);

        // Canonical string for signing: METHOD\nURL_PATH\nTIMESTAMP\nNONCE\nBODY\n
        String canonical = method + "\n" + urlPath + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";

        String signature = signWithRsa256(canonical);

        // Build the Authorization header
        String authorization = String.format(
                "%s mchid=\"%s\",nonce_str=\"%s\",signature=\"%s\",timestamp=\"%d\",serial_no=\"%s\"",
                SIGN_ALGORITHM_HEADER, mchId, nonce, signature, timestamp, serialNo);

        String fullUrl = apiBaseUrl + urlPath;

        log.debug("WeChat API request: {} {} (len={}B)", method, urlPath, body.length());

        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(fullUrl))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "FlightBooking/1.0 wechatpay-java/0.4.13")
                .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .build();

        HttpResponse<String> httpResp = HTTP_CLIENT.send(httpReq, HttpResponse.BodyHandlers.ofString());

        int statusCode = httpResp.statusCode();
        String responseBody = httpResp.body();

        if (statusCode >= HTTP_OK_MIN && statusCode < HTTP_OK_MAX) {
            log.debug("WeChat API response: {} (len={}B)", statusCode,
                    responseBody != null ? responseBody.length() : 0);
            return responseBody;
        }

        // Non-2xx response: parse error details from WeChat error format
        String errorMessage = parseWechatError(responseBody, statusCode);
        log.error("WeChat API error: HTTP {} {} — {}", statusCode, urlPath, errorMessage);
        throw new RuntimeException(errorMessage);
    }

    /**
     * Sign a string with RSA-SHA256 using the merchant private key.
     */
    private String signWithRsa256(String content) throws Exception {
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(loadedPrivateKey);
        sig.update(content.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    // -----------------------------------------------------------------------
    // Internal: AES-256-GCM decryption (callback resource)
    // -----------------------------------------------------------------------

    /**
     * Decrypt the WeChat Pay callback resource ciphertext using AES-256-GCM.
     *
     * WeChat Pay API v3 encrypts the notification body with the API v3 key
     * (32-character string set in the merchant dashboard) using AES-256-GCM.
     *
     * @param ciphertext     Base64-encoded ciphertext from resource.ciphertext
     * @param nonce          12-byte nonce from resource.nonce
     * @param associatedData associated_data from resource (may be empty)
     * @param key            API v3 key (32 bytes)
     * @return decrypted plaintext JSON string
     */
    private String decryptAes256Gcm(String ciphertext, String nonce, String associatedData, String key)
            throws NoSuchAlgorithmException, NoSuchPaddingException, InvalidKeyException,
                   InvalidAlgorithmParameterException, IllegalBlockSizeException, BadPaddingException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKeySpec keySpec = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES");
        GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_AUTH_TAG_LENGTH_BITS, nonce.getBytes(StandardCharsets.UTF_8));
        cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec);
        if (associatedData != null && !associatedData.isEmpty()) {
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        }
        byte[] decrypted = cipher.doFinal(Base64.getDecoder().decode(ciphertext));
        return new String(decrypted, StandardCharsets.UTF_8);
    }

    // -----------------------------------------------------------------------
    // Internal: key loading utilities
    // -----------------------------------------------------------------------

    /**
     * Load a PKCS#8 PEM private key from a string.
     * Accepts the key with or without BEGIN/END markers and whitespace.
     */
    private PrivateKey loadPrivateKey(String pem) throws Exception {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("Private key is empty");
        }
        String stripped = pem
                .replaceAll("-----(?:BEGIN|END) (?:RSA )?PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        byte[] keyBytes = Base64.getDecoder().decode(stripped);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        return kf.generatePrivate(spec);
    }

    /**
     * Load an X.509 PEM public key from a string.
     * Accepts the key with or without BEGIN/END markers and whitespace.
     */
    private PublicKey loadPublicKey(String pem) throws Exception {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("Public key is empty");
        }
        String stripped = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("-----BEGIN CERTIFICATE-----", "")
                .replace("-----END CERTIFICATE-----", "")
                .replaceAll("\\s", "");
        byte[] keyBytes = Base64.getDecoder().decode(stripped);
        X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        return kf.generatePublic(spec);
    }

    // -----------------------------------------------------------------------
    // Internal: helpers
    // -----------------------------------------------------------------------

    /**
     * Generate a WeChat Pay transaction number: WX{yyyyMMdd}{4 random hex chars}
     */
    private String generateTransactionNo() {
        String date = LocalDate.now().format(DATE_FMT);
        StringBuilder hex = new StringBuilder(TXN_HEX_LENGTH);
        for (int i = 0; i < TXN_HEX_LENGTH; i++) {
            hex.append(HEX_CHARS.charAt(secureRandom.nextInt(HEX_CHARS.length())));
        }
        return "WX" + date + hex;
    }

    /**
     * Generate a cryptographically random nonce string of the given length.
     */
    private String generateNonce(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(HEX_CHARS.charAt(secureRandom.nextInt(HEX_CHARS.length())));
        }
        return sb.toString();
    }

    /**
     * Escape a string for safe inclusion in a JSON string value.
     */
    private String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * Parse a WeChat Pay error response body into a human-readable message.
     */
    private String parseWechatError(String responseBody, int statusCode) {
        try {
            if (responseBody == null || responseBody.isEmpty()) {
                return "HTTP " + statusCode + " (empty body)";
            }
            JsonNode root = OBJECT_MAPPER.readTree(responseBody);
            String code    = root.has("code")    ? root.get("code").asText()    : "UNKNOWN";
            String message = root.has("message") ? root.get("message").asText() : "No message";
            return "WECHAT_" + code + ": " + message;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return "HTTP " + statusCode + ": " + responseBody;
        }
    }
}