package com.snowprint.game.battle;

import java.time.LocalDate;
import java.util.UUID;

/** Results returned by the battle endpoints. */
public final class BattleResults {

    private BattleResults() {
    }

    public record StartedBattle(UUID battleId, int levelId, LocalDate day, int startedToday, int maxAttemptsPerDay) {
    }

    /**
     * @param day               the game day the battle (and its score) belongs to
     * @param dailyScore        the player's total for that day after this battle
     * @param position          the player's new leaderboard position, or {@code null} if unknown right now
     * @param leaderboardUpdate {@code DONE}, or {@code PENDING} if delivery is being retried
     */
    public record CompletedBattle(UUID battleId, LocalDate day, long dailyScore, Integer position,
                                  String leaderboardUpdate) {
    }

    /** What the completion transaction decided. */
    record CompletionOutcome(LocalDate day, long total, long version, boolean replay) {
    }
}
