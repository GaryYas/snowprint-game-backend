package com.snowprint.game.external;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.common.GameProperties;

/** PlayerProfile Service, used as given. */
@Component
public class ProfileClient {

    private record DisplayName(String playerId, String displayName) {
    }

    private final RestClient rest;
    private final ResilientCaller caller;

    ProfileClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory, GameProperties properties,
                  ResilientCaller caller) {
        this.rest = builder.requestFactory(factory).baseUrl(properties.external().profileUrl()).build();
        this.caller = caller;
    }

    public String displayName(String playerId) {
        DisplayName name = caller.call("profile", () -> rest.get()
                .uri("/getPlayerDisplayName/{playerId}", playerId)
                .retrieve()
                .body(DisplayName.class));
        return name == null ? null : name.displayName();
    }
}
