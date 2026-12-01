package com.snowprint.game.leaderboard;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.snowprint.game.common.GameDay;

/**
 * The outbox: per player and day, the latest total and how far it has been delivered
 * ({@code synced_version}); a row is pending while {@code synced_version < version}. Written in
 * the same transaction as the score, so a completed battle can never be lost on its way to the
 * Leaderboard.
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
                    next_attempt_at = EXCLUDED.next_attempt_at, abandoned_at = NULL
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
     * Marks a version as delivered. An older version reported late never lowers it.
     *
     * @param playerId the player
     * @param day      the game day
     * @param version  the version the Leaderboard accepted
     */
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
     * Gives up delivering a row, only if it still holds the version that was tried.
     *
     * @param playerId the player
     * @param day      the game day
     * @param version  the version that is given up
     * @param now      the current time, stored as the time it was given up
     */
    public void abandon(String playerId, LocalDate day, long version, Instant now) {
        jdbc.sql("""
                UPDATE leaderboard_sync SET abandoned_at = :now
                WHERE player_id = :p AND day = :d AND version = :version
                """)
                .param("now", GameDay.toTimestamp(now))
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
                    WHERE synced_version < version AND abandoned_at IS NULL AND next_attempt_at <= :now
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

    /**
     * Deletes finished rows of days before {@code day}: delivered, or abandoned by the relay.
     * <p>
     * Rows still waiting for delivery are never deleted. Deletes at most {@code limit} rows, so one
     * call holds few locks; call it again until it deletes fewer.
     *
     * @param day   rows of days before this one may be deleted
     * @param limit the maximum number of rows to delete
     * @return how many rows were deleted
     */
    public int deleteFinishedBefore(LocalDate day, int limit) {
        return jdbc.sql("""
                DELETE FROM leaderboard_sync
                WHERE (player_id, day) IN (
                    SELECT player_id, day FROM leaderboard_sync
                    WHERE day < :day AND (synced_version >= version OR abandoned_at IS NOT NULL)
                    LIMIT :limit)
                """)
                .param("day", day)
                .param("limit", limit)
                .update();
    }
}
