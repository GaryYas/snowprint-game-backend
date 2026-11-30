package com.snowprint.game.leaderboard;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.snowprint.game.external.ExternalModels.LeaderboardPosition;
import com.snowprint.game.external.LeaderboardClient;

/**
 * Delivers a new daily total right after the score transaction has committed (never inside it:
 * no HTTP call holds a database connection). If delivery fails, the pending row stays and the
 * {@link LeaderboardSyncRelay} retries it.
 */
@Service
public class LeaderboardSyncService {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardSyncService.class);
    private static final Duration FIRST_RETRY = Duration.ofSeconds(1);

    public record SyncResult(boolean delivered, Integer position) {
    }

    private final LeaderboardClient leaderboard;
    private final LeaderboardSyncRepository syncs;
    private final Clock clock;

    LeaderboardSyncService(LeaderboardClient leaderboard, LeaderboardSyncRepository syncs, Clock clock) {
        this.leaderboard = leaderboard;
        this.syncs = syncs;
        this.clock = clock;
    }

    public SyncResult syncNow(String playerId, LocalDate day, long total, long version) {
        try {
            leaderboard.update(playerId, total, day, version);
        } catch (RuntimeException e) {
            log.warn("Leaderboard update for {} on {} failed, relay will retry: {}", playerId, day, e.toString());
            syncs.scheduleRetry(playerId, day, clock.instant().plus(FIRST_RETRY));
            return new SyncResult(false, null);
        }
        syncs.markSynced(playerId, day, version);
        return new SyncResult(true, positionOrNull(playerId, day));
    }

    /** Best effort: the position is informational, a failure here doesn't fail the request. */
    public Integer positionOrNull(String playerId, LocalDate day) {
        try {
            return leaderboard.position(playerId, day).map(LeaderboardPosition::position).orElse(null);
        } catch (RuntimeException e) {
            log.warn("Leaderboard position for {} on {} unavailable: {}", playerId, day, e.toString());
            return null;
        }
    }
}
