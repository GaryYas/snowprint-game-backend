package com.snowprint.game.external;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.external.ExternalModels.DisplayName;

/** PlayerProfile Service, used as given. */
@Component
public class ProfileClient {

    private final RestClient rest;
    private final ResilientCaller caller;

    ProfileClient(@Qualifier("profileRestClient") RestClient rest, ResilientCaller caller) {
        this.rest = rest;
        this.caller = caller;
    }

    public String displayName(String playerId) {
        DisplayName name = caller.call("profile", true, () -> rest.get()
                .uri("/getPlayerDisplayName/{playerId}", playerId)
                .retrieve()
                .body(DisplayName.class));
        return name == null ? null : name.displayName();
    }
}
