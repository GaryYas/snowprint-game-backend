package com.snowprint.game.leaderboard;

import java.time.LocalDate;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.snowprint.game.leaderboard.LeaderboardClient;

/**
 * Delivers daily totals to the Leaderboard: right after the score transaction has committed
 * (never inside it: no HTTP call holds a database connection), and again from the
 * {@link LeaderboardOutboxRelay} for whatever the request couldn't deliver.
 */
@Service
public class LeaderboardScorePublisher {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardScorePublisher.class);

    private final LeaderboardClient leaderboard;
    private final LeaderboardOutboxRepository syncs;

    LeaderboardScorePublisher(LeaderboardClient leaderboard, LeaderboardOutboxRepository syncs) {
        this.leaderboard = leaderboard;
        this.syncs = syncs;
    }

    /**
     * Sends one versioned update and marks it synced.
     *
     * @return the player's new position (including this score), or empty if the Leaderboard
     *         didn't take it (the relay retries)
     */
    public Optional<Integer> deliver(String playerId, LocalDate day, long total, long version) {
        int position;
        try {
            position = leaderboard.update(playerId, total, day, version);
        } catch (RuntimeException e) {
            log.warn("Leaderboard update for {} on {} failed, relay will retry: {}", playerId, day, e.toString());
            return Optional.empty();
        }
        syncs.markSynced(playerId, day, version);
        return Optional.of(position);
    }
}
