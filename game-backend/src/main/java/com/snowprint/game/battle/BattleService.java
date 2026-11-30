package com.snowprint.game.battle;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.snowprint.game.battle.BattleTransactions.CompletionOutcome;
import com.snowprint.game.config.ConfigService;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.Ids;
import com.snowprint.game.config.LevelConfig;
import com.snowprint.game.leaderboard.LeaderboardScorePublisher;

/**
 * Orchestrates the battle endpoints: validate input, get config (cache) to start a battle, run the short database
 * transaction ({@link BattleTransactions}), then talk to the Leaderboard outside the transaction.
 */
@Service
public class BattleService {

    private final ConfigService configService;
    private final BattleTransactions transactions;
    private final LeaderboardScorePublisher leaderboardSync;

    BattleService(ConfigService configService, BattleTransactions transactions,
                  LeaderboardScorePublisher leaderboardSync) {
        this.configService = configService;
        this.transactions = transactions;
        this.leaderboardSync = leaderboardSync;
    }

    public StartBattleResponse startBattle(String rawPlayerId, int levelId, String rawIdempotencyKey) {
        String playerId = Ids.playerId(rawPlayerId);
        String idempotencyKey = Ids.idempotencyKey(rawIdempotencyKey);
        LevelConfig level = configService.current().level(levelId)
                .orElseThrow(() -> ApiException.badRequest("UNKNOWN_LEVEL", "level " + levelId + " does not exist"));
        return transactions.start(playerId, level, idempotencyKey);
    }

    /**
     * Completes the battle, then delivers the new daily total. A repeated completion takes the
     * same path: the versioned update is harmless if the Leaderboard already has it.
     */
    public CompleteBattleResponse completeBattle(String rawPlayerId, String rawBattleId, int score) {
        String playerId = Ids.playerId(rawPlayerId);
        UUID battleId = Ids.battleId(rawBattleId);
        if (score < 0) {
            throw ApiException.badRequest("SCORE_OUT_OF_RANGE", "score must not be negative");
        }
        CompletionOutcome outcome = transactions.complete(playerId, battleId, score);
        Optional<Integer> position = leaderboardSync.deliver(playerId, outcome.day(), outcome.total(), outcome.version());
        return new CompleteBattleResponse(battleId, outcome.day(), outcome.total(), position.orElse(null),
                position.isPresent() ? "DONE" : "PENDING");
    }
}
