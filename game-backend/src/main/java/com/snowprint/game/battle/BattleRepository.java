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

    public record CompletedBattle(LocalDate day, int levelId) {
    }

    public record DailyTotal(long total, long version) {
    }

    private final JdbcClient jdbc;

    BattleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Counts one more start of the level on {@code day}, only if fewer than {@code max} so far.
     *
     * @return the new count, or empty if the daily limit is already reached
     */
    public OptionalInt incrementStartsIfBelow(String playerId, int levelId, LocalDate day, int max) {
        return jdbc.sql("""
                INSERT INTO daily_level_starts (player_id, level_id, day, count) VALUES (:p, :l, :d, 1)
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

    public int startsOn(String playerId, int levelId, LocalDate day) {
        return jdbc.sql("SELECT count FROM daily_level_starts WHERE player_id = :p AND level_id = :l AND day = :d")
                .param("p", playerId)
                .param("l", levelId)
                .param("d", day)
                .query(Integer.class)
                .optional()
                .orElse(0);
    }

    public void insertStarted(UUID battleId, String playerId, int levelId, LocalDate day, String idempotencyKey,
                              Instant startedAt) {
        jdbc.sql("""
                INSERT INTO battle (id, player_id, level_id, day, status, idempotency_key, started_at)
                VALUES (:id, :p, :l, :d, 'STARTED', :key, :at)
                """)
                .param("id", battleId)
                .param("p", playerId)
                .param("l", levelId)
                .param("d", day)
                .param("key", idempotencyKey)
                .param("at", GameDay.utc(startedAt))
                .update();
    }

    public Optional<UUID> findByIdempotencyKey(String playerId, String idempotencyKey) {
        return jdbc.sql("SELECT id FROM battle WHERE player_id = :p AND idempotency_key = :key")
                .param("p", playerId)
                .param("key", idempotencyKey)
                .query(UUID.class)
                .optional();
    }

    /**
     * Completes the battle only if it belongs to the player, is still STARTED and not expired.
     * Of many parallel completions exactly one gets a row back.
     */
    public Optional<CompletedBattle> complete(UUID battleId, String playerId, int score, Instant now,
                                              Instant startedAfter) {
        return jdbc.sql("""
                UPDATE battle SET status = 'COMPLETED', score = :score, completed_at = :now
                WHERE id = :id AND player_id = :p AND status = 'STARTED' AND started_at > :startedAfter
                RETURNING day, level_id
                """)
                .param("score", score)
                .param("now", GameDay.utc(now))
                .param("id", battleId)
                .param("p", playerId)
                .param("startedAfter", GameDay.utc(startedAfter))
                .query((rs, n) -> new CompletedBattle(rs.getObject("day", LocalDate.class), rs.getInt("level_id")))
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
                .query((rs, n) -> new DailyTotal(rs.getLong("total"), rs.getLong("version")))
                .single();
    }

    public Optional<DailyTotal> dailyTotal(String playerId, LocalDate day) {
        return jdbc.sql("SELECT total, version FROM daily_score WHERE player_id = :p AND day = :d")
                .param("p", playerId)
                .param("d", day)
                .query((rs, n) -> new DailyTotal(rs.getLong("total"), rs.getLong("version")))
                .optional();
    }
}
