package com.snowprint.game.cache;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.snowprint.game.common.ApiException;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.ExternalModels.GameConfig;

/**
 * The current game config: from the in-memory cache, or if the Config service is unavailable
 * and nothing is cached (e.g. right after a restart), from the last snapshot in Postgres.
 */
@Service
public class ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigService.class);

    private final ExternalDataCache cache;
    private final ConfigSnapshotRepository snapshots;
    private final Duration deadline;

    ConfigService(ExternalDataCache cache, ConfigSnapshotRepository snapshots, GameProperties properties) {
        this.cache = cache;
        this.snapshots = snapshots;
        this.deadline = properties.external().callDeadline();
    }

    public GameConfig current() {
        try {
            return cache.config().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiException.unavailable("CONFIG_UNAVAILABLE", "interrupted while loading config");
        } catch (Exception e) {
            log.warn("Config service unavailable, using snapshot: {}", e.toString());
            return snapshots.load().orElseThrow(() ->
                    ApiException.unavailable("CONFIG_UNAVAILABLE", "game config is temporarily unavailable"));
        }
    }
}
