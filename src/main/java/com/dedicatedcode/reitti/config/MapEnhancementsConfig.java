package com.dedicatedcode.reitti.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * Client used to fetch the remote map-enhancements catalog. It is kept separate from the shared
 * application {@code restTemplate} with a short timeout so a slow or unreachable static file host
 * can never block the request that builds the map.
 */
@Configuration
public class MapEnhancementsConfig {

    @Bean
    public RestTemplate mapEnhancementsRestTemplate(
            @Value("${reitti.map.enhancements.timeout-seconds:3}") long timeoutSeconds) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return new RestTemplate(requestFactory);
    }
}