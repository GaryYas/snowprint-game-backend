package com.snowprint.game.battle;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Response of completeBattle.
 *
 * @param day               the game day the battle (and its score) belongs to
 * @param dailyScore        the player's total for that day after this battle
 * @param position          the player's new leaderboard position, or {@code null} if unknown right now
 * @param leaderboardUpdate {@code DONE}, or {@code PENDING} if delivery is being retried
 */
public record CompleteBattleResponse(UUID battleId, LocalDate day, long dailyScore, Integer position,
                                     String leaderboardUpdate) {
}
