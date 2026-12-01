package com.snowprint.game;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.snowprint.game.config.ConfigService;
import com.snowprint.game.cache.ExternalDataCache;
import com.snowprint.game.external.ResilientCaller;
import com.snowprint.game.player.PlayerRepository;

/**
 * Base for integration tests: the real application against a real Postgres (Testcontainers,
 * the same database as production, because correctness relies on Postgres's atomic upserts and
 * row locks) and WireMock standing in for the four external services. Containers are started
 * once and shared by all test classes; the background relay is switched off, tests trigger it
 * explicitly.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(IntegrationTest.TestBeans.class)
public abstract class IntegrationTest {

    protected static final Instant NOON = Instant.parse("2026-11-30T12:00:00Z");

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    protected static final WireMockServer SERVICES =
            new WireMockServer(WireMockConfiguration.options().dynamicPort().globalTemplating(true));

    static {
        POSTGRES.start();
        SERVICES.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("game.external.leaderboard-url", SERVICES::baseUrl);
        registry.add("game.external.profile-url", SERVICES::baseUrl);
        registry.add("game.external.news-url", SERVICES::baseUrl);
        registry.add("game.external.config-url", SERVICES::baseUrl);
        registry.add("game.sync.relay-enabled", () -> "false");   // tests trigger the relay themselves
        registry.add("game.security.jwk-set-uri", () -> SERVICES.baseUrl() + "/.well-known/jwks.json");
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(NOON);
        }
    }

    @Autowired
    protected TestRestTemplate http;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected MutableClock clock;
    @Autowired
    private ExternalDataCache caches;
    @Autowired
    private ConfigService configService;
    @Autowired
    private ResilientCaller resilience;
    @Autowired
    private PlayerRepository players;

    @BeforeEach
    void resetState() {
        SERVICES.resetAll();
        stubDefaultServices();
        jdbc.sql("TRUNCATE player, daily_level_starts, battle, daily_score, leaderboard_sync, config_snapshot").update();
        caches.invalidateAll();
        configService.invalidateCache();
        resilience.resetCircuitBreakers();
        clock.set(NOON);
    }

    /**
     * Healthy external services: two levels (max 3 and 5 per day), one news item, empty leaderboard,
     * and the test identity provider's public key.
     */
    protected static void stubDefaultServices() {
        SERVICES.stubFor(get(urlPathEqualTo("/.well-known/jwks.json")).willReturn(okJson(TestTokens.publicKeys())));
        SERVICES.stubFor(get(urlPathEqualTo("/getConfig")).willReturn(okJson("""
                {"levels": [
                  {"id": 1, "name": "Frozen Outpost", "maxAttemptsPerDay": 3, "maxScore": 1000},
                  {"id": 2, "name": "Ember Caves", "maxAttemptsPerDay": 5, "maxScore": 1500}
                ]}""")));
        SERVICES.stubFor(get(urlPathMatching("/getNews/\\d+")).willReturn(okJson("""
                [{"timestamp": "2026-11-30T10:00:00Z", "type": "EVENT", "message": "Winter event"}]""")));
        SERVICES.stubFor(get(urlPathMatching("/getPlayerDisplayName/.+")).willReturn(okJson("""
                {"playerId": "{{request.pathSegments.[1]}}", "displayName": "Name {{request.pathSegments.[1]}}"}""")));
        SERVICES.stubFor(post(urlPathMatching("/updateLeaderboardScore/.+")).willReturn(okJson("""
                {"applied": true, "score": 0, "version": 1, "position": 1}""")));
        SERVICES.stubFor(get(urlPathMatching("/getLeaderboardPosition/.+")).willReturn(notFound()));
        SERVICES.stubFor(get(urlPathMatching("/getLeaderboard/\\d+/\\d+")).willReturn(okJson("[]")));
    }

    protected ResponseEntity<JsonNode> startBattle(String playerId, int levelId) {
        return startBattle(playerId, levelId, null);
    }

    protected ResponseEntity<JsonNode> startBattle(String playerId, int levelId, String idempotencyKey) {
        HttpHeaders headers = authorized(playerId);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return http.exchange("/startBattle/{p}/levelId/{l}", HttpMethod.POST, new HttpEntity<>(headers),
                JsonNode.class, playerId, levelId);
    }

    protected String startedBattleId(String playerId, int levelId) {
        return startBattle(playerId, levelId).getBody().get("battleId").asText();
    }

    protected ResponseEntity<JsonNode> completeBattle(String playerId, String battleId, int score) {
        return http.exchange("/completeBattle/{p}/battleId/{b}/score/{s}", HttpMethod.POST,
                new HttpEntity<>(authorized(playerId)), JsonNode.class, playerId, battleId, score);
    }

    protected ResponseEntity<JsonNode> getPlayer(String playerId) {
        return http.exchange("/getPlayer/{p}", HttpMethod.GET, new HttpEntity<>(authorized(playerId)), JsonNode.class,
                playerId);
    }

    /** Forgets the config held in memory, as after a restart. */
    protected void forgetConfig() {
        configService.invalidateCache();
    }

    /** Creates the player row directly, for tests that write outbox rows without a battle. */
    protected void createPlayer(String playerId) {
        players.createOrTouch(playerId, clock.instant());
    }

    /** Headers with a valid access token for the player, issued now (by the test clock). */
    protected HttpHeaders authorized(String playerId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TestTokens.forPlayer(playerId, clock.instant()));
        return headers;
    }

    /** Runs {@code task} {@code count} times at the same moment and returns all results. */
    protected static <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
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
