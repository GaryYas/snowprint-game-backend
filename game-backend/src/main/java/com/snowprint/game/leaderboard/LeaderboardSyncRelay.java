package com.snowprint.game.leaderboard;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.LeaderboardClient;
import com.snowprint.game.leaderboard.LeaderboardSyncRepository.PendingSync;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Background retry of leaderboard updates that couldn't be delivered right away. Runs on every
 * instance; {@code SKIP LOCKED} claims keep them from sending the same row, and the version
 * makes a duplicate send harmless anyway. Backoff doubles per attempt up to {@code maxBackoff};
 * updates for days older than {@code giveUpAfter} are abandoned with an error log and a metric.
 */
@Component
public class LeaderboardSyncRelay {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardSyncRelay.class);

    private final LeaderboardSyncRepository syncs;
    private final LeaderboardClient leaderboard;
    private final Clock clock;
    private final GameProperties.Sync settings;
    private final Counter delivered;
    private final Counter failed;
    private final Counter abandoned;

    LeaderboardSyncRelay(LeaderboardSyncRepository syncs, LeaderboardClient leaderboard, Clock clock,
                         GameProperties properties, MeterRegistry meters) {
        this.syncs = syncs;
        this.leaderboard = leaderboard;
        this.clock = clock;
        this.settings = properties.sync();
        this.delivered = meters.counter("leaderboard.sync.relay", "outcome", "delivered");
        this.failed = meters.counter("leaderboard.sync.relay", "outcome", "failed");
        this.abandoned = meters.counter("leaderboard.sync.relay", "outcome", "abandoned");
    }

    @Scheduled(fixedDelayString = "${game.sync.relay-interval}")
    void scheduled() {
        if (settings.relayEnabled()) {
            try {
                runOnce();
            } catch (RuntimeException e) {
                log.warn("Leaderboard relay run failed: {}", e.toString());
            }
        }
    }

    /** Processes one batch of due rows; returns how many were delivered. */
    public int runOnce() {
        Instant now = clock.instant();
        List<PendingSync> batch = syncs.claimDue(now, now.plus(settings.claimTimeout()), settings.batchSize());
        int deliveredNow = 0;
        for (PendingSync pending : batch) {
            if (tooOld(pending.day(), now)) {
                log.error("Abandoning leaderboard update for {} on {} (total {}, version {}) after {} attempts",
                        pending.playerId(), pending.day(), pending.total(), pending.version(), pending.attempts());
                syncs.abandon(pending.playerId(), pending.day(), now);
                abandoned.increment();
                continue;
            }
            try {
                leaderboard.update(pending.playerId(), pending.total(), pending.day(), pending.version());
                syncs.markSynced(pending.playerId(), pending.day(), pending.version());
                delivered.increment();
                deliveredNow++;
            } catch (RuntimeException e) {
                syncs.scheduleRetry(pending.playerId(), pending.day(), now.plus(backoff(pending.attempts())));
                failed.increment();
            }
        }
        return deliveredNow;
    }

    private boolean tooOld(LocalDate day, Instant now) {
        Instant dayEnd = day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        return dayEnd.plus(settings.giveUpAfter()).isBefore(now);
    }

    private Duration backoff(int attempts) {
        long seconds = 1L << Math.min(attempts, 20);
        Duration backoff = Duration.ofSeconds(seconds);
        return backoff.compareTo(settings.maxBackoff()) > 0 ? settings.maxBackoff() : backoff;
    }
}
