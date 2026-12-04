package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fasterxml.jackson.databind.JsonNode;

/** Every game endpoint needs a valid token, and a token only works for its own player. */
class SecurityIT extends IntegrationTest {

    @Test
    void requestsWithoutAValidTokenAreUnauthorized() {
        Map<String, String> tokens = new LinkedHashMap<>();
        tokens.put("missing", null);
        Instant inAnHour = NOON.plus(Duration.ofHours(1));
        tokens.put("expired", TestTokens.sign(TestTokens.KEY, "p1", TestTokens.ISSUER, TestTokens.AUDIENCE,
                NOON.minus(Duration.ofHours(2)), NOON.minus(Duration.ofHours(1))));
        tokens.put("unknown key", TestTokens.sign(TestTokens.UNKNOWN_KEY, "p1", TestTokens.ISSUER,
                TestTokens.AUDIENCE, NOON, inAnHour));
        tokens.put("other issuer", TestTokens.sign(TestTokens.KEY, "p1", "someone-else", TestTokens.AUDIENCE,
                NOON, inAnHour));
        tokens.put("no expiry", TestTokens.sign(TestTokens.KEY, "p1", TestTokens.ISSUER, TestTokens.AUDIENCE,
                NOON, null));
        tokens.put("no subject", TestTokens.sign(TestTokens.KEY, null, TestTokens.ISSUER, TestTokens.AUDIENCE,
                NOON, inAnHour));
        tokens.put("no audience", TestTokens.sign(TestTokens.KEY, "p1", TestTokens.ISSUER, null, NOON, inAnHour));
        tokens.put("for another API", TestTokens.sign(TestTokens.KEY, "p1", TestTokens.ISSUER, "chat-api",
                NOON, inAnHour));
        tokens.put("garbage", "not-a-jwt");

        tokens.forEach((name, token) -> {
            ResponseEntity<JsonNode> response = call(HttpMethod.GET, "/getPlayer/p1", token);

            assertThat(response.getStatusCode()).as(name).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody().get("code").asText()).as(name).isEqualTo("UNAUTHENTICATED");
            assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).as(name).startsWith("Bearer");
        });
        assertThat(jdbc.sql("SELECT count(*) FROM player").query(Integer.class).single()).isZero();
    }

    @Test
    void aTokenOnlyWorksForItsOwnPlayer() {
        String battleId = startedBattleId("p1", 1);
        String p2 = TestTokens.forPlayer("p2", NOON);

        for (ResponseEntity<JsonNode> response : new ResponseEntity[] {
                call(HttpMethod.GET, "/getPlayer/p1", p2),
                call(HttpMethod.POST, "/startBattle/p1/levelId/1", p2),
                call(HttpMethod.POST, "/completeBattle/p1/battleId/" + battleId + "/score/500", p2)}) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(response.getBody().get("code").asText()).isEqualTo("PLAYER_MISMATCH");
        }
        assertThat(jdbc.sql("SELECT count(*) FROM battle WHERE status = 'STARTED'").query(Integer.class).single())
                .isEqualTo(1);   // nothing was started or completed with p2's token
    }

    @Test
    void routesWithoutARuleAreClosedEvenWithAValidToken() {
        ResponseEntity<JsonNode> response = call(HttpMethod.GET, "/someNewRoute/p1", TestTokens.forPlayer("p1", NOON));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().get("code").asText()).isEqualTo("ACCESS_DENIED");
    }

    @Test
    void healthChecksNeedNoToken() {
        assertThat(call(HttpMethod.GET, "/actuator/health", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return http.exchange(path, method, new HttpEntity<>(headers), JsonNode.class);
    }
}
