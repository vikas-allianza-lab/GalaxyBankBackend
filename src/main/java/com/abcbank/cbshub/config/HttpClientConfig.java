package com.abcbank.cbshub.config;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(CbsHubProperties.class)
public class HttpClientConfig {
    @Bean
    RestClient mintCoreRestClient(CbsHubProperties properties) {
        Duration timeout = properties.getDefaultTimeout();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory).build();
    }
}
