package com.snowprint.game.external;

import java.net.http.HttpClient;

import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import com.snowprint.game.common.GameProperties;

/**
 * One HTTP client (JDK HttpClient, HTTP/1.1) with connect and read timeouts for all external
 * calls, applied to every {@code RestClient.Builder}, so no client can be built without timeouts.
 */
@Configuration
class ExternalClientsConfig {

    /**
     * Gives every {@code RestClient.Builder} the shared HTTP client with the external connect and
     * read timeouts.
     *
     * @param properties the external-call settings
     * @return the customizer Spring Boot applies to each builder
     */
    @Bean
    RestClientCustomizer externalTimeouts(GameProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.external().connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(properties.external().readTimeout());
        return builder -> builder.requestFactory(factory);
    }
}
