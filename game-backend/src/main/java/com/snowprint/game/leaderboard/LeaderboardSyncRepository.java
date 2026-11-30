package com.snowprint.game.leaderboard;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.snowprint.game.common.GameDay;

/**
 * Outbox-style "to do" rows: per player and day, the latest total that the Leaderboard still has
 * to receive. Written in the same transaction as the score, so a completed battle can never be
 * lost on its way to the Leaderboard.
 */
@Repository
public class LeaderboardSyncRepository {

    public record PendingSync(String playerId, LocalDate day, long total, long version, int attempts) {
    }

    private final JdbcClient jdbc;

    LeaderboardSyncRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records that {@code total}/{@code version} must reach the Leaderboard (keeps only the newest). */
    public void upsertPending(String playerId, LocalDate day, long total, long version, Instant now) {
        jdbc.sql("""
                INSERT INTO leaderboard_sync (player_id, day, total, version, next_attempt_at)
                VALUES (:p, :d, :total, :version, :now)
                ON CONFLICT (player_id, day) DO UPDATE
                SET total = EXCLUDED.total, version = EXCLUDED.version, attempts = 0,
                    next_attempt_at = EXCLUDED.next_attempt_at, abandoned_at = NULL
                WHERE leaderboard_sync.version < EXCLUDED.version
                """)
                .param("p", playerId)
                .param("d", day)
                .param("total", total)
                .param("version", version)
                .param("now", GameDay.utc(now))
                .update();
    }

    public void markSynced(String playerId, LocalDate day, long version) {
        jdbc.sql("""
                UPDATE leaderboard_sync SET synced_version = GREATEST(synced_version, :version), attempts = 0
                WHERE player_id = :p AND day = :d
                """)
                .param("version", version)
                .param("p", playerId)
                .param("d", day)
                .update();
    }

    public void scheduleRetry(String playerId, LocalDate day, Instant nextAttemptAt) {
        jdbc.sql("""
                UPDATE leaderboard_sync SET attempts = attempts + 1, next_attempt_at = :next
                WHERE player_id = :p AND day = :d
                """)
                .param("next", GameDay.utc(nextAttemptAt))
                .param("p", playerId)
                .param("d", day)
                .update();
    }

    public void abandon(String playerId, LocalDate day, Instant now) {
        jdbc.sql("UPDATE leaderboard_sync SET abandoned_at = :now WHERE player_id = :p AND day = :d")
                .param("now", GameDay.utc(now))
                .param("p", playerId)
                .param("d", day)
                .update();
    }

    public boolean isSynced(String playerId, LocalDate day, long version) {
        return jdbc.sql("SELECT synced_version >= :version FROM leaderboard_sync WHERE player_id = :p AND day = :d")
                .param("version", version)
                .param("p", playerId)
                .param("d", day)
                .query(Boolean.class)
                .optional()
                .orElse(true);
    }

    /**
     * Claims up to {@code limit} due rows in one statement: {@code SKIP LOCKED} lets several
     * instances run the relay without taking the same rows, and pushing {@code next_attempt_at}
     * to {@code claimUntil} hands the row to another instance if this one dies mid-send.
     */
    public List<PendingSync> claimDue(Instant now, Instant claimUntil, int limit) {
        return jdbc.sql("""
                UPDATE leaderboard_sync SET next_attempt_at = :claimUntil
                WHERE (player_id, day) IN (
                    SELECT player_id, day FROM leaderboard_sync
                    WHERE synced_version < version AND abandoned_at IS NULL AND next_attempt_at <= :now
                    ORDER BY next_attempt_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED)
                RETURNING player_id, day, total, version, attempts
                """)
                .param("claimUntil", GameDay.utc(claimUntil))
                .param("now", GameDay.utc(now))
                .param("limit", limit)
                .query((rs, n) -> new PendingSync(rs.getString("player_id"), rs.getObject("day", LocalDate.class),
                        rs.getLong("total"), rs.getLong("version"), rs.getInt("attempts")))
                .list();
    }
}
