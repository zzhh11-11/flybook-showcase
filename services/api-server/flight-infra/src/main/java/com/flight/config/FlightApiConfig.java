package com.flight.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "flight.api.aviation-stack")
@Data
public class FlightApiConfig {
    private String apiKey;
    private String baseUrl;
}
