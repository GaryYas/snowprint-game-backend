package com.snowprint.game.cache;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import com.snowprint.game.common.GameProperties;
import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardEntry;
import com.snowprint.game.external.NewsClient.NewsItem;
import com.snowprint.game.leaderboard.LeaderboardClient;
import com.snowprint.game.external.NewsClient;
import com.snowprint.game.external.ProfileClient;

/**
 * Short-lived in-memory copies of other services' data that is the same for every player (news,
 * top list) or rarely changes (display names); freshness rules in {@link RefreshingCache}. The
 * config has its own {@link ConfigService}. Never cached: the player's own leaderboard position
 * (must be fresh) and our own data (Postgres is the source of truth).
 */
@Component
public class ExternalDataCache {

    private static final Duration KEEP_NAMES = Duration.ofHours(24);

    private final RefreshingCache<Integer, List<NewsItem>> news;
    private final RefreshingCache<LocalDate, List<LeaderboardEntry>> top;
    private final RefreshingCache<String, String> names;

    ExternalDataCache(GameProperties properties, NewsClient newsClient, LeaderboardClient leaderboardClient,
                      ProfileClient profileClient, @Qualifier("applicationTaskExecutor") Executor executor) {
        GameProperties.Caches caches = properties.caches();
        int topSize = properties.player().topSize();
        this.news = new RefreshingCache<>(caches.news(), caches.refreshWait(), caches.maxStale(), 10, executor,
                newsClient::latest);
        this.top = new RefreshingCache<>(caches.top(), caches.refreshWait(), caches.maxStale(), 10, executor,
                day -> leaderboardClient.range(1, topSize, day));
        this.names = new RefreshingCache<>(caches.names(), caches.refreshWait(), KEEP_NAMES, caches.namesMaxSize(), executor,
                profileClient::displayName);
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
        news.invalidateAll();
        top.invalidateAll();
        names.invalidateAll();
    }
}
