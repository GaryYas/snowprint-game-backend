package com.snowprint.game.battle;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.snowprint.game.battle.BattleRepository.BattleRow;
import com.snowprint.game.battle.BattleRepository.DailyTotal;
import com.snowprint.game.battle.BattleRepository.KeyedBattle;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.config.LevelConfig;
import com.snowprint.game.leaderboard.LeaderboardOutboxRepository;
import com.snowprint.game.player.PlayerRepository;

/**
 * The database transactions of the battle endpoints. Short, with no HTTP calls inside: the
 * config is fetched before, the leaderboard is called after commit (see {@link BattleService}).
 * Kept in a separate bean from {@link BattleService} so the transactional proxy is always used
 * (no self-invocation).
 */
@Service
class BattleTransactions {

    /** The player's total for the battle's day: after this completion, or the current one for a repeat. */
    record CompletionOutcome(LocalDate day, long total, long version) {
    }

    private final BattleRepository battles;
    private final PlayerRepository players;
    private final LeaderboardOutboxRepository syncs;
    private final Clock clock;
    private final Duration maxDuration;

    BattleTransactions(BattleRepository battles, PlayerRepository players,
                       LeaderboardOutboxRepository syncs, Clock clock, GameProperties properties) {
        this.battles = battles;
        this.players = players;
        this.syncs = syncs;
        this.clock = clock;
        this.maxDuration = properties.battle().maxDuration();
    }

    /**
     * Starts a battle on the level and counts it toward the player's daily limit for that level.
     * <p>
     * The battle is inserted first: if the Idempotency-Key was already used, the earlier battle is
     * returned and nothing is counted. Otherwise the start is counted; at the daily limit the
     * 429 rolls back the inserted battle too.
     *
     * @param playerId       the validated player id; the player is created on first contact
     * @param level          the level's current config (daily limit and maximum score)
     * @param idempotencyKey the client's Idempotency-Key, or {@code null} if none was sent
     * @return the new battle, or the earlier battle started with the same Idempotency-Key, with
     *         the number of starts on the battle's day and the daily limit
     * @throws com.snowprint.game.common.ApiException 409 {@code IDEMPOTENCY_KEY_REUSED} if the key
     *         was used for another level; 429 {@code DAILY_LIMIT_REACHED} if the limit is reached
     */
    @Transactional
    public StartBattleResponse startBattle(String playerId, LevelConfig level, String idempotencyKey) {
        Instant now = clock.instant();
        LocalDate day = GameDay.of(now);
        players.createOrTouch(playerId, now);

        UUID battleId = UUID.randomUUID();
        if (!battles.insertStartedBattle(battleId, playerId, level.id(), level.maxScore(), day, idempotencyKey, now)) {
            // The key was used before: answer with that battle, as it was stored.
            KeyedBattle existingBattle = battles.findByIdempotencyKey(playerId, idempotencyKey).orElseThrow();
            if (existingBattle.levelId() != level.id()) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                        "this Idempotency-Key was already used to start a battle on level " + existingBattle.levelId());
            }
            int startedThatDay = players.findStartCounts(playerId, existingBattle.day()).getOrDefault(existingBattle.levelId(), 0);
            return new StartBattleResponse(existingBattle.id(), existingBattle.levelId(), existingBattle.day(),
                    startedThatDay, level.maxAttemptsPerDay());
        }

        OptionalInt count = battles.incrementStartsIfBelow(playerId, level.id(), day, level.maxAttemptsPerDay());
        if (count.isEmpty()) {
            throw ApiException.tooManyRequests("DAILY_LIMIT_REACHED", "level " + level.id()
                    + " can be started at most " + level.maxAttemptsPerDay() + " times per day");
        }
        return new StartBattleResponse(battleId, level.id(), day, count.getAsInt(), level.maxAttemptsPerDay());
    }

    /**
     * Completes the battle and adds its score to the player's total for the day the battle started.
     * <p>
     * In the same transaction the new total is recorded for delivery to the Leaderboard. The score
     * limit was stored with the battle, so no config is needed here. A repeated completion with
     * the same score doesn't add it again; it returns the player's current total for that day,
     * which includes any battles completed since.
     *
     * @param playerId the validated player id; must own the battle
     * @param battleId the battle to complete
     * @param score    the battle's score, not negative
     * @return the battle's day with the player's daily total and its version (current, for a repeat)
     * @throws com.snowprint.game.common.ApiException 404 {@code BATTLE_NOT_FOUND}, 409
     *         {@code BATTLE_ALREADY_COMPLETED}, 400 {@code SCORE_OUT_OF_RANGE} or 410
     *         {@code BATTLE_EXPIRED}
     */
    @Transactional
    public CompletionOutcome completeBattle(String playerId, UUID battleId, int score) {
        Instant now = clock.instant();
        players.createOrTouch(playerId, now);

        Optional<LocalDate> day = battles.completeIfStarted(battleId, playerId, score, now, now.minus(maxDuration));
        if (day.isEmpty()) {
            return replayCompletionOrRefuse(playerId, battleId, score);
        }
        DailyTotal total = battles.addToDailyTotal(playerId, day.get(), score);
        syncs.upsertPending(playerId, day.get(), total.total(), total.version(), now);
        return new CompletionOutcome(day.get(), total.total(), total.version());
    }

    /** A retry of a completion that already succeeded gets the current daily total; anything else is refused. */
    private CompletionOutcome replayCompletionOrRefuse(String playerId, UUID battleId, int score) {
        BattleRow battle = battles.findBattle(battleId, playerId)
                .orElseThrow(() -> ApiException.notFound("BATTLE_NOT_FOUND", "battle not found"));
        if (battle.completed()) {
            if (Objects.equals(battle.score(), score)) {
                DailyTotal total = battles.findDailyTotal(playerId, battle.day()).orElseThrow();
                return new CompletionOutcome(battle.day(), total.total(), total.version());
            }
            throw ApiException.conflict("BATTLE_ALREADY_COMPLETED", "battle was already completed with another score");
        }
        if (score > battle.maxScore()) {
            throw ApiException.badRequest("SCORE_OUT_OF_RANGE", "score must be between 0 and " + battle.maxScore());
        }
        throw ApiException.gone("BATTLE_EXPIRED", "battle must be completed within " + maxDuration.toMinutes()
                + " minutes of its start");
    }
}
