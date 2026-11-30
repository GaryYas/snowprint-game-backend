package com.snowprint.game.battle;

import java.time.LocalDate;
import java.util.UUID;

/** Response of startBattle. */
public record StartBattleResponse(UUID battleId, int levelId, LocalDate day, int startedToday, int maxAttemptsPerDay) {
}
