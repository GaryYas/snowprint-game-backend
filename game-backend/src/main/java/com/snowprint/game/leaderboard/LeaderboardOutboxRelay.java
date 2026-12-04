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

import io.github.resilience4j.core.IntervalFunction;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Background retry of leaderboard updates that the request couldn't deliver. Runs on every
 * instance; {@code SKIP LOCKED} claims keep them from sending the same row, and the version
 * makes a duplicate send harmless anyway. Backoff doubles per attempt up to {@code maxBackoff};
 * updates for days older than {@code giveUpAfter} are abandoned: logged as an error with the lost
 * total, counted in a metric and removed from the outbox.
 */
@Component
public class LeaderboardOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardOutboxRelay.class);

    private final LeaderboardOutboxRepository outbox;
    private final LeaderboardScorePublisher publisher;
    private final Clock clock;
    private final GameProperties.Sync settings;
    private final Counter delivered;
    private final Counter failed;
    private final Counter abandoned;
    /** 1 s, 2 s, 4 s ... up to {@code maxBackoff}. */
    private final IntervalFunction retryDelays;

    LeaderboardOutboxRelay(LeaderboardOutboxRepository outbox, LeaderboardScorePublisher publisher, Clock clock,
                         GameProperties properties, MeterRegistry meters) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.clock = clock;
        this.settings = properties.sync();
        this.delivered = meters.counter("leaderboard.outbox.relay", "outcome", "delivered");
        this.failed = meters.counter("leaderboard.outbox.relay", "outcome", "failed");
        this.abandoned = meters.counter("leaderboard.outbox.relay", "outcome", "abandoned");
        this.retryDelays = IntervalFunction.ofExponentialBackoff(LeaderboardOutboxRepository.FIRST_RETRY, 2,
                settings.maxBackoff());
    }

    /** Runs {@link #relayDueUpdates()} every {@code game.sync.relay-interval}, if the relay is enabled. */
    @Scheduled(fixedDelayString = "${game.sync.relay-interval}")
    void relayOnSchedule() {
        if (!settings.relayEnabled()) {
            return;
        }
        try {
            relayDueUpdates();
        } catch (RuntimeException e) {
            log.warn("Leaderboard relay run failed: {}", e.toString());
        }
    }

    /**
     * Delivers one batch of due leaderboard updates. Delivered updates are removed from the outbox;
     * updates for days that are too old are abandoned (error log, metric, removed); updates that
     * fail again get a retry with backoff.
     *
     * @return how many updates were delivered
     */
    public int relayDueUpdates() {
        Instant now = clock.instant();
        int deliveredNow = 0;
        for (PendingSync pending : outbox.claimDue(now, now.plus(settings.claimTimeout()), settings.batchSize())) {
            if (GameDay.endOf(pending.day()).plus(settings.giveUpAfter()).isBefore(now)) {
                log.error("Abandoning leaderboard update for {} on {} (total {}, version {}) after {} attempts",
                        pending.playerId(), pending.day(), pending.total(), pending.version(), pending.attempts());
                outbox.deleteUpTo(pending.playerId(), pending.day(), pending.version());
                abandoned.increment();
            } else if (publisher.deliverDailyTotal(pending.playerId(), pending.day(), pending.total(),
                    pending.version()).isPresent()) {
                delivered.increment();
                deliveredNow++;
            } else {
                outbox.scheduleRetry(pending.playerId(), pending.day(), pending.version(),
                        now.plus(backoff(pending.attempts())));
                failed.increment();
            }
        }
        return deliveredNow;
    }

    /** The delay before the next try of a row that has failed {@code attempts} times before this one. */
    private Duration backoff(int attempts) {
        return Duration.ofMillis(retryDelays.apply(attempts + 1));
    }
}
