package com.snowprint.game.external;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Data exchanged with the external services. */
public final class ExternalModels {

    private ExternalModels() {
    }

    public record GameConfig(List<LevelConfig> levels) {
        public GameConfig {
            levels = levels == null ? List.of() : List.copyOf(levels);
        }

        public Optional<LevelConfig> level(int levelId) {
            return levels.stream().filter(l -> l.id() == levelId).findFirst();
        }
    }

    public record LevelConfig(int id, String name, int maxAttemptsPerDay, int maxScore) {
    }

    public record NewsItem(Instant timestamp, String type, String message) {
    }

    public record LeaderboardEntry(String playerId, long score) {
    }

    public record LeaderboardPosition(String playerId, int position, long score) {
    }

    public record UpdateResult(boolean applied, long score, long version) {
    }

    public record DisplayName(String playerId, String displayName) {
    }
}
