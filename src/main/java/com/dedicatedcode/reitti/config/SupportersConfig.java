package com.dedicatedcode.reitti.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * Client used to fetch the remote supporters file. It is kept separate from the shared
 * application {@code restTemplate} with a short timeout so a slow or unreachable static file
 * host can never block the request that renders the supporters page.
 */
@Configuration
public class SupportersConfig {

    @Bean
    public RestTemplate supportersRestTemplate(
            @Value("${reitti.supporters.timeout-seconds:3}") long timeoutSeconds) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return new RestTemplate(requestFactory);
    }
}
