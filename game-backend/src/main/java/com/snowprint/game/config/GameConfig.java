package com.snowprint.game.config;

import java.util.List;
import java.util.Optional;

/** The game config from the Config service: the levels with their limits. */
public record GameConfig(List<LevelConfig> levels) {

    /**
     * Refuses a config with no levels or a duplicate level id: keeping the last good config is
     * better than serving this one. A malformed response from the Config service then fails to
     * parse, so it never replaces the cached config or the snapshot.
     */
    public GameConfig {
        if (levels == null || levels.isEmpty()) {
            throw new IllegalArgumentException("config has no levels");
        }
        levels = List.copyOf(levels);   // also refuses null entries
        if (levels.stream().mapToInt(LevelConfig::id).distinct().count() != levels.size()) {
            throw new IllegalArgumentException("config has duplicate level ids");
        }
    }

    /**
     * Finds a level by its id.
     *
     * @param levelId the level id
     * @return the level, or empty if the config has no such level
     */
    public Optional<LevelConfig> findLevel(int levelId) {
        return levels.stream().filter(l -> l.id() == levelId).findFirst();
    }
}
