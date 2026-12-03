package com.snowprint.game.leaderboard;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.snowprint.game.common.GameDay;

/**
 * The outbox: per player and day, the latest total that still has to reach the Leaderboard. Written
 * in the same transaction as the score, so a completed battle can never be lost on its way to the
 * Leaderboard. A row exists only while its total is undelivered: it is deleted once delivered, or
 * when the relay gives up on it.
 */
@Repository
public class LeaderboardOutboxRepository {

    /** The request delivers right away; the relay only steps in if it hasn't succeeded by then. */
    static final Duration FIRST_RETRY = Duration.ofSeconds(1);

    public record PendingSync(String playerId, LocalDate day, long total, long version, int attempts) {
    }

    private final JdbcClient jdbc;

    LeaderboardOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records that a daily total must still reach the Leaderboard; keeps only the newest version.
     *
     * @param playerId the player
     * @param day      the game day the total belongs to
     * @param total    the player's total score for that day
     * @param version  the version of this total
     * @param now      the current time; the relay picks the row up one second later if the
     *                 request hasn't delivered it by then
     */
    public void upsertPending(String playerId, LocalDate day, long total, long version, Instant now) {
        jdbc.sql("""
                INSERT INTO leaderboard_sync (player_id, day, total, version, next_attempt_at)
                VALUES (:p, :d, :total, :version, :due)
                ON CONFLICT (player_id, day) DO UPDATE
                SET total = EXCLUDED.total, version = EXCLUDED.version, attempts = 0,
                    next_attempt_at = EXCLUDED.next_attempt_at
                WHERE leaderboard_sync.version < EXCLUDED.version
                """)
                .param("p", playerId)
                .param("d", day)
                .param("total", total)
                .param("version", version)
                .param("due", GameDay.toTimestamp(now.plus(FIRST_RETRY)))
                .update();
    }

    /**
     * Removes a row whose total has been delivered or given up on. A newer total written meanwhile
     * has a higher version and stays, so it is still delivered.
     *
     * @param playerId the player
     * @param day      the game day
     * @param version  the version that was delivered or given up on
     */
    public void deleteUpTo(String playerId, LocalDate day, long version) {
        jdbc.sql("""
                DELETE FROM leaderboard_sync
                WHERE player_id = :p AND day = :d AND version <= :version
                """)
                .param("p", playerId)
                .param("d", day)
                .param("version", version)
                .update();
    }

    /**
     * Schedules the next delivery attempt, only if the row still holds the version that was tried:
     * a newer total written meanwhile keeps its own (earlier) retry time.
     *
     * @param playerId      the player
     * @param day           the game day
     * @param version       the version that failed to be delivered
     * @param nextAttemptAt when to try again
     */
    public void scheduleRetry(String playerId, LocalDate day, long version, Instant nextAttemptAt) {
        jdbc.sql("""
                UPDATE leaderboard_sync SET attempts = attempts + 1, next_attempt_at = :next
                WHERE player_id = :p AND day = :d AND version = :version
                """)
                .param("next", GameDay.toTimestamp(nextAttemptAt))
                .param("p", playerId)
                .param("d", day)
                .param("version", version)
                .update();
    }

    /**
     * Claims rows whose delivery is due, so that only this instance sends them.
     * <p>
     * {@code SKIP LOCKED} lets several instances run the relay without taking the same rows, and
     * pushing {@code next_attempt_at} to {@code claimUntil} hands the row to another instance if
     * this one dies mid-send.
     *
     * @param now        the current time; rows due at or before it are claimed
     * @param claimUntil until when the claimed rows are reserved for this instance
     * @param limit      the maximum number of rows to claim
     * @return the claimed rows
     */
    public List<PendingSync> claimDue(Instant now, Instant claimUntil, int limit) {
        return jdbc.sql("""
                UPDATE leaderboard_sync SET next_attempt_at = :claimUntil
                WHERE (player_id, day) IN (
                    SELECT player_id, day FROM leaderboard_sync
                    WHERE next_attempt_at <= :now
                    ORDER BY next_attempt_at
                    LIMIT :limit
                    FOR UPDATE SKIP LOCKED)
                RETURNING player_id, day, total, version, attempts
                """)
                .param("claimUntil", GameDay.toTimestamp(claimUntil))
                .param("now", GameDay.toTimestamp(now))
                .param("limit", limit)
                .query(PendingSync.class)
                .list();
    }
}
