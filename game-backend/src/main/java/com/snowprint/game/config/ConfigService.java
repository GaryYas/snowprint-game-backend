package com.snowprint.game.config;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Ticker;
import com.snowprint.game.cache.RefreshingCaches;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;

/**
 * The current game config: from memory (see {@link RefreshingCaches}), freshly loaded from the
 * Config service, or, if that service is down and nothing is in memory (e.g. right after a
 * restart), from the last snapshot in Postgres. Every successful load refreshes the snapshot.
 * During an outage the fallback costs no database query and at most one log line per minute.
 */
@Service
public class ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);
    private static final String KEY = "config";
    private static final long WARN_EVERY_NANOS = Duration.ofMinutes(1).toNanos();

    private final ConfigClient client;
    private final ConfigSnapshotRepository snapshots;
    private final Duration deadline;
    private final AsyncLoadingCache<String, GameConfig> cache;
    private final AtomicLong lastWarnNanos = new AtomicLong(System.nanoTime() - WARN_EVERY_NANOS);
    /** The last config this instance loaded or read from the snapshot; {@code null} until then. */
    private volatile GameConfig lastKnown;

    ConfigService(ConfigClient client, ConfigSnapshotRepository snapshots, GameProperties properties,
                  @Qualifier("applicationTaskExecutor") Executor executor) {
        this.client = client;
        this.snapshots = snapshots;
        this.deadline = properties.external().callDeadline();
        GameProperties.Caches caches = properties.caches();
        this.cache = RefreshingCaches.build("config", caches.config(), caches.maxStale(), 1, executor,
                Ticker.systemTicker(), key -> fetchAndSnapshot());
    }

    /**
     * Returns the current game config.
     * <p>
     * From memory (reloaded in the background once older than the TTL), or from the Config service
     * if nothing is in memory; if that fails, the last known config (in memory, or the snapshot in
     * Postgres after a restart).
     *
     * @return the game config
     * @throws ApiException 503 {@code CONFIG_UNAVAILABLE} if no config is available at all
     */
    public GameConfig currentConfig() {
        try {
            return cache.get(KEY).get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("CONFIG_UNAVAILABLE", "interrupted while loading config");
        } catch (Exception e) {
            warnAtMostOncePerMinute(e);
            return lastKnownConfig();
        }
    }

    // TODO: a public reset that exists only for tests; remove it once tests can expire the cache
    //  another way (e.g. an injected Caffeine Ticker).
    /** Forgets the config held in memory, as after a restart, so the next call loads it again. For tests. */
    public void invalidateCache() {
        cache.synchronous().invalidateAll();
        lastKnown = null;
    }

    /** The snapshot is read from Postgres only until this instance knows a config, not on every request. */
    private GameConfig lastKnownConfig() {
        GameConfig known = lastKnown;
        if (known == null) {
            known = snapshots.load().orElseThrow(() ->
                    ApiException.unavailable("CONFIG_UNAVAILABLE", "game config is temporarily unavailable"));
            lastKnown = known;
        }
        return known;
    }

    private void warnAtMostOncePerMinute(Exception e) {
        long now = System.nanoTime();
        long last = lastWarnNanos.get();
        if (now - last >= WARN_EVERY_NANOS && lastWarnNanos.compareAndSet(last, now)) {
            log.warn("Config service unavailable, using the last known config: {}", e.toString());
        }
    }

    private GameConfig fetchAndSnapshot() {
        GameConfig loaded = client.fetchConfig();
        lastKnown = loaded;
        try {
            snapshots.save(loaded);
        } catch (RuntimeException e) {
            log.warn("Could not save config snapshot: {}", e.toString());
        }
        return loaded;
    }
}
