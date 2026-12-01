package com.snowprint.game.player;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.snowprint.game.external.NewsClient.NewsItem;

/**
 * Aggregated player state returned by getPlayer. Parts that failed or weren't loaded in time are
 * named in {@code degraded} ({@code config}, {@code news}, {@code leaderboard.top},
 * {@code leaderboard.player}, {@code names}) and left out as described in the README; the rest is
 * still returned. Some fields are also {@code null} for other reasons, so clients read
 * {@code degraded} to tell the cases apart.
 */
public record GetPlayerResponse(String playerId, String displayName, Instant lastActive, List<LevelView> levels,
                         LeaderboardView leaderboard, List<NewsItem> news, List<String> degraded) {

    /**
     * @param name              null if the config is unavailable
     * @param maxAttemptsPerDay null if the config is unavailable
     */
    public record LevelView(int levelId, String name, int startedToday, Integer maxAttemptsPerDay) {
    }

    /**
     * @param player the player's own entry; null if the player has no score today or
     *               {@code leaderboard.player} is degraded
     * @param around the player and up to {@code game.player.around-radius} entries above and below
     * @param top    the top {@code game.player.top-size} entries
     */
    public record LeaderboardView(LocalDate day, RankedEntry player, List<RankedEntry> around, List<RankedEntry> top) {
    }

    public record RankedEntry(String playerId, int position, long score, String name) {
    }
}
