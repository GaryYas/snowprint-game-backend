package com.snowprint.mocks;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the mocks: injected faults per service and the game config served by the
 * Config mock.
 *
 * @param faults per service name (leaderboard, profile, news, config): latency and failure rate
 * @param levels the levels returned by getConfig
 * @param auth   the tokens issued by the mock token issuer
 */
@ConfigurationProperties(prefix = "mock")
public record MockProperties(Map<String, Fault> faults, List<Level> levels, Auth auth) {

    public MockProperties {
        faults = faults == null ? Map.of() : faults;
        levels = levels == null ? List.of() : levels;
        auth = auth == null ? new Auth(null, null, null) : auth;
    }

    /**
     * @param issuer   the {@code iss} claim of every token
     * @param audience the {@code aud} claim: the API the tokens are meant for
     * @param tokenTtl how long a token is valid
     */
    public record Auth(String issuer, String audience, Duration tokenTtl) {
        public Auth {
            issuer = issuer == null ? "snowprint-mock-auth" : issuer;
            audience = audience == null ? "snowprint-game-api" : audience;
            tokenTtl = tokenTtl == null ? Duration.ofHours(1) : tokenTtl;
        }
    }

    /** Fixed latency added to every call, and the share of calls (0..1) that fail with 503. */
    public record Fault(long latencyMs, double failureRate) {
        public static final Fault NONE = new Fault(0, 0);
    }

    public record Level(int id, String name, int maxAttemptsPerDay, int maxScore) {
    }
}
