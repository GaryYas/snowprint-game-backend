package com.snowprint.game.config;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Ticker;
import com.snowprint.game.cache.RefreshingCacheFactory;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;

/**
 * The current game config: from memory (see {@link RefreshingCacheFactory}), freshly loaded from
 * the Config service, or, if that service is down and nothing is in memory (e.g. right after a
 * restart), from the last snapshot in Postgres. Every successful load refreshes the snapshot.
 * The config in memory is kept until a newer one loads, so during an outage requests are served
 * from memory and only the background reload calls the service (failures are logged there).
 */
@Service
public class ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);
    private static final String KEY = "config";
    /** Old limits are better than refusing every battle, so the last config never expires. */
    private static final Duration KEEP_FOREVER = ChronoUnit.FOREVER.getDuration();

    private final ConfigClient client;
    private final ConfigSnapshotRepository snapshots;
    private final Duration deadline;
    private final AsyncLoadingCache<String, GameConfig> cache;

    ConfigService(ConfigClient client, ConfigSnapshotRepository snapshots, GameProperties properties,
                  @Qualifier("applicationTaskExecutor") Executor executor) {
        this.client = client;
        this.snapshots = snapshots;
        this.deadline = properties.external().callDeadline();
        this.cache = RefreshingCacheFactory.create("config", properties.caches().configTtl(), KEEP_FOREVER, 1, executor,
                Ticker.systemTicker(), key -> fetchAndSnapshot());
    }

    /**
     * Returns the current game config.
     * <p>
     * From memory (reloaded in the background once older than the TTL), or from the Config service
     * if nothing is in memory; if that fails or is too slow, the snapshot in Postgres, which then
     * stays in memory until the Config service answers again.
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
            GameConfig snapshot = snapshots.load().orElseThrow(() ->
                    ApiException.unavailable("CONFIG_UNAVAILABLE", "game config is temporarily unavailable"));
            log.warn("No config in memory and the Config service failed ({}); using the snapshot", e.toString());
            cache.synchronous().put(KEY, snapshot);
            return snapshot;
        }
    }

    // TODO: a public reset that exists only for tests; remove it once tests can expire the cache
    //  another way (e.g. an injected Caffeine Ticker).
    /** Forgets the config held in memory, as after a restart, so the next call loads it again. For tests. */
    public void invalidateCache() {
        cache.synchronous().invalidateAll();
    }

    private GameConfig fetchAndSnapshot() {
        GameConfig loaded = client.fetchConfig();
        try {
            snapshots.save(loaded);
        } catch (RuntimeException e) {
            log.warn("Could not save config snapshot: {}", e.toString());
        }
        return loaded;
    }
}
