package com.snowprint.game.external;

import java.net.http.HttpClient;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import com.snowprint.game.common.GameProperties;

/** One HTTP client (JDK HttpClient, HTTP/1.1) with connect and read timeouts for all external calls. */
@Configuration
class ExternalClientsConfig {

    @Bean
    JdkClientHttpRequestFactory externalRequestFactory(GameProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.external().connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(properties.external().readTimeout());
        return factory;
    }
}
