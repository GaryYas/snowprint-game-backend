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

    /**
     * Starts a battle for the player on the level, within the level's daily limit.
     * <p>
     * Validates the input and gets the level's config (from the cache, the Config service or the
     * snapshot) before the database transaction, so no HTTP call happens inside it.
     *
     * @param rawPlayerId       the player id from the URL, not yet validated
     * @param levelId           the level to start
     * @param rawIdempotencyKey the optional Idempotency-Key header, not yet validated; {@code null}
     *                          if none was sent
     * @return the started battle with the number of starts on its day and the daily limit
     * @throws ApiException 400 {@code INVALID_PLAYER_ID}, {@code INVALID_IDEMPOTENCY_KEY} or
     *         {@code UNKNOWN_LEVEL}; 409 {@code IDEMPOTENCY_KEY_REUSED}; 429
     *         {@code DAILY_LIMIT_REACHED}; 503 {@code CONFIG_UNAVAILABLE}
     */
    public StartBattleResponse startBattle(String rawPlayerId, int levelId, String rawIdempotencyKey) {
        String playerId = Ids.validPlayerId(rawPlayerId);
        String idempotencyKey = Ids.validIdempotencyKey(rawIdempotencyKey);
        LevelConfig level = configService.currentConfig().findLevel(levelId)
                .orElseThrow(() -> ApiException.badRequest("UNKNOWN_LEVEL", "level " + levelId + " does not exist"));
        return transactions.startBattle(playerId, level, idempotencyKey);
    }

    /**
     * Completes the player's battle with the score and sends the new daily total to the Leaderboard.
     * <p>
     * The score is saved in a database transaction first; the Leaderboard is called after commit.
     * If that call fails, the update stays pending and the relay delivers it later. A repeated
     * completion takes the same path: the versioned update is harmless if the Leaderboard already
     * has it.
     *
     * @param rawPlayerId the player id from the URL, not yet validated
     * @param rawBattleId the battle id from the URL, not yet validated
     * @param score       the battle's score
     * @return the battle's day and the player's daily total, with the new leaderboard position and
     *         {@code DONE}, or no position and {@code PENDING} if the Leaderboard wasn't reached
     * @throws ApiException 400 {@code INVALID_PLAYER_ID} or {@code SCORE_OUT_OF_RANGE}; 404
     *         {@code BATTLE_NOT_FOUND}; 409 {@code BATTLE_ALREADY_COMPLETED}; 410 {@code BATTLE_EXPIRED}
     */
    public CompleteBattleResponse completeBattle(String rawPlayerId, String rawBattleId, int score) {
        String playerId = Ids.validPlayerId(rawPlayerId);
        UUID battleId = Ids.parseBattleId(rawBattleId);
        if (score < 0) {
            throw ApiException.badRequest("SCORE_OUT_OF_RANGE", "score must not be negative");
        }
        CompletionOutcome outcome = transactions.completeBattle(playerId, battleId, score);
        Optional<Integer> position = leaderboardSync.deliverDailyTotal(playerId, outcome.day(), outcome.total(), outcome.version());
        return new CompleteBattleResponse(battleId, outcome.day(), outcome.total(), position.orElse(null),
                position.isPresent() ? "DONE" : "PENDING");
    }
}
