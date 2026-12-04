package com.snowprint.game.config;

/** One level: its name, how often it may be started per day, and its maximum score. */
public record LevelConfig(int id, String name, int maxAttemptsPerDay, int maxScore) {

    /** {@code maxAttemptsPerDay} may be 0: the level exists but can't be started. */
    public LevelConfig {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("level " + id + " has no name");
        }
        if (maxAttemptsPerDay < 0 || maxScore < 0) {
            throw new IllegalArgumentException("level " + id + " has a negative limit");
        }
    }
}
