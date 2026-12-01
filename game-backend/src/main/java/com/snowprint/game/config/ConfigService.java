package com.snowprint.game.config;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.snowprint.game.cache.RefreshingCache;
import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.config.ConfigClient;
import com.snowprint.game.config.GameConfig;

/**
 * The current game config: from memory (see {@link RefreshingCache}), freshly loaded from the
 * Config service, or, if that service is down and nothing is in memory (e.g. right after a
 * restart), from the last snapshot in Postgres. Every successful load refreshes the snapshot.
 */
@Service
public class ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);
    private static final String KEY = "config";

    private final ConfigClient client;
    private final ConfigSnapshotRepository snapshots;
    private final Duration deadline;
    private final RefreshingCache<String, GameConfig> cache;

    ConfigService(ConfigClient client, ConfigSnapshotRepository snapshots, GameProperties properties,
                  @Qualifier("applicationTaskExecutor") Executor executor) {
        this.client = client;
        this.snapshots = snapshots;
        this.deadline = properties.external().callDeadline();
        GameProperties.Caches caches = properties.caches();
        this.cache = new RefreshingCache<>(caches.config(), caches.refreshWait(), caches.maxStale(), 1, executor,
                key -> fetchAndSnapshot());
    }

    /**
     * Returns the current game config.
     * <p>
     * From memory if fresh, otherwise from the Config service; if that fails, the last known
     * config (in memory, or the snapshot in Postgres after a restart).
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
            log.warn("Config service unavailable, using snapshot: {}", e.toString());
            return snapshots.load().orElseThrow(() ->
                    ApiException.unavailable("CONFIG_UNAVAILABLE", "game config is temporarily unavailable"));
        }
    }

    //todo: remove , this is not right way to do it
    /** Forgets the config held in memory, so the next call loads it again. For tests. */
    public void invalidateCache() {
        cache.invalidateAll();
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
