package com.snowprint.game;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fasterxml.jackson.databind.JsonNode;
import com.snowprint.game.config.ConfigService;
import com.snowprint.game.leaderboard.LeaderboardOutboxRelay;
import com.snowprint.game.leaderboard.LeaderboardOutboxRepository;

class CompleteBattleIT extends IntegrationTest {

    @Autowired
    private LeaderboardOutboxRelay relay;
    @Autowired
    private LeaderboardOutboxRepository syncs;
    @Autowired
    private ConfigService configService;

    @Test
    void completesAndSendsTheDailyTotalWithDayAndVersion() {
        SERVICES.stubFor(post(urlPathEqualTo("/updateLeaderboardScore/p1/score/420"))
                .willReturn(okJson("{\"applied\": true, \"score\": 420, \"version\": 1, \"position\": 4}")));
        String battleId = startedBattleId("p1", 1);

        ResponseEntity<JsonNode> response = completeBattle("p1", battleId, 420);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("dailyScore").asLong()).isEqualTo(420);
        assertThat(response.getBody().get("position").asInt()).isEqualTo(4);
        assertThat(response.getBody().get("leaderboardUpdate").asText()).isEqualTo("DONE");
        SERVICES.verify(postRequestedFor(urlPathEqualTo("/updateLeaderboardScore/p1/score/420"))
                .withQueryParam("day", equalTo("2026-11-30"))
                .withQueryParam("version", equalTo("1")));
    }

    @Test
    void dailyTotalAddsUpAcrossBattlesAndBumpsTheVersion() {
        completeBattle("p1", startedBattleId("p1", 1), 100);
        ResponseEntity<JsonNode> second = completeBattle("p1", startedBattleId("p1", 2), 200);

        assertThat(second.getBody().get("dailyScore").asLong()).isEqualTo(300);
        SERVICES.verify(postRequestedFor(urlPathEqualTo("/updateLeaderboardScore/p1/score/300"))
                .withQueryParam("version", equalTo("2")));
    }

    @Test
    void parallelCompletionsOfOneBattleCountTheScoreOnce() throws Exception {
        String battleId = startedBattleId("p1", 1);

        List<Integer> statuses = inParallel(10, () -> completeBattle("p1", battleId, 500).getStatusCode().value());

        // The first completes it; the others are retries with the same score and get the same answer.
        assertThat(statuses).containsOnly(200);
        assertThat(jdbc.sql("SELECT total FROM daily_score WHERE player_id = 'p1'").query(Long.class).single())
                .isEqualTo(500);
        assertThat(jdbc.sql("SELECT version FROM daily_score WHERE player_id = 'p1'").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    void completingAgainWithAnotherScoreIsAConflict() {
        String battleId = startedBattleId("p1", 1);
        completeBattle("p1", battleId, 500);

        ResponseEntity<JsonNode> again = completeBattle("p1", battleId, 999);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code").asText()).isEqualTo("BATTLE_ALREADY_COMPLETED");
    }

    @Test
    void unknownOrForeignBattlesAreNotFound() {
        String battleId = startedBattleId("p1", 1);

        assertThat(completeBattle("p2", battleId, 10).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(completeBattle("p1", UUID.randomUUID().toString(), 10).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(completeBattle("p1", "not-a-uuid", 10).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aBattleAcrossMidnightCountsForTheDayItStarted() {
        clock.set(Instant.parse("2026-11-30T23:59:00Z"));
        String battleId = startedBattleId("p1", 1);
        clock.set(Instant.parse("2026-12-01T00:01:00Z"));

        ResponseEntity<JsonNode> response = completeBattle("p1", battleId, 300);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("day").asText()).isEqualTo("2026-11-30");
        assertThat(jdbc.sql("SELECT day::text FROM daily_score WHERE player_id = 'p1'").query(String.class).single())
                .isEqualTo("2026-11-30");
        SERVICES.verify(postRequestedFor(urlPathEqualTo("/updateLeaderboardScore/p1/score/300"))
                .withQueryParam("day", equalTo("2026-11-30")));
    }

    @Test
    void aBattleCompletedAfterTheMaximumDurationHasExpired() {
        String battleId = startedBattleId("p1", 1);
        clock.advance(Duration.ofMinutes(61));

        ResponseEntity<JsonNode> response = completeBattle("p1", battleId, 300);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(response.getBody().get("code").asText()).isEqualTo("BATTLE_EXPIRED");
    }

    @Test
    void aScoreAboveTheLevelMaximumIsRejectedAndTheBattleStaysOpen() {
        String battleId = startedBattleId("p1", 1);   // level 1: max score 1000

        ResponseEntity<JsonNode> tooHigh = completeBattle("p1", battleId, 5000);
        ResponseEntity<JsonNode> valid = completeBattle("p1", battleId, 900);

        assertThat(tooHigh.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooHigh.getBody().get("code").asText()).isEqualTo("SCORE_OUT_OF_RANGE");
        assertThat(valid.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(valid.getBody().get("dailyScore").asLong()).isEqualTo(900);
    }

    @Test
    void whenTheLeaderboardIsDownTheScoreIsKeptAndTheRelayDeliversItLater() {
        SERVICES.stubFor(post(urlPathMatching("/updateLeaderboardScore/.+")).willReturn(serviceUnavailable()));
        String battleId = startedBattleId("p1", 1);

        ResponseEntity<JsonNode> response = completeBattle("p1", battleId, 700);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("leaderboardUpdate").asText()).isEqualTo("PENDING");
        assertThat(response.getBody().get("position").isNull()).isTrue();
        assertThat(syncedVersion("p1")).isZero();

        // The Leaderboard recovers; the relay picks the row up once its retry time has come.
        SERVICES.stubFor(post(urlPathMatching("/updateLeaderboardScore/.+")).willReturn(okJson("""
                {"applied": true, "score": 700, "version": 1, "position": 1}""")));
        clock.advance(Duration.ofSeconds(2));

        assertThat(relay.relayDueUpdates()).isEqualTo(1);
        assertThat(syncedVersion("p1")).isEqualTo(1);
        SERVICES.verify(moreThanOrExactly(2), postRequestedFor(urlPathEqualTo("/updateLeaderboardScore/p1/score/700"))
                .withQueryParam("version", equalTo("1")));
    }

    @Test
    void completingABattleDoesNotNeedTheConfigService() {
        String battleId = startedBattleId("p1", 1);          // the level's max score is stored now
        configService.invalidateCache();
        jdbc.sql("TRUNCATE config_snapshot").update();
        SERVICES.stubFor(get(urlPathEqualTo("/getConfig")).willReturn(serviceUnavailable()));

        ResponseEntity<JsonNode> response = completeBattle("p1", battleId, 900);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("dailyScore").asLong()).isEqualTo(900);
    }

    @Test
    void aFailedOlderVersionDoesNotDelayANewerOne() {
        Instant now = NOON;
        jdbc.sql("INSERT INTO player (id, created_at, last_active) VALUES ('p1', now(), now())").update();
        syncs.upsertPending("p1", LocalDate.of(2026, 11, 30), 300, 1, now);
        syncs.upsertPending("p1", LocalDate.of(2026, 11, 30), 450, 2, now);   // newer total arrives

        syncs.scheduleRetry("p1", LocalDate.of(2026, 11, 30), 1, now.plus(Duration.ofMinutes(5)));   // old attempt failed

        assertThat(jdbc.sql("SELECT attempts FROM leaderboard_sync WHERE player_id = 'p1'").query(Integer.class).single())
                .isZero();
    }

    private long syncedVersion(String playerId) {
        return jdbc.sql("SELECT synced_version FROM leaderboard_sync WHERE player_id = :p")
                .param("p", playerId).query(Long.class).single();
    }
}
