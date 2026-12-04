package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;

/** With {@code game.security.enabled=false} the endpoints work without a token. */
@TestPropertySource(properties = "game.security.enabled=false")
class SecurityDisabledIT extends IntegrationTest {

    @Test
    void endpointsWorkWithoutAToken() {
        assertThat(http.getForEntity("/getPlayer/p1", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
