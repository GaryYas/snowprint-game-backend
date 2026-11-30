package com.snowprint.game.battle;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.snowprint.game.battle.BattleRepository.CompletedBattle;
import com.snowprint.game.battle.BattleRepository.DailyTotal;
import com.snowprint.game.battle.BattleResults.CompletionOutcome;
import com.snowprint.game.battle.BattleResults.StartedBattle;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.ExternalModels.GameConfig;
import com.snowprint.game.external.ExternalModels.LevelConfig;
import com.snowprint.game.leaderboard.LeaderboardSyncRepository;
import com.snowprint.game.player.PlayerRepository;

/**
 * The database transactions of the battle endpoints. Short, with no HTTP calls inside: the
 * config is fetched before, the leaderboard is called after commit (see {@link BattleService}).
 * Kept in a separate bean from {@link BattleService} so the transactional proxy is always used
 * (no self-invocation).
 */
@Service
class BattleTransactions {

    private final BattleRepository battles;
    private final BattleReadRepository battleReads;
    private final PlayerRepository players;
    private final LeaderboardSyncRepository syncs;
    private final Clock clock;
    private final Duration maxDuration;
    private final Duration lastActiveThrottle;

    BattleTransactions(BattleRepository battles, BattleReadRepository battleReads, PlayerRepository players,
                       LeaderboardSyncRepository syncs, Clock clock, GameProperties properties) {
        this.battles = battles;
        this.battleReads = battleReads;
        this.players = players;
        this.syncs = syncs;
        this.clock = clock;
        this.maxDuration = properties.battle().maxDuration();
        this.lastActiveThrottle = properties.player().lastActiveThrottle();
    }

    @Transactional
    public StartedBattle start(String playerId, LevelConfig level, String idempotencyKey) {
        Instant now = clock.instant();
        LocalDate day = GameDay.of(now);
        players.touch(playerId, now, now.minus(lastActiveThrottle));

        if (idempotencyKey != null) {
            Optional<UUID> existing = battles.findByIdempotencyKey(playerId, idempotencyKey);
            if (existing.isPresent()) {
                return new StartedBattle(existing.get(), level.id(), day,
                        battles.startsOn(playerId, level.id(), day), level.maxAttemptsPerDay());
            }
        }

        OptionalInt count = battles.incrementStartsIfBelow(playerId, level.id(), day, level.maxAttemptsPerDay());
        if (count.isEmpty()) {
            throw ApiException.tooManyRequests("DAILY_LIMIT_REACHED", "level " + level.id()
                    + " can be started at most " + level.maxAttemptsPerDay() + " times per day");
        }
        UUID battleId = UUID.randomUUID();
        battles.insertStarted(battleId, playerId, level.id(), day, idempotencyKey, now);
        return new StartedBattle(battleId, level.id(), day, count.getAsInt(), level.maxAttemptsPerDay());
    }

    @Transactional(readOnly = true)
    public Optional<StartedBattle> findByIdempotencyKey(String playerId, String idempotencyKey, LevelConfig level) {
        LocalDate day = GameDay.of(clock.instant());
        return battles.findByIdempotencyKey(playerId, idempotencyKey)
                .map(id -> new StartedBattle(id, level.id(), day, battles.startsOn(playerId, level.id(), day),
                        level.maxAttemptsPerDay()));
    }

    /**
     * Completes the battle and adds its score to the total of the day the battle STARTED, and
     * records the new total for delivery to the Leaderboard, all in one transaction.
     */
    @Transactional
    public CompletionOutcome complete(String playerId, UUID battleId, int score, GameConfig config) {
        Instant now = clock.instant();
        players.touch(playerId, now, now.minus(lastActiveThrottle));

        Optional<CompletedBattle> completed = battles.complete(battleId, playerId, score, now, now.minus(maxDuration));
        if (completed.isEmpty()) {
            return explainRefusal(playerId, battleId, score);
        }

        CompletedBattle battle = completed.get();
        LevelConfig level = config.level(battle.levelId()).orElseThrow(() ->
                ApiException.badRequest("UNKNOWN_LEVEL", "level " + battle.levelId() + " no longer exists"));
        if (score > level.maxScore()) {
            // Exception → rollback: the battle stays STARTED and can be completed with a valid score.
            throw ApiException.badRequest("SCORE_OUT_OF_RANGE",
                    "score must be between 0 and " + level.maxScore() + " for level " + level.id());
        }

        DailyTotal total = battles.addToDailyTotal(playerId, battle.day(), score);
        syncs.upsertPending(playerId, battle.day(), total.total(), total.version(), now);
        return new CompletionOutcome(battle.day(), total.total(), total.version(), false);
    }

    private CompletionOutcome explainRefusal(String playerId, UUID battleId, int score) {
        BattleEntity battle = battleReads.findById(battleId)
                .filter(b -> b.playerId().equals(playerId))
                .orElseThrow(() -> ApiException.notFound("BATTLE_NOT_FOUND", "battle not found"));
        if (battle.status() == BattleEntity.Status.COMPLETED) {
            if (battle.score() != null && battle.score() == score) {
                // A retry of a completion that already succeeded: answer like the first time.
                DailyTotal total = battles.dailyTotal(playerId, battle.day()).orElse(new DailyTotal(score, 0));
                return new CompletionOutcome(battle.day(), total.total(), total.version(), true);
            }
            throw ApiException.conflict("BATTLE_ALREADY_COMPLETED", "battle was already completed with another score");
        }
        throw ApiException.gone("BATTLE_EXPIRED", "battle must be completed within " + maxDuration.toMinutes()
                + " minutes of its start");
    }
}
