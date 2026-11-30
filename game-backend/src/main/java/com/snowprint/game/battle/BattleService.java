package com.snowprint.game.battle;

import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.snowprint.game.battle.BattleResults.CompletedBattle;
import com.snowprint.game.battle.BattleResults.CompletionOutcome;
import com.snowprint.game.battle.BattleResults.StartedBattle;
import com.snowprint.game.cache.ConfigService;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.Ids;
import com.snowprint.game.external.ExternalModels.GameConfig;
import com.snowprint.game.external.ExternalModels.LevelConfig;
import com.snowprint.game.leaderboard.LeaderboardSyncRepository;
import com.snowprint.game.leaderboard.LeaderboardSyncService;
import com.snowprint.game.leaderboard.LeaderboardSyncService.SyncResult;

/**
 * Orchestrates the battle endpoints: validate input, get config (cache), run the short database
 * transaction ({@link BattleTransactions}), then talk to the Leaderboard outside the transaction.
 */
@Service
public class BattleService {

    private final ConfigService configService;
    private final BattleTransactions transactions;
    private final LeaderboardSyncService leaderboardSync;
    private final LeaderboardSyncRepository syncs;

    BattleService(ConfigService configService, BattleTransactions transactions,
                  LeaderboardSyncService leaderboardSync, LeaderboardSyncRepository syncs) {
        this.configService = configService;
        this.transactions = transactions;
        this.leaderboardSync = leaderboardSync;
        this.syncs = syncs;
    }

    public StartedBattle startBattle(String rawPlayerId, int levelId, String rawIdempotencyKey) {
        String playerId = Ids.playerId(rawPlayerId);
        String idempotencyKey = Ids.idempotencyKey(rawIdempotencyKey);
        LevelConfig level = configService.current().level(levelId)
                .orElseThrow(() -> ApiException.badRequest("UNKNOWN_LEVEL", "level " + levelId + " does not exist"));
        if (level.maxAttemptsPerDay() <= 0) {
            throw ApiException.tooManyRequests("DAILY_LIMIT_REACHED", "level " + levelId + " can't be started today");
        }
        try {
            return transactions.start(playerId, level, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            // Two requests with the same Idempotency-Key raced; the loser's transaction (including
            // its start count) rolled back. Answer with the battle the winner created.
            if (idempotencyKey != null) {
                return transactions.findByIdempotencyKey(playerId, idempotencyKey, level).orElseThrow(() -> e);
            }
            throw e;
        }
    }

    public CompletedBattle completeBattle(String rawPlayerId, String rawBattleId, int score) {
        String playerId = Ids.playerId(rawPlayerId);
        UUID battleId = Ids.battleId(rawBattleId);
        if (score < 0) {
            throw ApiException.badRequest("SCORE_OUT_OF_RANGE", "score must not be negative");
        }
        GameConfig config = configService.current();

        CompletionOutcome outcome = transactions.complete(playerId, battleId, score, config);

        if (outcome.replay()) {
            boolean synced = syncs.isSynced(playerId, outcome.day(), outcome.version());
            return new CompletedBattle(battleId, outcome.day(), outcome.total(),
                    leaderboardSync.positionOrNull(playerId, outcome.day()), synced ? "DONE" : "PENDING");
        }
        SyncResult sync = leaderboardSync.syncNow(playerId, outcome.day(), outcome.total(), outcome.version());
        return new CompletedBattle(battleId, outcome.day(), outcome.total(), sync.position(),
                sync.delivered() ? "DONE" : "PENDING");
    }
}
