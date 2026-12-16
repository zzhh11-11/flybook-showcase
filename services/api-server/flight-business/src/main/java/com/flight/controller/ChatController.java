package com.flight.controller;

import com.flight.dto.response.Result;
import com.flight.util.CallerTokenResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Locale;
import java.util.Map;

/**
 * AI chat and recommendation proxy controller.
 *
 * Endpoints are publicly accessible (see {@code SecurityConfig}) so browsing
 * users can use the customer-service bot without logging in. Input validation
 * and path-traversal sanitisation are applied to prevent proxy abuse.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Validated
public class ChatController {

    private static final Logger LOG = LoggerFactory.getLogger(ChatController.class);

    /** Maximum characters for the chat message body (prevents token-exhaustion attacks). */
    private static final int MAX_CHAT_LENGTH = 4000;

    /** Maximum characters for a city name (longest official city name is ~85 chars). */
    private static final int MAX_CITY_LENGTH = 100;

    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_SERVICE_UNAVAILABLE = 503;
    private static final char CONTROL_CHAR_MAX = 0x20;
    private static final char DEL_CHAR = 0x7f;

    private final RestTemplate restTemplate;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String aiBaseUrl;

    /**
     * Path of the chat endpoint on the Python AI service.
     * <p>
     * DEFECT D-07: this used to be hard-coded to {@code /api/chat}, a route the
     * AI service never exposed — every chat request therefore 404'd upstream and
     * was reported to the user as "AI助手暂时不可用" (surfaced as "网络异常").
     * Configurable so the AI service can move its route without a redeploy here.
     */
    @Value("${ai.service.chat-path:/api/rag/langgraph/chat}")
    private String aiChatPath;

    @PostMapping("/chat")
    public Result<?> chat(@RequestBody Map<String, Object> request, HttpServletRequest httpRequest) {
        // Reject oversized chat payloads to prevent token-exhaustion attacks
        // on the AI service (each token costs money).
        Object message = request.get("message");
        if (message instanceof String msg && msg.length() > MAX_CHAT_LENGTH) {
            return Result.fail(HTTP_BAD_REQUEST, "消息内容过长，请限制在" + MAX_CHAT_LENGTH + "字以内");
        }

        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> aiResponse = restTemplate.exchange(
                    aiBaseUrl + aiChatPath,
                    HttpMethod.POST,
                    callerEntity(httpRequest, request),
                    Map.class).getBody();
            if (aiResponse != null && aiResponse.containsKey("reply")) {
                return Result.ok(aiResponse);
            }
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "AI助手返回了异常数据，请稍后重试");
        } catch (Exception e) {
            LOG.warn("AI chat proxy failed: {}", e.getMessage());
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "AI助手暂时不可用，请稍后重试");
        }
    }

    @GetMapping("/recommend/flights")
    public Result<?> recommendFlights(@RequestParam Map<String, String> params,
                                      HttpServletRequest httpRequest) {
        try {
            UriComponentsBuilder builder = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/flights/recommend");
            params.forEach((key, value) -> {
                if (key != null && value != null) {
                    builder.queryParam(sanitizeParam(key), sanitizeParam(value));
                }
            });
            String url = builder.build().toUriString();
            return Result.ok(callerGet(url, httpRequest));
        } catch (Exception e) {
            LOG.warn("Flight recommend proxy failed: {}", e.getMessage());
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "推荐服务暂时不可用");
        }
    }

    @GetMapping("/recommend/price-trend")
    public Result<?> recommendPriceTrend(@RequestParam Map<String, String> params,
                                         HttpServletRequest httpRequest) {
        try {
            UriComponentsBuilder builder = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/recommend/price-trend");
            params.forEach((key, value) -> {
                if (key != null && value != null) {
                    builder.queryParam(sanitizeParam(key), sanitizeParam(value));
                }
            });
            String url = builder.build().toUriString();
            return Result.ok(callerGet(url, httpRequest));
        } catch (Exception e) {
            LOG.warn("Price trend proxy failed: {}", e.getMessage());
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "价格趋势服务暂时不可用");
        }
    }

    @GetMapping("/recommend/for-you")
    public Result<?> recommendForYou(@RequestParam(value = "user_id", required = false) String userId,
                                     HttpServletRequest httpRequest) {
        try {
            UriComponentsBuilder builder = UriComponentsBuilder
                    .fromHttpUrl(aiBaseUrl + "/api/recommend/for-you");
            // The AI service authorises from the forwarded JWT and ignores this
            // parameter; it is kept only so existing callers do not break.
            if (userId != null && !userId.isBlank()) {
                builder.queryParam("user_id", sanitizeParam(userId));
            }
            String url = builder.build().toUriString();
            return Result.ok(callerGet(url, httpRequest));
        } catch (Exception e) {
            LOG.warn("Personalized recommend proxy failed: {}", e.getMessage());
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "推荐服务暂时不可用");
        }
    }

    /**
     * Proxy weather queries to the AI service.
     *
     * The {@code city} parameter is sanitised to prevent path-traversal
     * attacks (e.g. {@code ../admin} reaching unintended AI endpoints).
     * Only Chinese/English city names are expected; any path separators,
     * control characters, or excessive length are rejected.
     */
    @GetMapping("/weather/{city}")
    public Result<?> getWeather(@PathVariable("city") String city) {
        String safe = sanitizeCity(city);
        try {
            Map<?, ?> response = restTemplate.getForObject(
                    aiBaseUrl + "/api/weather/{city}", Map.class, safe);
            return Result.ok(response);
        } catch (Exception e) {
            LOG.warn("Weather proxy failed for city='{}': {}", safe, e.getMessage());
            return Result.fail(HTTP_SERVICE_UNAVAILABLE, "天气服务暂时不可用");
        }
    }

    // ------------------------------------------------------------------
    // Caller identity forwarding
    // ------------------------------------------------------------------

    /**
     * Build an outgoing entity carrying the caller's access token.
     *
     * <p>The AI service resolves the account from the JWT
     * ({@code _extract_caller_credentials} reads {@code Authorization: Bearer}
     * or the {@code access_token} cookie). Without this the proxy call is
     * anonymous, so personalised endpoints silently degrade to generic data.</p>
     */
    private HttpEntity<Object> callerEntity(HttpServletRequest httpRequest, Object body) {
        HttpHeaders headers = new HttpHeaders();
        String token = CallerTokenResolver.resolve(httpRequest);
        String authorization = CallerTokenResolver.authorizationHeader(token);
        if (authorization != null) {
            headers.set(HttpHeaders.AUTHORIZATION, authorization);
        } else {
            LOG.debug("No caller access token on {} — proxying to AI service anonymously",
                    httpRequest == null ? "?" : httpRequest.getRequestURI());
        }
        return new HttpEntity<>(body, headers);
    }

    /**
     * GET a downstream AI-service URL on behalf of the caller.
     *
     * @return the parsed response body, or {@code null} when the body was empty
     */
    private Map<?, ?> callerGet(String url, HttpServletRequest httpRequest) {
        ResponseEntity<Map> response = restTemplate.exchange(
                url, HttpMethod.GET, callerEntity(httpRequest, null), Map.class);
        return response.getBody();
    }

    // ------------------------------------------------------------------
    // Input sanitisation helpers
    // ------------------------------------------------------------------

    /**
     * Sanitise a city name for use as a URL path segment.
     *
     * Rejects values that:
     * <ul>
     *   <li>Contain path separators ({@code /}, {@code \\}, {@code ..})</li>
     *   <li>Contain URL-encoded path separators ({@code %2f}, {@code %5c})</li>
     *   <li>Exceed {@value #MAX_CITY_LENGTH} characters</li>
     *   <li>Contain only whitespace or are empty</li>
     * </ul>
     *
     * @throws ResponseStatusException (400) if the input is rejected.
     */
    static String sanitizeCity(String city) {
        if (city == null || city.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "城市名称不能为空");
        }
        String trimmed = city.trim();
        if (trimmed.length() > MAX_CITY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "城市名称过长（最多" + MAX_CITY_LENGTH + "个字符）");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("..") || lower.contains("/") || lower.contains("\\")
                || lower.contains("%2f") || lower.contains("%5c")
                || lower.contains("%00")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "城市名称包含无效字符");
        }
        // Reject control characters
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < CONTROL_CHAR_MAX || c == DEL_CHAR) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "城市名称包含控制字符");
            }
        }
        return trimmed;
    }

    /**
     * Sanitise a query parameter value for use in a URL.
     * Strips characters that could be used for HTTP parameter pollution
     * or header injection in the downstream request.
     */
    static String sanitizeParam(String value) {
        if (value == null) {
            return "";
        }
        // Strip newlines and carriage returns (header injection vectors)
        return value.replace("\r", "").replace("\n", "").trim();
    }
}
