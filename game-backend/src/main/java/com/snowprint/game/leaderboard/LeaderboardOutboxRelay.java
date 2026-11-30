package com.snowprint.game.leaderboard;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.leaderboard.LeaderboardOutboxRepository.PendingSync;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Background retry of leaderboard updates that the request couldn't deliver. Runs on every
 * instance; {@code SKIP LOCKED} claims keep them from sending the same row, and the version
 * makes a duplicate send harmless anyway. Backoff doubles per attempt up to {@code maxBackoff};
 * updates for days older than {@code giveUpAfter} are abandoned with an error log and a metric.
 */
@Component
public class LeaderboardOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardOutboxRelay.class);

    private final LeaderboardOutboxRepository syncs;
    private final LeaderboardScorePublisher sync;
    private final Clock clock;
    private final GameProperties.Sync settings;
    private final Counter delivered;
    private final Counter failed;
    private final Counter abandoned;

    LeaderboardOutboxRelay(LeaderboardOutboxRepository syncs, LeaderboardScorePublisher sync, Clock clock,
                         GameProperties properties, MeterRegistry meters) {
        this.syncs = syncs;
        this.sync = sync;
        this.clock = clock;
        this.settings = properties.sync();
        this.delivered = meters.counter("leaderboard.outbox.relay", "outcome", "delivered");
        this.failed = meters.counter("leaderboard.outbox.relay", "outcome", "failed");
        this.abandoned = meters.counter("leaderboard.outbox.relay", "outcome", "abandoned");
    }

    @Scheduled(fixedDelayString = "${game.sync.relay-interval}")
    void scheduled() {
        if (!settings.relayEnabled()) {
            return;
        }
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.warn("Leaderboard relay run failed: {}", e.toString());
        }
    }

    /** Processes one batch of due rows; returns how many were delivered. */
    public int runOnce() {
        Instant now = clock.instant();
        int deliveredNow = 0;
        for (PendingSync pending : syncs.claimDue(now, now.plus(settings.claimTimeout()), settings.batchSize())) {
            if (GameDay.end(pending.day()).plus(settings.giveUpAfter()).isBefore(now)) {
                log.error("Abandoning leaderboard update for {} on {} (total {}, version {}) after {} attempts",
                        pending.playerId(), pending.day(), pending.total(), pending.version(), pending.attempts());
                syncs.abandon(pending.playerId(), pending.day(), pending.version(), now);
                abandoned.increment();
            } else if (sync.deliver(pending.playerId(), pending.day(), pending.total(), pending.version()).isPresent()) {
                delivered.increment();
                deliveredNow++;
            } else {
                syncs.scheduleRetry(pending.playerId(), pending.day(), pending.version(), now.plus(backoff(pending.attempts())));
                failed.increment();
            }
        }
        return deliveredNow;
    }

    private Duration backoff(int attempts) {
        Duration backoff = LeaderboardOutboxRepository.FIRST_RETRY.multipliedBy(1L << Math.min(attempts, 20));
        return backoff.compareTo(settings.maxBackoff()) > 0 ? settings.maxBackoff() : backoff;
    }
}
