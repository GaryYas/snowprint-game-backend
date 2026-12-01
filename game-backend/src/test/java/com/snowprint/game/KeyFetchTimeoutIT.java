package com.snowprint.game;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Fetching the identity provider's public keys uses our external timeouts: a hanging key endpoint
 * fails the request quickly with 503 instead of holding it. A fresh application context, so no
 * keys are cached yet when the test starts.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class KeyFetchTimeoutIT extends IntegrationTest {

    @Test
    void aHangingKeyEndpointFailsFastAndTheNextRequestRecovers() {
        SERVICES.stubFor(get(urlPathEqualTo("/.well-known/jwks.json"))
                .willReturn(okJson(TestTokens.publicKeys()).withFixedDelay(3_000)));

        long startedAt = System.nanoTime();
        ResponseEntity<JsonNode> slow = getPlayer("p1");
        long tookMillis = (System.nanoTime() - startedAt) / 1_000_000;

        assertThat(slow.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(slow.getBody().get("code").asText()).isEqualTo("AUTH_UNAVAILABLE");
        assertThat(tookMillis).isLessThan(1_500);   // the 300 ms read timeout, not the 3 s delay

        SERVICES.stubFor(get(urlPathEqualTo("/.well-known/jwks.json")).willReturn(okJson(TestTokens.publicKeys())));
        assertThat(getPlayer("p1").getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
