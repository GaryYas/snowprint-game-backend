package com.snowprint.game.cache;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.ConfigClient;
import com.snowprint.game.external.ExternalModels.GameConfig;
import com.snowprint.game.external.ExternalModels.LeaderboardEntry;
import com.snowprint.game.external.ExternalModels.NewsItem;
import com.snowprint.game.external.LeaderboardClient;
import com.snowprint.game.external.NewsClient;
import com.snowprint.game.external.ProfileClient;

/**
 * Short-lived in-memory copies of other services' data that is the same for every player
 * (config, news, top list) or rarely changes (display names); freshness rules in
 * {@link RefreshingCache}. Never cached: the player's own leaderboard position (must be fresh)
 * and our own data (Postgres is the source of truth).
 */
@Component
public class ExternalDataCache {

    private static final Logger log = LoggerFactory.getLogger(ExternalDataCache.class);
    private static final String CONFIG_KEY = "config";

    private final ConfigClient configClient;
    private final ConfigSnapshotRepository snapshots;

    private final RefreshingCache<String, GameConfig> config;
    private final RefreshingCache<Integer, List<NewsItem>> news;
    private final RefreshingCache<LocalDate, List<LeaderboardEntry>> top;
    private final RefreshingCache<String, String> names;

    public ExternalDataCache(GameProperties properties, ConfigClient configClient, NewsClient newsClient,
                             LeaderboardClient leaderboardClient, ProfileClient profileClient,
                             ConfigSnapshotRepository snapshots) {
        this.configClient = configClient;
        this.snapshots = snapshots;
        Executor executor = Executors.newVirtualThreadPerTaskExecutor();
        GameProperties.Caches caches = properties.caches();
        int topSize = properties.player().topSize();

        this.config = new RefreshingCache<>(caches.config(), caches.refreshWait(), caches.maxStale(), 1, executor,
                key -> loadConfig());
        this.news = new RefreshingCache<>(caches.news(), caches.refreshWait(), caches.maxStale(), 10, executor,
                newsClient::latest);
        this.top = new RefreshingCache<>(caches.top(), caches.refreshWait(), caches.maxStale(), 10, executor,
                day -> leaderboardClient.range(1, topSize, day));
        this.names = new RefreshingCache<>(caches.names(), caches.refreshWait(), Duration.ofHours(24),
                caches.namesMaxSize(), executor, profileClient::displayName);
    }

    public CompletableFuture<GameConfig> config() {
        return config.get(CONFIG_KEY);
    }

    public CompletableFuture<List<NewsItem>> news(int count) {
        return news.get(count);
    }

    public CompletableFuture<List<LeaderboardEntry>> top(LocalDate day) {
        return top.get(day);
    }

    public CompletableFuture<String> displayName(String playerId) {
        return names.get(playerId);
    }

    /** For tests. */
    public void invalidateAll() {
        config.invalidateAll();
        news.invalidateAll();
        top.invalidateAll();
        names.invalidateAll();
    }

    private GameConfig loadConfig() {
        GameConfig loaded = configClient.fetch();
        try {
            snapshots.save(loaded);
        } catch (RuntimeException e) {
            log.warn("Could not save config snapshot: {}", e.toString());
        }
        return loaded;
    }
}
