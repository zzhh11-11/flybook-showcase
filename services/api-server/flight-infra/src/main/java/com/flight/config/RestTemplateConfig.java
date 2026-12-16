package com.flight.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.List;

/**
 * RestTemplate configuration with:
 * <ul>
 *   <li>Timeouts read from YAML (ai.service.connect-timeout / ai.service.read-timeout)</li>
 *   <li>Auth interceptor: injects {@code X-API-Key} header on calls to the AI service</li>
 * </ul>
 */
@Slf4j
@Configuration
public class RestTemplateConfig {

    /** Default connect timeout (ms) if YAML property is absent. */
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;
    /** Default read timeout (ms) if YAML property is absent. */
    private static final int DEFAULT_READ_TIMEOUT_MS = 30000;

    @Value("${ai.service.base-url:http://localhost:8000}")
    private String aiBaseUrl;

    @Value("${ai.service.api-key:}")
    private String aiApiKey;

    @Value("${ai.service.connect-timeout:5000}")
    private int connectTimeoutMs;

    @Value("${ai.service.read-timeout:30000}")
    private int readTimeoutMs;

    @Bean
    public RestTemplate restTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int connectTimeout = connectTimeoutMs > 0 ? connectTimeoutMs : DEFAULT_CONNECT_TIMEOUT_MS;
        int readTimeout = readTimeoutMs > 0 ? readTimeoutMs : DEFAULT_READ_TIMEOUT_MS;
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);

        log.info("RestTemplate configured: connectTimeout={}ms, readTimeout={}ms",
                connectTimeout, readTimeout);

        RestTemplate restTemplate = new RestTemplate(factory);

        // Add auth interceptor for AI service calls
        if (aiApiKey != null && !aiApiKey.isBlank()) {
            restTemplate.setInterceptors(List.of(new AiServiceAuthInterceptor(aiBaseUrl, aiApiKey)));
            log.info("AI service auth interceptor registered (baseUrl={})", aiBaseUrl);
        } else {
            log.warn("No ai.service.api-key configured — AI service calls will NOT be authenticated");
        }

        return restTemplate;
    }

    /**
     * Interceptor that adds {@code X-API-Key} header to requests matching the AI service base URL.
     */
    static class AiServiceAuthInterceptor implements ClientHttpRequestInterceptor {

        private final String aiBaseUrl;
        private final String apiKey;

        AiServiceAuthInterceptor(String aiBaseUrl, String apiKey) {
            this.aiBaseUrl = aiBaseUrl;
            this.apiKey = apiKey;
        }

        @Override
        public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                             ClientHttpRequestExecution execution) throws IOException {
            String uri = request.getURI().toString();
            // Only add the header to AI service calls
            if (uri.startsWith(aiBaseUrl)) {
                request.getHeaders().add("X-API-Key", apiKey);
                log.debug("Added X-API-Key to AI service request: {}", uri);
            }
            return execution.execute(request, body);
        }
    }
}