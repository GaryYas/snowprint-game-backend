package com.snowprint.game.leaderboard;

import java.time.Clock;
import java.time.LocalDate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Keeps {@code leaderboard_sync} small: deletes the finished rows of days the relay no longer
 * handles (older than {@code giveUpAfter} after the day ended), in batches. Rows still waiting for
 * delivery are never deleted. Runs on every instance; deleting a row twice is harmless.
 */
@Component
public class LeaderboardOutboxCleanup {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardOutboxCleanup.class);

    private final LeaderboardOutboxRepository outbox;
    private final Clock clock;
    private final GameProperties.Sync settings;
    private final Counter deleted;

    LeaderboardOutboxCleanup(LeaderboardOutboxRepository outbox, Clock clock, GameProperties properties,
                             MeterRegistry meters) {
        this.outbox = outbox;
        this.clock = clock;
        this.settings = properties.sync();
        this.deleted = meters.counter("leaderboard.outbox.cleanup.deleted");
    }

    /** Runs {@link #deleteFinishedRows()} every {@code game.sync.cleanup-interval}, first one interval after startup. */
    @Scheduled(fixedDelayString = "${game.sync.cleanup-interval}", initialDelayString = "${game.sync.cleanup-interval}")
    void cleanUpOnSchedule() {
        try {
            deleteFinishedRows();
        } catch (RuntimeException e) {
            log.warn("Leaderboard outbox cleanup failed: {}", e.toString());
        }
    }

    /**
     * Deletes the delivered or abandoned rows of every day whose relay window has ended.
     * <p>
     * A day's window ends {@code giveUpAfter} after the day itself ended (the same point at which
     * the relay gives up), so the relay never needs a deleted row again.
     *
     * @return how many rows were deleted
     */
    public int deleteFinishedRows() {
        LocalDate before = GameDay.of(clock.instant().minus(settings.giveUpAfter()));
        int total = 0;
        int batch;
        do {
            batch = outbox.deleteFinishedBefore(before, settings.cleanupBatchSize());
            total += batch;
        } while (batch == settings.cleanupBatchSize());
        if (total > 0) {
            log.info("Deleted {} finished leaderboard outbox rows of days before {}", total, before);
            deleted.increment(total);
        }
        return total;
    }
}
