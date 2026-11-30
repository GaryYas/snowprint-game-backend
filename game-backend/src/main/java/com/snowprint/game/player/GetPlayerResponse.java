package com.snowprint.game.player;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.snowprint.game.external.NewsClient.NewsItem;

/**
 * Aggregated player state returned by getPlayer. Parts that couldn't be loaded in time are
 * {@code null} and named in {@code degraded}; the rest is still returned.
 */
public record GetPlayerResponse(String playerId, String displayName, Instant lastActive, List<LevelView> levels,
                         LeaderboardView leaderboard, List<NewsItem> news, List<String> degraded) {

    /** @param maxAttemptsPerDay null if the config is unavailable */
    public record LevelView(int levelId, String name, int startedToday, Integer maxAttemptsPerDay) {
    }

    /**
     * @param player the player's own entry, null if the player has no score today
     * @param around the player and up to two entries above and below
     * @param top    the top 10
     */
    public record LeaderboardView(LocalDate day, RankedEntry player, List<RankedEntry> around, List<RankedEntry> top) {
    }

    public record RankedEntry(String playerId, int position, long score, String name) {
    }
}
