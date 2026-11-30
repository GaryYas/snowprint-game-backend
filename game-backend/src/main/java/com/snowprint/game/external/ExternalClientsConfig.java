package com.snowprint.game.external;

import java.net.http.HttpClient;
import java.util.concurrent.Executors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.snowprint.game.common.GameProperties;

/** One HTTP client (JDK HttpClient, HTTP/1.1) with connect and read timeouts for all external calls. */
@Configuration
class ExternalClientsConfig {

    @Bean
    JdkClientHttpRequestFactory externalRequestFactory(GameProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.external().connectTimeout())
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(properties.external().readTimeout());
        return factory;
    }

    @Bean
    RestClient leaderboardRestClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory,
                                     GameProperties properties) {
        return builder.clone().requestFactory(factory).baseUrl(properties.external().leaderboardUrl()).build();
    }

    @Bean
    RestClient profileRestClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory,
                                 GameProperties properties) {
        return builder.clone().requestFactory(factory).baseUrl(properties.external().profileUrl()).build();
    }

    @Bean
    RestClient newsRestClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory,
                              GameProperties properties) {
        return builder.clone().requestFactory(factory).baseUrl(properties.external().newsUrl()).build();
    }

    @Bean
    RestClient configRestClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory,
                                GameProperties properties) {
        return builder.clone().requestFactory(factory).baseUrl(properties.external().configUrl()).build();
    }
}
