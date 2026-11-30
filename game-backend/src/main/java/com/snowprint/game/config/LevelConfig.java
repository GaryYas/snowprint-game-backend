package com.snowprint.game.config;

/** One level: its name, how often it may be started per day, and its maximum score. */
public record LevelConfig(int id, String name, int maxAttemptsPerDay, int maxScore) {
}
