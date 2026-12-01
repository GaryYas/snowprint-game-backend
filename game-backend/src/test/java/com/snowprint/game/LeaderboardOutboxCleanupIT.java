package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import com.snowprint.game.leaderboard.LeaderboardOutboxCleanup;

/** The cleanup deletes only finished rows of days the relay no longer handles, in batches. */
@TestPropertySource(properties = "game.sync.cleanup-batch-size=2")
class LeaderboardOutboxCleanupIT extends IntegrationTest {

    // The clock is at 2026-11-30 12:00 and give-up-after is 2 days: days before 2026-11-28 are past
    // the relay's window (2026-11-27 ended on 11-28 00:00, plus 2 days is 11-30 00:00).
    private static final LocalDate OLD = LocalDate.of(2026, 11, 27);
    private static final LocalDate RECENT = LocalDate.of(2026, 11, 28);

    @Autowired
    private LeaderboardOutboxCleanup cleanup;

    @Test
    void deletesOnlyFinishedRowsOfDaysPastTheRelayWindow() {
        outboxRow("delivered-1", OLD, 3, 3, false);
        outboxRow("delivered-2", OLD, 1, 1, false);
        outboxRow("abandoned", OLD, 2, 0, true);
        outboxRow("pending", OLD, 2, 1, false);           // still waiting for delivery: kept
        outboxRow("recent", RECENT, 1, 1, false);         // the relay may still need its day: kept

        int deleted = cleanup.deleteFinishedRows();       // 3 rows with a batch size of 2: two batches

        assertThat(deleted).isEqualTo(3);
        assertThat(jdbc.sql("SELECT player_id FROM leaderboard_sync ORDER BY player_id").query(String.class).list())
                .containsExactly("pending", "recent");
    }

    private void outboxRow(String playerId, LocalDate day, long version, long syncedVersion, boolean abandoned) {
        jdbc.sql("INSERT INTO player (id, created_at, last_active) VALUES (:p, now(), now())")
                .param("p", playerId)
                .update();
        jdbc.sql("""
                INSERT INTO leaderboard_sync (player_id, day, total, version, synced_version, next_attempt_at, abandoned_at)
                VALUES (:p, :d, 100, :v, :s, now(), CASE WHEN :abandoned THEN now() END)
                """)
                .param("p", playerId)
                .param("d", day)
                .param("v", version)
                .param("s", syncedVersion)
                .param("abandoned", abandoned)
                .update();
    }
}
