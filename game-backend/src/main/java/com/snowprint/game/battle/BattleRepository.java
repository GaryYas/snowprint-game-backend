package com.snowprint.game.battle;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.snowprint.game.common.GameDay;

/**
 * The race-prone writes, each as ONE atomic SQL statement. Two requests can't both pass a
 * check, because the check and the write happen together in the database under the row lock.
 */
@Repository
public class BattleRepository {

    public record DailyTotal(long total, long version) {
    }

    /** A battle found by its idempotency key. */
    public record KeyedBattle(UUID id, int levelId, LocalDate day) {
    }

    /** What a refused completion needs to know about the battle. */
    public record BattleRow(LocalDate day, String status, Integer score, int maxScore) {
        boolean completed() {
            return "COMPLETED".equals(status);
        }
    }

    private final JdbcClient jdbc;

    BattleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Counts one more start of the level on {@code day}, only if fewer than {@code max} so far
     * (a level with {@code max = 0} can't be started at all).
     *
     * @return the new count, or empty if the daily limit is already reached
     */
    public OptionalInt incrementStartsIfBelow(String playerId, int levelId, LocalDate day, int max) {
        return jdbc.sql("""
                INSERT INTO daily_level_starts (player_id, level_id, day, count)
                SELECT :p, :l, :d, 1 WHERE :max > 0
                ON CONFLICT (player_id, level_id, day)
                DO UPDATE SET count = daily_level_starts.count + 1
                WHERE daily_level_starts.count < :max
                RETURNING count
                """)
                .param("p", playerId)
                .param("l", levelId)
                .param("d", day)
                .param("max", max)
                .query(Integer.class)
                .optional()
                .map(OptionalInt::of)
                .orElse(OptionalInt.empty());
    }

    /**
     * Inserts a STARTED battle; returns false if the player already used this idempotency key.
     * A parallel request with the same key waits on the unique index until the first one commits
     * or rolls back, so exactly one of them inserts.
     */
    public boolean insertStarted(UUID battleId, String playerId, int levelId, int maxScore, LocalDate day,
                                 String idempotencyKey, Instant startedAt) {
        return jdbc.sql("""
                INSERT INTO battle (id, player_id, level_id, max_score, day, status, idempotency_key, started_at)
                VALUES (:id, :p, :l, :maxScore, :d, 'STARTED', :key, :at)
                ON CONFLICT (player_id, idempotency_key) DO NOTHING
                """)
                .param("id", battleId)
                .param("p", playerId)
                .param("l", levelId)
                .param("maxScore", maxScore)
                .param("d", day)
                .param("key", idempotencyKey)
                .param("at", GameDay.utc(startedAt))
                .update() == 1;
    }

    public Optional<BattleRow> find(UUID battleId, String playerId) {
        return jdbc.sql("SELECT day, status, score, max_score FROM battle WHERE id = :id AND player_id = :p")
                .param("id", battleId)
                .param("p", playerId)
                .query(BattleRow.class)
                .optional();
    }

    public Optional<KeyedBattle> findByIdempotencyKey(String playerId, String idempotencyKey) {
        return jdbc.sql("SELECT id, level_id, day FROM battle WHERE player_id = :p AND idempotency_key = :key")
                .param("p", playerId)
                .param("key", idempotencyKey)
                .query(KeyedBattle.class)
                .optional();
    }

    /**
     * Completes the battle only if it belongs to the player, is still STARTED, not expired and the
     * score is within the battle's maximum. Of many parallel completions exactly one gets the day
     * back.
     */
    public Optional<LocalDate> complete(UUID battleId, String playerId, int score, Instant now,
                                        Instant startedAfter) {
        return jdbc.sql("""
                UPDATE battle SET status = 'COMPLETED', score = :score, completed_at = :now
                WHERE id = :id AND player_id = :p AND status = 'STARTED' AND started_at > :startedAfter
                  AND :score <= max_score
                RETURNING day
                """)
                .param("score", score)
                .param("now", GameDay.utc(now))
                .param("id", battleId)
                .param("p", playerId)
                .param("startedAfter", GameDay.utc(startedAfter))
                .query(LocalDate.class)
                .optional();
    }

    /** Adds the score to the player's total for that day and bumps its version. */
    public DailyTotal addToDailyTotal(String playerId, LocalDate day, int score) {
        return jdbc.sql("""
                INSERT INTO daily_score (player_id, day, total, version) VALUES (:p, :d, :score, 1)
                ON CONFLICT (player_id, day)
                DO UPDATE SET total = daily_score.total + EXCLUDED.total, version = daily_score.version + 1
                RETURNING total, version
                """)
                .param("p", playerId)
                .param("d", day)
                .param("score", score)
                .query(DailyTotal.class)
                .single();
    }

    public Optional<DailyTotal> dailyTotal(String playerId, LocalDate day) {
        return jdbc.sql("SELECT total, version FROM daily_score WHERE player_id = :p AND day = :d")
                .param("p", playerId)
                .param("d", day)
                .query(DailyTotal.class)
                .optional();
    }
}
