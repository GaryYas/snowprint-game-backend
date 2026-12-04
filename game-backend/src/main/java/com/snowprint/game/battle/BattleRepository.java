package com.snowprint.game.battle;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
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

    /** The player's total for a day and its version (increases with every change). */
    public record DailyTotal(LocalDate day, long total, long version) {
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
     * @param playerId the player
     * @param levelId  the level
     * @param day      the game day
     * @param max      the level's daily limit
     * @return the new count, or empty if the daily limit is already reached
     */
    public Optional<Integer> incrementStartsIfBelow(String playerId, int levelId, LocalDate day, int max) {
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
                .optional();
    }

    /**
     * Inserts a battle with status STARTED, unless the player already used this idempotency key.
     * <p>
     * A parallel request with the same key waits on the unique index until the first one commits
     * or rolls back, so exactly one of them inserts.
     *
     * @param battleId       the new battle's id
     * @param playerId       the player
     * @param levelId        the level
     * @param maxScore       the level's maximum score, kept for the completion check
     * @param day            the game day the battle belongs to
     * @param idempotencyKey the client's Idempotency-Key, or {@code null}
     * @param startedAt      the start time
     * @return {@code true} if inserted; {@code false} if the key was already used
     */
    public boolean insertStartedBattle(UUID battleId, String playerId, int levelId, int maxScore, LocalDate day,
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
                .param("at", GameDay.toTimestamp(startedAt))
                .update() == 1;
    }

    /**
     * Finds a battle of the player.
     *
     * @param battleId the battle
     * @param playerId the player who must own it
     * @return the battle's day, status, score and maximum score, or empty if the player has no
     *         such battle
     */
    public Optional<BattleRow> findBattle(UUID battleId, String playerId) {
        return jdbc.sql("SELECT day, status, score, max_score FROM battle WHERE id = :id AND player_id = :p")
                .param("id", battleId)
                .param("p", playerId)
                .query(BattleRow.class)
                .optional();
    }

    /**
     * Finds the battle the player started with an idempotency key.
     *
     * @param playerId       the player
     * @param idempotencyKey the key
     * @return the battle's id, level and day, or empty if the key wasn't used
     */
    public Optional<KeyedBattle> findByIdempotencyKey(String playerId, String idempotencyKey) {
        return jdbc.sql("SELECT id, level_id, day FROM battle WHERE player_id = :p AND idempotency_key = :key")
                .param("p", playerId)
                .param("key", idempotencyKey)
                .query(KeyedBattle.class)
                .optional();
    }

    /**
     * Completes the battle, only if it belongs to the player, is still STARTED, not expired and the
     * score is within the battle's maximum.
     * <p>
     * Of many parallel completions exactly one gets the day back.
     *
     * @param battleId     the battle
     * @param playerId     the player who must own it
     * @param score        the battle's score
     * @param now          the completion time
     * @param startedAfter battles started at or before this time are expired
     * @return the day the battle belongs to, or empty if it wasn't completed now
     */
    public Optional<LocalDate> completeIfStarted(UUID battleId, String playerId, int score, Instant now,
                                        Instant startedAfter) {
        return jdbc.sql("""
                UPDATE battle SET status = 'COMPLETED', score = :score, completed_at = :now
                WHERE id = :id AND player_id = :p AND status = 'STARTED' AND started_at > :startedAfter
                  AND :score <= max_score
                RETURNING day
                """)
                .param("score", score)
                .param("now", GameDay.toTimestamp(now))
                .param("id", battleId)
                .param("p", playerId)
                .param("startedAfter", GameDay.toTimestamp(startedAfter))
                .query(LocalDate.class)
                .optional();
    }

    /**
     * Adds the score to the player's total for that day and increases the total's version.
     *
     * @param playerId the player
     * @param day      the game day
     * @param score    the score to add
     * @return the day, the new total and its version
     */
    public DailyTotal addToDailyTotal(String playerId, LocalDate day, int score) {
        return jdbc.sql("""
                INSERT INTO daily_score (player_id, day, total, version) VALUES (:p, :d, :score, 1)
                ON CONFLICT (player_id, day)
                DO UPDATE SET total = daily_score.total + EXCLUDED.total, version = daily_score.version + 1
                RETURNING day, total, version
                """)
                .param("p", playerId)
                .param("d", day)
                .param("score", score)
                .query(DailyTotal.class)
                .single();
    }

    /**
     * Finds the player's total for a day.
     *
     * @param playerId the player
     * @param day      the game day
     * @return the day, the total and its version, or empty if the player has no score that day
     */
    public Optional<DailyTotal> findDailyTotal(String playerId, LocalDate day) {
        return jdbc.sql("SELECT day, total, version FROM daily_score WHERE player_id = :p AND day = :d")
                .param("p", playerId)
                .param("d", day)
                .query(DailyTotal.class)
                .optional();
    }
}
