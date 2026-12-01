package com.snowprint.game;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fasterxml.jackson.databind.JsonNode;
import com.snowprint.game.config.ConfigService;

class GetPlayerIT extends IntegrationTest {

    @Autowired
    private ConfigService configService;

    @Test
    void createsANewPlayerAndReturnsLevelsNewsAndAnEmptyLeaderboard() {
        ResponseEntity<JsonNode> response = getPlayer("p1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        JsonNode body = response.getBody();
        assertThat(body.get("displayName").asText()).isEqualTo("Name p1");
        assertThat(body.get("lastActive").asText()).isEqualTo("2026-11-30T12:00:00Z");
        assertThat(body.get("levels")).hasSize(2);
        assertThat(body.get("levels").get(0).get("name").asText()).isEqualTo("Frozen Outpost");
        assertThat(body.get("levels").get(0).get("startedToday").asInt()).isZero();
        assertThat(body.get("news")).hasSize(1);
        assertThat(body.get("leaderboard").get("player").isNull()).isTrue();
        assertThat(body.get("leaderboard").get("top")).isEmpty();
        assertThat(body.get("degraded")).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM player WHERE id = 'p1'").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void countsTheBattlesStartedToday() {
        startBattle("p1", 1);
        startBattle("p1", 1);

        JsonNode level1 = getPlayer("p1").getBody().get("levels").get(0);

        assertThat(level1.get("levelId").asInt()).isEqualTo(1);
        assertThat(level1.get("startedToday").asInt()).isEqualTo(2);
        assertThat(level1.get("maxAttemptsPerDay").asInt()).isEqualTo(3);
    }

    @Test
    void showsTheTopTenAndThePlayerWithTwoAboveAndBelow() {
        SERVICES.stubFor(get(urlPathEqualTo("/getLeaderboard/1/10")).willReturn(okJson(entries(1, 10))));
        SERVICES.stubFor(get(urlPathEqualTo("/getLeaderboardPosition/p5"))
                .willReturn(okJson("{\"playerId\": \"p5\", \"position\": 5, \"score\": 600}")));
        SERVICES.stubFor(get(urlPathEqualTo("/getLeaderboard/2/8")).willReturn(okJson(entries(2, 8))));

        JsonNode leaderboard = getPlayer("p5").getBody().get("leaderboard");

        assertThat(leaderboard.get("top")).hasSize(10);
        assertThat(leaderboard.get("top").get(0).get("name").asText()).isEqualTo("Name p1");
        assertThat(leaderboard.get("player").get("position").asInt()).isEqualTo(5);
        List<Integer> aroundPositions = new ArrayList<>();
        leaderboard.get("around").forEach(e -> aroundPositions.add(e.get("position").asInt()));
        assertThat(aroundPositions).containsExactly(3, 4, 5, 6, 7);
        assertThat(leaderboard.get("around").get(0).get("playerId").asText()).isEqualTo("p3");
        assertThat(leaderboard.get("around").get(0).get("name").asText()).isEqualTo("Name p3");
    }

    @Test
    void aSlowServiceOnlyDegradesItsPartAndTheResponseStaysFast() {
        SERVICES.stubFor(get(urlPathMatching("/getNews/\\d+")).willReturn(okJson("[]").withFixedDelay(3000)));

        long startedAt = System.nanoTime();
        ResponseEntity<JsonNode> response = getPlayer("p1");
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(elapsedMillis).isLessThan(1500);
        assertThat(response.getBody().get("news").isNull()).isTrue();
        assertThat(response.getBody().get("degraded").toString()).contains("news").doesNotContain("names");
        assertThat(response.getBody().get("displayName").asText()).isEqualTo("Name p1");
        assertThat(response.getBody().get("levels")).hasSize(2);
    }

    @Test
    void whenConfigIsDownTheLastSnapshotIsUsed() {
        getPlayer("p1");                      // loads config once and stores the snapshot
        configService.invalidateCache();           // e.g. after a restart: nothing in memory
        SERVICES.stubFor(get(urlPathEqualTo("/getConfig")).willReturn(serviceUnavailable()));

        JsonNode body = getPlayer("p1").getBody();

        assertThat(body.get("levels").get(0).get("name").asText()).isEqualTo("Frozen Outpost");
        assertThat(startBattle("p1", 1).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static String entries(int from, int to) {
        StringBuilder json = new StringBuilder("[");
        for (int position = from; position <= to; position++) {
            if (position > from) {
                json.append(',');
            }
            json.append("{\"playerId\": \"p").append(position).append("\", \"score\": ")
                    .append(1000 - position * 100).append('}');
        }
        return json.append(']').toString();
    }
}
