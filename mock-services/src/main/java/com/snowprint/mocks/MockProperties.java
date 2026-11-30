package com.snowprint.mocks;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the mocks: injected faults per service and the game config served by the
 * Config mock.
 *
 * @param faults per service name (leaderboard, profile, news, config): latency and failure rate
 * @param levels the levels returned by getConfig
 */
@ConfigurationProperties(prefix = "mock")
public record MockProperties(Map<String, Fault> faults, List<Level> levels) {

    public MockProperties {
        faults = faults == null ? Map.of() : faults;
        levels = levels == null ? List.of() : levels;
    }

    /** Fixed latency added to every call, and the share of calls (0..1) that fail with 503. */
    public record Fault(long latencyMs, double failureRate) {
        public static final Fault NONE = new Fault(0, 0);
    }

    public record Level(int id, String name, int maxAttemptsPerDay, int maxScore) {
    }
}
