package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.fasterxml.jackson.databind.JsonNode;

class StartBattleIT extends IntegrationTest {

    @Test
    void returnsBattleIdAndCountsTheStart() {
        ResponseEntity<JsonNode> response = startBattle("p1", 1);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("battleId").asText()).isNotBlank();
        assertThat(response.getBody().get("startedToday").asInt()).isEqualTo(1);
        assertThat(response.getBody().get("day").asText()).isEqualTo("2026-11-30");
    }

    @Test
    void parallelStartsNeverExceedTheDailyLimit() throws Exception {
        List<Integer> statuses = inParallel(20, () -> startBattle("p1", 1).getStatusCode().value());

        assertThat(statuses).filteredOn(s -> s == 200).hasSize(3);
        assertThat(statuses).filteredOn(s -> s == 429).hasSize(17);
        assertThat(jdbc.sql("SELECT count FROM daily_level_starts WHERE player_id = 'p1'").query(Integer.class).single())
                .isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM battle WHERE player_id = 'p1'").query(Integer.class).single())
                .isEqualTo(3);
    }

    @Test
    void sameIdempotencyKeyCreatesOneBattleEvenInParallel() throws Exception {
        List<String> battleIds = inParallel(8, () -> startBattle("p1", 2, "retry-key-1").getBody().get("battleId").asText());

        assertThat(Set.copyOf(battleIds)).hasSize(1);
        assertThat(jdbc.sql("SELECT count FROM daily_level_starts WHERE player_id = 'p1'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void limitResetsOnTheNextUtcDay() {
        for (int i = 0; i < 3; i++) {
            assertThat(startBattle("p1", 1).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        ResponseEntity<JsonNode> fourth = startBattle("p1", 1);
        assertThat(fourth.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(fourth.getBody().get("code").asText()).isEqualTo("DAILY_LIMIT_REACHED");

        clock.advance(Duration.ofDays(1));

        assertThat(startBattle("p1", 1).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void limitsArePerLevelAndPerPlayer() {
        for (int i = 0; i < 3; i++) {
            startBattle("p1", 1);
        }
        assertThat(startBattle("p1", 2).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(startBattle("p2", 1).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void rejectsUnknownLevelAndInvalidPlayerId() {
        ResponseEntity<JsonNode> unknownLevel = startBattle("p1", 99);
        assertThat(unknownLevel.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknownLevel.getBody().get("code").asText()).isEqualTo("UNKNOWN_LEVEL");

        ResponseEntity<JsonNode> badPlayer = startBattle("bad player!", 1);
        assertThat(badPlayer.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    static <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return task.call();
                }));
            }
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
