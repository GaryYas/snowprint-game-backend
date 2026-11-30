package com.snowprint.game.external;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.external.ExternalModels.GameConfig;

/** Config Service, used as given. */
@Component
public class ConfigClient {

    private final RestClient rest;
    private final ResilientCaller caller;

    ConfigClient(@Qualifier("configRestClient") RestClient rest, ResilientCaller caller) {
        this.rest = rest;
        this.caller = caller;
    }

    public GameConfig fetch() {
        GameConfig config = caller.call("config", true, () -> rest.get()
                .uri("/getConfig")
                .retrieve()
                .body(GameConfig.class));
        if (config == null) {
            throw new IllegalStateException("Config service returned no body");
        }
        return config;
    }
}
