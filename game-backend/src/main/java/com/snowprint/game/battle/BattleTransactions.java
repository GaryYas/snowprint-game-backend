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

    /** The day's total after a completion (also for a repeated completion of the same battle). */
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
     * Inserts the battle first: if the Idempotency-Key was already used, the earlier battle is
     * returned and nothing is counted. Otherwise the start is counted; at the daily limit the
     * 429 rolls back the inserted battle too.
     */
    @Transactional
    public StartBattleResponse start(String playerId, LevelConfig level, String idempotencyKey) {
        Instant now = clock.instant();
        LocalDate day = GameDay.of(now);
        players.touch(playerId, now);

        UUID battleId = UUID.randomUUID();
        if (!battles.insertStarted(battleId, playerId, level.id(), level.maxScore(), day, idempotencyKey, now)) {
            // The key was used before: answer with that battle, as it was stored.
            KeyedBattle existing = battles.findByIdempotencyKey(playerId, idempotencyKey).orElseThrow();
            if (existing.levelId() != level.id()) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                        "this Idempotency-Key was already used to start a battle on level " + existing.levelId());
            }
            int startedThatDay = players.startsOn(playerId, existing.day()).getOrDefault(existing.levelId(), 0);
            return new StartBattleResponse(existing.id(), existing.levelId(), existing.day(), startedThatDay,
                    level.maxAttemptsPerDay());
        }

        OptionalInt count = battles.incrementStartsIfBelow(playerId, level.id(), day, level.maxAttemptsPerDay());
        if (count.isEmpty()) {
            throw ApiException.tooManyRequests("DAILY_LIMIT_REACHED", "level " + level.id()
                    + " can be started at most " + level.maxAttemptsPerDay() + " times per day");
        }
        return new StartBattleResponse(battleId, level.id(), day, count.getAsInt(), level.maxAttemptsPerDay());
    }

    /**
     * Completes the battle and adds its score to the total of the day the battle STARTED, and
     * records the new total for delivery to the Leaderboard, all in one transaction. The score
     * limit was stored with the battle, so no config is needed here.
     */
    @Transactional
    public CompletionOutcome complete(String playerId, UUID battleId, int score) {
        Instant now = clock.instant();
        players.touch(playerId, now);

        Optional<LocalDate> day = battles.complete(battleId, playerId, score, now, now.minus(maxDuration));
        if (day.isEmpty()) {
            return replayOrRefuse(playerId, battleId, score);
        }
        DailyTotal total = battles.addToDailyTotal(playerId, day.get(), score);
        syncs.upsertPending(playerId, day.get(), total.total(), total.version(), now);
        return new CompletionOutcome(day.get(), total.total(), total.version());
    }

    /** A retry of a completion that already succeeded gets the same answer; anything else is refused. */
    private CompletionOutcome replayOrRefuse(String playerId, UUID battleId, int score) {
        BattleRow battle = battles.find(battleId, playerId)
                .orElseThrow(() -> ApiException.notFound("BATTLE_NOT_FOUND", "battle not found"));
        if (battle.completed()) {
            if (Objects.equals(battle.score(), score)) {
                DailyTotal total = battles.dailyTotal(playerId, battle.day()).orElseThrow();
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
