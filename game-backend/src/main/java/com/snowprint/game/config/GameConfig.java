package com.snowprint.game.config;

import java.util.List;
import java.util.Optional;

/** The game config from the Config service: the levels with their limits. */
public record GameConfig(List<LevelConfig> levels) {

    public GameConfig {
        levels = levels == null ? List.of() : List.copyOf(levels);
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
