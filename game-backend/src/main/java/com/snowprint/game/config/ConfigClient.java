package com.snowprint.game.config;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.ResilientCaller;
import com.snowprint.game.config.GameConfig;

/** Config Service, used as given. */
@Component
public class ConfigClient {

    private final RestClient rest;
    private final ResilientCaller caller;

    ConfigClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory, GameProperties properties,
                 ResilientCaller caller) {
        this.rest = builder.requestFactory(factory).baseUrl(properties.external().configUrl()).build();
        this.caller = caller;
    }

    /**
     * Fetches the game config from the Config service.
     *
     * @return the config with all levels
     * @throws IllegalStateException if the service answered without a body
     * @throws RuntimeException if the call failed, timed out or was rejected by the bulkhead or circuit breaker
     */
    public GameConfig fetchConfig() {
        GameConfig config = caller.call("config", () -> rest.get()
                .uri("/getConfig")
                .retrieve()
                .body(GameConfig.class));
        if (config == null) {
            throw new IllegalStateException("Config service returned no body");
        }
        return config;
    }
}
