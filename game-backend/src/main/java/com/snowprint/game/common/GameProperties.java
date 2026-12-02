package com.snowprint.game.common;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** All tunables of the service, bound from {@code game.*} in application.yml. */
@ConfigurationProperties(prefix = "game")
public record GameProperties(Battle battle, Player player, External external, Caches caches, Sync sync,
                             Security security) {

    /** @param maxDuration a battle must be completed within this time after it started */
    public record Battle(Duration maxDuration) {
    }

    /**
     * @param lastActiveThrottle lastActive is written at most this often per player
     * @param deadline           getPlayer returns whatever it has after this time (partial response)
     * @param newsCount          number of news items in getPlayer
     * @param topSize            size of the top list
     * @param aroundRadius       entries shown above and below the player
     */
    public record Player(Duration lastActiveThrottle, Duration deadline, int newsCount, int topSize, int aroundRadius) {
    }

    /**
     * Base URLs and protection settings for the four external services.
     *
     * @param readTimeout           per-call response timeout
     * @param callDeadline          how long a request waits for the game config when none is in
     *                              memory, before falling back to the snapshot in Postgres
     * @param bulkheadMaxConcurrent maximum concurrent calls per service; more fail fast
     */
    public record External(String leaderboardUrl, String profileUrl, String newsUrl, String configUrl,
                           Duration connectTimeout, Duration readTimeout, Duration callDeadline,
                           int bulkheadMaxConcurrent) {
    }

    /**
     * Freshness of in-memory copies of other services' data: a value older than its TTL is
     * reloaded in the background; {@code 0} disables a cache. If reloading fails, the last known
     * value stays in use for up to {@code maxStale} (display names: 24 h; the config: until a newer
     * one loads).
     */
    public record Caches(Duration config, Duration news, Duration top, Duration names, Duration maxStale,
                         long namesMaxSize) {
    }

    /**
     * Delivery of daily totals to the Leaderboard. {@code relay-interval} and
     * {@code cleanup-interval} are read directly by the {@code @Scheduled} jobs.
     *
     * @param relayEnabled      the background relay (disabled in tests, which trigger it explicitly)
     * @param claimTimeout      a claimed row is retried by another instance if not finished by then
     * @param giveUpAfter       updates for a day older than this are abandoned (logged and counted);
     *                          the cleanup deletes finished rows of such days
     * @param cleanupBatchSize  rows deleted per statement, so one cleanup never holds many locks
     */
    public record Sync(boolean relayEnabled, int batchSize, Duration claimTimeout, Duration maxBackoff,
                       Duration giveUpAfter, int cleanupBatchSize) {
    }

    /**
     * Authentication of players with JWTs from an identity provider.
     *
     * @param enabled   require a valid token whose subject is the {@code playerId} in the URL
     * @param issuer    the expected {@code iss} claim
     * @param audience  the {@code aud} value that marks a token as meant for this API
     * @param jwkSetUri where the provider publishes its public keys (cached; see {@code SecurityConfig})
     * @param apiDocs   serve the API description and Swagger UI without a token
     */
    public record Security(boolean enabled, String issuer, String audience, String jwkSetUri, boolean apiDocs) {
    }
}
